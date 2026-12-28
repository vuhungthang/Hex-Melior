package ly.anoma.hex.language

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ly.anoma.hex.speech.waitsForWifi

/**
 * Installed language packs and explicit, user-triggered downloads.
 *
 * The later language-pack page uses [LanguagePacks.of] to get one process-wide store and then:
 * - [list] / [search] return [LanguagePackInfo] with pinned download size, installed size, capabilities and state;
 * - [states] is a StateFlow of each pack's [PackState] (available, waiting for Wi-Fi, downloading with percent,
 *   installing, installed, failed with [PackError]) so Compose can collect it;
 * - [install], [useMobileData], [cancel] and [remove] are the explicit actions and return [PackResult].
 *
 * Nothing here downloads by itself: constructing the store only reads installed metadata from disk, the
 * keyboard only reads an installed pack's files, and only the debug-only entry points (gated by [debug] and
 * compiled only in debug builds) can install from a local file or a loopback URL. Production pack downloads
 * are explicit taps only, go first to github.com on the catalogue's release-download path, and may redirect
 * only to GitHub's two asset hosts; every hop is checked.
 *
 * A download keeps its partial file across failure/restart and resumes with an HTTP Range request from the
 * catalogue's initial github.com address (never a cached signed asset URL); a server that ignores Range
 * starts again from zero. It is Wi-Fi-first like speech models: on a network that charges for data it waits
 * for Wi-Fi unless the person chooses [useMobileData]. A finished archive is verified against the pinned
 * size and SHA-256, unpacked into a private staging directory with bounded entry count, per-file/total size,
 * allowed names only and no archive paths, fully validated, then moved into a version directory and switched
 * atomically with an active-pointer rename. Downloading reports bytes as 0–99%; verification, unpacking,
 * validation and activation report [PackState.Installing]. A failed update never touches the working version
 * or its pointer. Removing a pack always succeeds while it is installed, even when its language is the active
 * typing language: language choices stay untouched and the keyboard returns to its pre-pack stand-in
 * behaviour.
 */
internal fun runPackStartupMaintenance(
    gate: CountDownLatch?,
    cleanup: () -> Unit,
    verify: () -> Unit,
) {
    try {
        gate?.await()
        try {
            cleanup()
        } catch (_: Exception) {
            // A broken or unreadable startup leftover must not stop restored-pack verification.
        }
        verify()
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
    }
}

internal class LanguagePackStore internal constructor(
    private val root: File,
    private val appVersionCode: Int,
    private val catalogue: List<CatalogueEntry> = LanguagePackCatalogue.bundled,
    private val debug: Boolean = false,
    private val limits: PackLimits = PackLimits(),
    private val onChanged: () -> Unit = {},
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val usableSpace: () -> Long = { root.usableSpace },
    private val unmetered: () -> Boolean? = { null },
    private val mobileDataChosen: (String) -> Boolean = { false },
    private val rememberMobileData: (String, Boolean) -> Unit = { _, _ -> },
    /** The finished install/removal callback for just the affected language; never all languages. */
    private val onPackChanged: (String) -> Unit = {},
    /** Test-only gate letting a test start a job before the startup cleanup snapshot is taken. */
    private val maintenanceGate: CountDownLatch? = null,
) {
    /** Compatibility entry point for callers built before the fixed GitHub release policy; the supplied
     * host set cannot widen [permitsPackUrl]. */
    internal constructor(
        root: File,
        appVersionCode: Int,
        catalogue: List<CatalogueEntry>,
        @Suppress("UNUSED_PARAMETER") allowedHosts: Set<String>,
        debug: Boolean,
        limits: PackLimits = PackLimits(),
        onChanged: () -> Unit = {},
        connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    ) : this(root, appVersionCode, catalogue, debug, limits, onChanged, connect)
    private class Cancelled : Exception()
    private class JobFailure(val error: PackError, val keepPartial: Boolean = false) : Exception()
    private class Job(
        val id: String,
        val mine: Int,
        val part: File?,
        var staging: File? = null,
        /** A debug-only local inbox file consumed after verification or failure. */
        var source: File? = null,
        /** The HTTP connection currently owned by this job; Cancel/Remove disconnect it at once. */
        var connection: HttpURLConnection? = null,
    )
    private class Restore(
        val token: Any,
        val entry: CatalogueEntry,
        val manifest: PackManifest,
        val pack: InstalledPack,
    )

    private val lock = Any()
    private val flows = MutableStateFlow<Map<String, PackState>>(emptyMap())
    private lateinit var stateFlows: Map<String, MutableStateFlow<PackState>>
    private val installedCache = HashMap<String, InstalledPack>()
    /** Restored packs whose metadata is valid and whose stored hashes/structure are still being verified. */
    private val verifiedIds = HashSet<String>()
    private val restores = HashMap<String, Restore>()
    private val jobs = HashMap<String, Job>()
    private val generations = HashMap<String, Int>()
    private val maintenanceDone = CountDownLatch(1)

    /** Each pack's current state; collect this in the later page to show download progress and reasons. */
    val states = flows.asStateFlow()
    /** One pack's state flow, so a progress update only recomposes that row. */
    internal fun stateFlow(id: String): StateFlow<PackState> =
        stateFlows[id] ?: MutableStateFlow(state(id))

    /** Tests only: wait for the startup cleanup and background restored-pack verification to finish. */
    internal fun awaitBackgroundChecks(timeoutMs: Long = 15_000L): Boolean =
        maintenanceDone.await(timeoutMs, TimeUnit.MILLISECONDS)

    private fun setState(id: String, state: PackState) {
        flows.value = flows.value + (id to state)
        stateFlows[id]?.value = state
    }

    init {
        val valid = catalogue.filter { validId(it.id) && safeLanguage(it.languageTag) }
        flows.value = valid.associate { it.id to PackState.Available }
        stateFlows = valid.associate { it.id to MutableStateFlow(PackState.Available) }
        for (entry in catalogue) {
            if (validId(entry.id) && safeLanguage(entry.languageTag)) loadActive(entry)
        }
        Thread({
            try {
                runPackStartupMaintenance(maintenanceGate, ::runStartupCleanup, ::verifyRestored)
            } finally {
                maintenanceDone.countDown()
            }
        }, "Hex language pack startup").apply { isDaemon = true }.start()
    }

    /** Catalogue entries with current state, size, capabilities and installed version (old version stays listed
     * if a newer update failed). */
    fun list(): List<LanguagePackInfo> = synchronized(lock) { catalogue.map(::info) }

    /** Entries whose English or native name contains [query], ignoring case and accents; empty query lists all. */
    fun search(query: String): List<LanguagePackInfo> = list().filter { it.matches(query) }

    /** The current state of one pack. */
    fun state(id: String): PackState = synchronized(lock) { flows.value[id] ?: PackState.Available }

    /** The verified installed pack for [languageTag], or null; the keyboard uses this read-only path.
     * A restored pack stays null until its stored hashes and structure have passed background verification. */
    fun installedForLanguage(languageTag: String): InstalledPack? = synchronized(lock) {
        installedCache.values.firstOrNull { it.languageTag == languageTag && it.id in verifiedIds }
    }

    /** The verified installed pack for catalogue [id], or null. */
    fun installed(id: String): InstalledPack? = synchronized(lock) { installedCache[id] }

    /**
     * Starts an explicit download of [id] from its catalogue GitHub release address. Returns
     * [PackResult.Refused] with the reason for a missing/blocked address or an app that is too old, without
     * calling the network. On a network that charges for data it moves to [PackState.WaitingForWifi] until Wi-Fi
     * is available or [useMobileData] is chosen. Calling it while the same pack is already downloading is a
     * no-op returning [PackResult.Done].
     */
    fun install(id: String): PackResult = startInstall(id, ignoreWait = false)

    /** The waiting row's action: remembers mobile data for this download and starts it now. */
    fun useMobileData(id: String): PackResult {
        val entry = catalogueEntry(id) ?: return refuse(id, PackError.Unknown)
        checkVersion(entry)?.let { return refuse(id, it) }
        val address = entry.url?.let { runCatching { URL(it) }.getOrNull() }
            ?: return refuse(id, PackError.NoDownloadAddress)
        if (!permitsPackUrl(address, initial = true)) return refuse(id, PackError.UnsupportedHost)
        synchronized(lock) {
            if (jobs[id] != null) return PackResult.Done
            if (installedCache[id]?.version == entry.version) {
                setState(id, PackState.Installed)
                return PackResult.Done
            }
            rememberMobileData(id, true)
        }
        return startInstall(entry, ignoreWait = true)
    }

    /** Activity foreground trigger (1→started): a pack still waiting from its Download tap continues now
     * only if the network no longer charges for data. Never starts a pack without that earlier tap. */
    internal fun onAppForeground() { resumeWaiting() }

    /** Android default-network callback trigger, called only while a screen is in front and the network is
     * unmetered. Continues only packs still waiting from their Download tap. */
    internal fun onNetworkAvailable() { resumeWaiting() }

    private fun resumeWaiting() {
        synchronized(lock) {
            for (entry in catalogue) {
                val id = entry.id
                if (flows.value[id] != PackState.WaitingForWifi || jobs[id] != null) continue
                if (installedCache[id]?.version == entry.version) {
                    setState(id, PackState.Installed)
                    continue
                }
                val address = entry.url?.let { runCatching { URL(it) }.getOrNull() } ?: continue
                if (!permitsPackUrl(address, initial = true)) continue
                if (waitsForWifi(mobileDataChosen(id), unmetered())) continue
                startDownload(entry, address)
            }
        }
    }

    private fun startInstall(id: String, ignoreWait: Boolean): PackResult =
        catalogueEntry(id)?.let { startInstall(it, ignoreWait) } ?: refuse(id, PackError.Unknown)

    private fun startInstall(entry: CatalogueEntry, ignoreWait: Boolean): PackResult {
        val id = entry.id
        checkVersion(entry)?.let { return refuse(id, it) }
        synchronized(lock) {
            if (jobs[id] != null) return PackResult.Done
            if (installedCache[id]?.version == entry.version) {
                setState(id, PackState.Installed)
                return PackResult.Done
            }
        }
        val address = entry.url?.let { runCatching { URL(it) }.getOrNull() }
            ?: return refuse(id, PackError.NoDownloadAddress)
        if (!permitsPackUrl(address, initial = true)) return refuse(id, PackError.UnsupportedHost)
        synchronized(lock) {
            if (jobs[id] != null) return PackResult.Done
            if (installedCache[id]?.version == entry.version) {
                setState(id, PackState.Installed)
                return PackResult.Done
            }
            if (!ignoreWait && waitsForWifi(mobileDataChosen(id), unmetered())) {
                setState(id, PackState.WaitingForWifi)
                return PackResult.Done
            }
            return if (startDownload(entry, address)) PackResult.Done else PackResult.Refused(PackError.Space)
        }
    }

    private fun detachConnection(job: Job): HttpURLConnection? {
        val connection = job.connection
        job.connection = null
        return connection
    }

    private fun disconnectAsync(connection: HttpURLConnection?) {
        if (connection == null) return
        Thread({ runCatching { connection.disconnect() } }, "Hex language pack disconnect")
            .apply { isDaemon = true; start() }
    }

    private fun clearConnection(job: Job, http: HttpURLConnection) {
        synchronized(lock) { if (job.connection === http) job.connection = null }
    }

    /** Stops an explicit download or waiting-for-Wi-Fi state, discarding its partial file and mobile-data
     * choice; a pack already installed stays. */
    fun cancel(id: String): PackResult {
        val entry = catalogueEntry(id) ?: return PackResult.Refused(PackError.Unknown)
        var connection: HttpURLConnection? = null
        val result = synchronized(lock) {
            val job = jobs.remove(id)
            if (job != null) {
                generations[id] = (generations[id] ?: 0) + 1
                connection = detachConnection(job)
                job.staging?.let { if (it.exists()) deleteTree(it) }
                job.part?.delete()
                job.source?.delete()
                rememberMobileData(id, false)
                setState(id, if (installedCache[id] != null) PackState.Installed else PackState.Available)
                PackResult.Done
            } else {
                val current = flows.value[id]
                if (current is PackState.Failed || current == PackState.WaitingForWifi) {
                    setState(id, if (installedCache[id] != null) PackState.Installed else PackState.Available)
                }
                rememberMobileData(id, false)
                partFor(entry).delete()
                PackResult.Done
            }
        }
        disconnectAsync(connection)
        return result
    }

    /**
     * Removes [id] and every version directory. Removal is never refused because the language is in use:
     * language choices stay as they are and the keyboard returns to its pre-pack behaviour for that language.
     * A pack that is not installed returns [PackError.NotInstalled] after stopping any download in progress.
     */
    fun remove(id: String): PackResult {
        val entry = catalogueEntry(id) ?: return PackResult.Refused(PackError.Unknown)
        var connection: HttpURLConnection? = null
        val result = synchronized(lock) {
            jobs.remove(id)?.let { job ->
                generations[id] = (generations[id] ?: 0) + 1
                connection = detachConnection(job)
                job.staging?.let { if (it.exists()) deleteTree(it) }
                job.part?.delete()
                job.source?.delete()
            }
            restores.remove(id)
            verifiedIds.remove(id)
            rememberMobileData(id, false)
            if (installedCache[id] == null) {
                setState(id, PackState.Available)
                PackResult.Refused(PackError.NotInstalled)
            } else {
                val pointer = pointer(entry)
                if (!pointer.delete() && pointer.exists()) {
                    PackResult.Refused(PackError.Storage)
                } else {
                    val versions = versionsDir(entry)
                    if (versions.exists()) deleteTree(versions)
                    installedCache.remove(id)
                    partFor(entry).delete()
                    setState(id, PackState.Available)
                    onChanged()
                    onPackChanged(entry.languageTag)
                    PackResult.Done
                }
            }
        }
        disconnectAsync(connection)
        return result
    }

    // --- Debug-only entry points. Guarded by [debug] (BuildConfig.DEBUG in production wiring) and called only
    // from the debug source set's installer; neither local files nor loopback URLs are reachable from release. ---

    internal fun debugInstallFile(id: String, file: File, consume: Boolean = false): PackResult {
        if (!debug) return PackResult.Refused(PackError.Disabled)
        val entry = catalogueEntry(id) ?: return refuse(id, PackError.Unknown)
        checkVersion(entry)?.let { return refuse(id, it) }
        synchronized(lock) {
            if (jobs[id] != null) return PackResult.Done
            root.mkdirs()
            if (usableSpace() < entry.unpackedBytes + SPACE_MARGIN) {
                setState(id, PackState.Failed(PackError.Space))
                return PackResult.Refused(PackError.Space)
            }
            val job = newJob(entry, null)
            if (consume) job.source = file
            setState(id, PackState.Installing)
            start(job) {
                if (!file.isFile || file.length() != entry.sizeBytes || sha256Hex(file) != entry.sha256)
                    throw JobFailure(PackError.Checksum)
                owned(job) {}
                extractAndActivate(job, entry, file)
            }
            return PackResult.Done
        }
    }

    internal fun debugInstallUrl(id: String, url: URL, permit: (URL) -> Boolean): PackResult {
        if (!debug) return PackResult.Refused(PackError.Disabled)
        val entry = catalogueEntry(id) ?: return refuse(id, PackError.Unknown)
        checkVersion(entry)?.let { return refuse(id, it) }
        if (!permit(url)) return refuse(id, PackError.UnsupportedHost)
        synchronized(lock) {
            if (jobs[id] != null) return PackResult.Done
            return if (startDownload(entry, url, { target, _ -> permit(target) }, rangeOnInitial = true))
                PackResult.Done else PackResult.Refused(PackError.Space)
        }
    }

    private fun refuse(id: String, error: PackError): PackResult {
        synchronized(lock) {
            if (catalogueEntry(id) != null) setState(id, PackState.Failed(error))
        }
        return PackResult.Refused(error)
    }

    private fun checkVersion(entry: CatalogueEntry): PackError? =
        if (entry.minAppVersionCode > appVersionCode) PackError.AppTooOld else null

    private fun catalogueEntry(id: String): CatalogueEntry? = catalogue.firstOrNull { it.id == id }
    private fun entry(id: String): CatalogueEntry? = catalogueEntry(id)

    private fun info(entry: CatalogueEntry): LanguagePackInfo {
        val installed = installedCache[entry.id]
        val address = entry.url?.let { runCatching { URL(it) }.getOrNull() }
        return LanguagePackInfo(
            id = entry.id, languageTag = entry.languageTag, name = entry.name, nativeName = entry.nativeName,
            version = entry.version, minAppVersionCode = entry.minAppVersionCode, sizeBytes = entry.sizeBytes,
            installedBytes = installed?.installedBytes,
            capabilities = installed?.capabilities ?: entry.capabilities,
            downloadable = address != null && permitsPackUrl(address, initial = true),
            state = flows.value[entry.id] ?: PackState.Available,
            installedVersion = installed?.version,
        )
    }

    private fun loadActive(entry: CatalogueEntry) {
        val pointerFile = pointer(entry)
        if (!pointerFile.isFile) return
        try {
            val name = pointerFile.readText(Charsets.UTF_8).trim()
            if (!validId(name) || name.length > 96) throw PackRefusal(PackError.Manifest)
            val versions = versionsDir(entry)
            val dir = File(versions, name)
            if (dir.canonicalFile.parentFile != versions.canonicalFile || !dir.isDirectory)
                throw PackRefusal(PackError.Manifest)
            val activeVersion = name.substringBefore('-').toIntOrNull()?.takeIf { it >= 1 }
                ?: throw PackRefusal(PackError.Manifest)
            val inspected = PackArchive.inspectInstalled(dir, entry, appVersionCode, limits, activeVersion)
            val manifest = inspected.manifest
            val pack = InstalledPack(
                id = manifest.id, languageTag = manifest.languageTag, name = manifest.name,
                nativeName = manifest.nativeName, version = manifest.version,
                minAppVersionCode = manifest.minAppVersionCode, capabilities = manifest.capabilities,
                directory = dir, layout = inspected.layout, installedBytes = manifest.totalBytes,
            )
            val restore = Restore(Any(), entry, manifest, pack)
            installedCache[entry.id] = pack
            restores[entry.id] = restore
            setState(entry.id, PackState.Installed)
        } catch (e: PackRefusal) {
            setState(entry.id, PackState.Failed(e.error))
        } catch (_: IOException) {
            setState(entry.id, PackState.Failed(PackError.Manifest))
        }
    }

    /** Background step 1: remove abandoned staging folders, unused version folders and temporary pointers,
     * keeping active versions, valid partial downloads and any running job's staging/target. */
    private fun runStartupCleanup() {
        val remove = ArrayList<File>()
        val keep = HashSet<File>()
        synchronized(lock) {
            installedCache.values.forEach { keep += it.directory.canonicalFile }
            restores.values.forEach { keep += it.pack.directory.canonicalFile }
            val versionsRoot = File(root, "versions")
            val versionsCanonical = runCatching { versionsRoot.canonicalFile }.getOrNull()
            for (file in root.listFiles().orEmpty()) {
                if (!file.isFile) continue
                if (file.name.startsWith(".active-") && file.name.endsWith(".tmp")) remove += file
                if (file.name.startsWith("active-") && file.name.endsWith(".txt")) {
                    val id = file.name.removePrefix("active-").removeSuffix(".txt")
                    val version = runCatching { file.readText(Charsets.UTF_8).trim() }.getOrNull().orEmpty()
                    if (validId(id) && id.length <= 64 && validId(version) && version.length <= 96 && versionsCanonical != null) {
                        val active = File(File(versionsRoot, id), version).canonicalFile
                        if (active.startsWith(versionsCanonical)) keep += active
                    }
                }
            }
            val runningStaging = jobs.values.mapNotNull { it.staging?.canonicalFile }.toSet()
            File(root, "staging").listFiles().orEmpty().forEach {
                if (it.canonicalFile !in runningStaging) remove += it
            }
            versionsRoot.listFiles().orEmpty().forEach { idDir ->
                idDir.listFiles().orEmpty().forEach { versionDir ->
                    if (versionDir.canonicalFile !in keep) remove += versionDir
                }
            }
        }
        for (file in remove.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.path) })
            runCatching { deleteTree(file) }
    }

    /** Background step 2: hash- and structure-verify restored packs before the decoder can use them. */
    private fun verifyRestored() {
        val pending = synchronized(lock) { restores.values.toList() }
        for (restore in pending) {
            val error = try {
                PackArchive.verifyInstalled(restore.pack.directory, restore.manifest, limits)
                null
            } catch (e: PackRefusal) {
                e.error
            } catch (_: IOException) {
                PackError.Manifest
            } catch (_: Exception) {
                PackError.Manifest
            }
            var handled = false
            var accepted = false
            synchronized(lock) {
                if (restores[restore.entry.id] === restore) {
                    handled = true
                    restores.remove(restore.entry.id)
                    if (error == null && installedCache[restore.entry.id] === restore.pack) {
                        verifiedIds.add(restore.entry.id)
                        setState(restore.entry.id, PackState.Installed)
                        accepted = true
                    } else if (installedCache[restore.entry.id] === restore.pack) {
                        installedCache.remove(restore.entry.id)
                        verifiedIds.remove(restore.entry.id)
                        setState(restore.entry.id, PackState.Failed(error ?: PackError.Manifest))
                    }
                }
            }
            if (!handled) continue
            if (accepted) onPackChanged(restore.entry.languageTag)
            else {
                onChanged()
                onPackChanged(restore.entry.languageTag)
            }
        }
    }

    private fun validId(s: String) = s.isNotEmpty() && s.length <= 64 &&
        s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' || it == '.' } &&
        !s.startsWith('.') && !s.contains("..")

    private fun safeLanguage(s: String) = s.isNotEmpty() && s.length <= 16 && s.all { it in 'a'..'z' || it == '-' }

    private fun pointer(entry: CatalogueEntry) = File(root, "active-${entry.id}.txt")
    private fun versionsDir(entry: CatalogueEntry) = File(root, "versions/${entry.id}")
    private fun partFor(entry: CatalogueEntry) = File(root, "partial/${entry.id}-${entry.sha256.take(16)}.part")

    private fun newJob(entry: CatalogueEntry, part: File?): Job {
        val mine = (generations[entry.id] ?: 0) + 1
        generations[entry.id] = mine
        return Job(entry.id, mine, part).also { jobs[entry.id] = it }
    }

    private fun startDownload(
        entry: CatalogueEntry,
        url: URL,
        permit: (URL, Boolean) -> Boolean = ::permitsPackUrl,
        rangeOnInitial: Boolean = false,
    ): Boolean {
        val part = partFor(entry)
        part.parentFile?.mkdirs()
        val raw = if (part.isFile) part.length() else 0L
        val start = if (raw in 0..entry.sizeBytes) raw else 0L
        val needed = (entry.sizeBytes - start) + entry.unpackedBytes + SPACE_MARGIN
        if (usableSpace() < needed) {
            setState(entry.id, PackState.Failed(PackError.Space))
            return false
        }
        val job = newJob(entry, part)
        val percent = ((start * 100) / entry.sizeBytes).toInt().coerceIn(0, 99)
        setState(entry.id, PackState.Downloading(percent))
        start(job) {
            download(job, entry, url, permit, rangeOnInitial)
            extractAndActivate(job, entry, part)
        }
        return true
    }

    private fun start(job: Job, task: () -> Unit) {
        Thread({
            try {
                task()
                return@Thread
            } catch (_: Cancelled) {
                synchronized(lock) {
                    job.staging?.let { if (it.exists()) deleteTree(it) }
                    job.source?.delete()
                    job.source = null
                }
                return@Thread
            } catch (e: JobFailure) {
                fail(job, e.error, e.keepPartial)
            } catch (e: PackRefusal) {
                fail(job, e.error, false)
            } catch (_: IOException) {
                fail(job, if (usableSpace() < SPACE_MARGIN) PackError.Space else PackError.Network, true)
            } catch (_: Exception) {
                fail(job, PackError.Server, false)
            } catch (_: Throwable) {
                fail(job, PackError.Server, false)
            }
        }, "Hex language pack ${job.id}").start()
    }

    private fun fail(job: Job, error: PackError, keepPartial: Boolean) {
        synchronized(lock) {
            if (jobs[job.id] !== job) {
                job.staging?.let { if (it.exists()) deleteTree(it) }
                return
            }
            jobs.remove(job.id)
            if (!keepPartial) job.part?.delete()
            job.staging?.let { if (it.exists()) deleteTree(it) }
            job.source?.delete()
            job.source = null
            setState(job.id, PackState.Failed(error))
        }
    }

    private fun <T> owned(job: Job, action: () -> T): T = synchronized(lock) {
        if (jobs[job.id] !== job) throw Cancelled()
        action()
    }

    private fun progress(job: Job, total: Long, size: Long) {
        val percent = ((total * 100) / size).toInt().coerceIn(0, 99)
        synchronized(lock) {
            if (jobs[job.id] === job) setState(job.id, PackState.Downloading(percent))
        }
    }

    private fun download(
        job: Job,
        entry: CatalogueEntry,
        url: URL,
        permit: (URL, Boolean) -> Boolean,
        rangeOnInitial: Boolean,
    ) {
        val part = job.part ?: throw JobFailure(PackError.Storage)
        var retriedFromZero = false
        while (true) {
            owned(job) { part.parentFile?.mkdirs() }
            owned(job) { if (!root.exists()) root.mkdirs() }
            var from = owned(job) { if (part.isFile) part.length() else 0L }
            if (from > entry.sizeBytes) {
                owned(job) { part.delete() }
                from = 0L
            }
            val free = usableSpace()
            if (free < entry.sizeBytes - from + entry.unpackedBytes + SPACE_MARGIN)
                throw JobFailure(PackError.Space, keepPartial = true)
            val digest = MessageDigest.getInstance("SHA-256")
            if (from > 0) {
                try {
                    owned(job) {}
                    part.inputStream().use { input -> pump(input) { buffer, count -> digest.update(buffer, 0, count) } }
                } catch (_: IOException) {
                    owned(job) { part.delete() }
                    from = 0L; digest.reset()
                }
            }
            if (from == entry.sizeBytes) {
                if (hexDigest(digest.digest()) == entry.sha256) return
                owned(job) { part.delete() }
                if (usableSpace() < entry.sizeBytes + entry.unpackedBytes + SPACE_MARGIN)
                    throw JobFailure(PackError.Space)
                from = 0L; digest.reset()
            }
            val http = open(job, url, from, permit, rangeOnInitial)
            if (http == null) {
                owned(job) { part.delete() }
                if (!retriedFromZero) { retriedFromZero = true; continue }
                throw JobFailure(PackError.Server)
            }
            var total = from
            try {
                val code = http.responseCode
                if (htmlResponse(http)) throw JobFailure(PackError.Server)
                val lengthHeader = http.getHeaderField("Content-Length")
                val declared = lengthHeader?.trim()?.toLongOrNull()
                if (lengthHeader != null && declared == null) throw JobFailure(PackError.Server)
                if (declared != null && declared < 0) throw JobFailure(PackError.Server)
                when (code) {
                    206 -> {
                        if (from <= 0 || http.getHeaderField("Content-Range") != "bytes $from-${entry.sizeBytes - 1}/${entry.sizeBytes}")
                            throw JobFailure(PackError.Server)
                    }
                    200 -> {
                        val existing = owned(job) { if (part.isFile) part.length() else 0L }
                        if (usableSpace() + existing < entry.sizeBytes + entry.unpackedBytes + SPACE_MARGIN)
                            throw JobFailure(PackError.Space, keepPartial = true)
                        from = 0L; total = 0L; digest.reset()
                    }
                    else -> throw JobFailure(PackError.Server)
                }
                val expected = entry.sizeBytes - from
                if (declared != null && declared != expected) throw JobFailure(PackError.Server)
                val append = from > 0
                val output = try {
                    owned(job) { FileOutputStream(part, append) }
                } catch (_: IOException) {
                    throw JobFailure(PackError.Space)
                }
                output.use { out ->
                    http.inputStream.use { input ->
                        val buffer = ByteArray(128 * 1024)
                        var sniffed = false
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            if (!sniffed) {
                                sniffed = true
                                if (total == 0L && looksLikeHtml(buffer, count)) throw JobFailure(PackError.Server)
                            }
                            total += count
                            if (total > entry.sizeBytes) throw JobFailure(PackError.Server)
                            digest.update(buffer, 0, count)
                            owned(job) { out.write(buffer, 0, count) }
                            progress(job, total, entry.sizeBytes)
                        }
                        owned(job) { out.fd.sync() }
                    }
                }
            } catch (e: JobFailure) {
                throw e
            } catch (_: IOException) {
                throw JobFailure(
                    if (usableSpace() < SPACE_MARGIN) PackError.Space else PackError.Network,
                    keepPartial = true,
                )
            } finally {
                clearConnection(job, http)
                http.disconnect()
            }
            if (total < entry.sizeBytes) throw JobFailure(PackError.Network, keepPartial = true)
            val hash = hexDigest(digest.digest())
            if (hash != entry.sha256) {
                owned(job) { part.delete() }
                // A resumed part that fails the checksum is discarded and fetched once more from the start.
                if (from > 0 && !retriedFromZero) { retriedFromZero = true; continue }
                throw JobFailure(PackError.Checksum)
            }
            return
        }
    }

    private fun htmlResponse(http: HttpURLConnection): Boolean {
        val type = http.getHeaderField("Content-Type")?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT)
        return type == "text/html" || type == "application/xhtml+xml"
    }

    private fun looksLikeHtml(buffer: ByteArray, count: Int): Boolean {
        var i = 0
        while (i < count && buffer[i].toInt() in listOf(0x20, 0x09, 0x0a, 0x0d)) i++
        return i < count && buffer[i] == '<'.code.toByte()
    }

    private fun open(
        job: Job,
        start: URL,
        from: Long,
        permit: (URL, Boolean) -> Boolean,
        rangeOnInitial: Boolean,
    ): HttpURLConnection? {
        var target = start
        var initial = true
        var redirects = 0
        while (true) {
            owned(job) {}
            if (!permit(target, initial)) throw JobFailure(PackError.UnsupportedHost, keepPartial = true)
            val http = try {
                connect(target)
            } catch (_: Exception) {
                throw JobFailure(PackError.Network, keepPartial = true)
            }
            try {
                owned(job) { job.connection = http }
            } catch (e: Cancelled) {
                runCatching { http.disconnect() }
                throw e
            }
            try {
                http.instanceFollowRedirects = false
                http.connectTimeout = 15_000
                http.readTimeout = 45_000
                http.setRequestProperty("User-Agent", "HexLanguagePackDownloader/1")
                http.setRequestProperty("Accept-Encoding", "identity")
                if (from > 0 && (!initial || rangeOnInitial)) http.setRequestProperty("Range", "bytes=$from-")
                val code = http.responseCode
                when (code) {
                    200, 206 -> return http
                    416 -> { clearConnection(job, http); http.disconnect(); return null }
                    404 -> throw JobFailure(PackError.Unavailable, keepPartial = true)
                    301, 302, 303, 307, 308 -> {
                        if (redirects >= LanguagePackCatalogue.MAX_REDIRECTS)
                            throw JobFailure(PackError.Server, keepPartial = true)
                        val location = http.getHeaderField("Location")
                            ?: throw JobFailure(PackError.Server, keepPartial = true)
                        val next = try {
                            URL(target, location)
                        } catch (_: Exception) {
                            throw JobFailure(PackError.Server, keepPartial = true)
                        }
                        clearConnection(job, http)
                        http.disconnect()
                        redirects++
                        target = next
                        initial = false
                    }
                    else -> throw JobFailure(PackError.Server, keepPartial = true)
                }
            } catch (e: JobFailure) {
                clearConnection(job, http)
                http.disconnect()
                throw e
            } catch (e: Cancelled) {
                clearConnection(job, http)
                http.disconnect()
                throw e
            } catch (_: IOException) {
                clearConnection(job, http)
                http.disconnect()
                throw JobFailure(PackError.Network, keepPartial = true)
            }
        }
    }

    private inline fun pump(input: java.io.InputStream, each: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            each(buffer, count)
        }
    }

    private fun extractAndActivate(job: Job, entry: CatalogueEntry, zip: File) {
        owned(job) { setState(entry.id, PackState.Installing) }
        if (usableSpace() < entry.unpackedBytes + SPACE_MARGIN)
            throw JobFailure(PackError.Space, keepPartial = true)
        val staging = File(root, "staging/${entry.id}-${job.mine}-${UUID.randomUUID().toString().take(8)}")
        owned(job) { job.staging = staging }
        val extracted = try {
            PackArchive.extract(zip, staging, entry, appVersionCode, limits)
        } catch (e: PackRefusal) {
            throw JobFailure(e.error)
        }
        activate(job, entry, staging, extracted)
    }

    private fun activate(job: Job, entry: CatalogueEntry, staging: File, extracted: PackArchive.Extracted) {
        synchronized(lock) {
            if (jobs[entry.id] !== job) throw Cancelled()
            val versions = versionsDir(entry)
            if (!versions.exists() && !versions.mkdirs()) throw JobFailure(PackError.Storage)
            val name = "${entry.version}-${entry.sha256.take(8)}-${UUID.randomUUID().toString().take(8)}"
            val target = File(versions, name)
            val pointer = pointer(entry)
            var targetCreated = false
            try {
                Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                targetCreated = true
                job.staging = null
                val temp = File(root, ".active-${entry.id}-${UUID.randomUUID().toString().take(8)}.tmp")
                FileOutputStream(temp).use { out ->
                    out.write((name + "\n").toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
                Files.move(temp.toPath(), pointer.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                if (!pointer.exists() || pointer.readText(Charsets.UTF_8).trim() != name) {
                    if (targetCreated) deleteTree(target)
                }
                throw JobFailure(PackError.Storage)
            }
            restores.remove(entry.id)
            installedCache[entry.id] = InstalledPack(
                id = extracted.manifest.id, languageTag = extracted.manifest.languageTag,
                name = extracted.manifest.name, nativeName = extracted.manifest.nativeName,
                version = extracted.manifest.version, minAppVersionCode = extracted.manifest.minAppVersionCode,
                capabilities = extracted.manifest.capabilities, directory = target, layout = extracted.layout,
                installedBytes = extracted.manifest.totalBytes,
            )
            verifiedIds.add(entry.id)
            jobs.remove(entry.id)
            job.part?.delete()
            job.source?.delete()
            job.source = null
            rememberMobileData(entry.id, false)
            setState(entry.id, PackState.Installed)
            for (child in versions.listFiles().orEmpty()) if (child.name != name) deleteTree(child)
            onChanged()
            onPackChanged(entry.languageTag)
        }
    }

    private fun deleteTree(file: File) {
        if (file.isDirectory) file.listFiles()?.forEach(::deleteTree)
        file.delete()
    }

    private companion object {
        const val SPACE_MARGIN = 4_000_000L
    }
}
