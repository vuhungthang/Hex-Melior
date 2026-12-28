package ly.anoma.hex.language

import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URL
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import ly.anoma.hex.typing.TypingModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LanguagePackStoreTest {
    private companion object {
        const val DOWNLOAD_URL =
            "https://github.com/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip"
        const val RELEASE_ASSETS =
            "https://release-assets.githubusercontent.com/github-production-release-asset/pl-1.zip?token=first"
        const val OBJECTS_URL =
            "https://objects.githubusercontent.com/github-production-release-asset/pl-1.zip?token=second"
    }

    private val roots = ArrayList<File>()
    private val servers = ArrayList<AutoCloseable>()

    @After fun cleanUp() {
        servers.forEach { runCatching { it.close() } }
        roots.forEach { it.deleteRecursively() }
    }

    private fun root(): File = kotlin.io.path.createTempDirectory("hex-pack-test").toFile().also { roots += it }
    private fun store(dir: File, catalogue: List<CatalogueEntry>, appVersion: Int = 8, debug: Boolean = true,
                      limits: PackLimits = PackLimits(),
                      connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
                      onChanged: () -> Unit = {},
                      space: () -> Long = { dir.usableSpace },
                      unmetered: () -> Boolean? = { null },
                      mobileDataChosen: (String) -> Boolean = { false },
                      rememberMobileData: (String, Boolean) -> Unit = { _, _ -> }): LanguagePackStore =
        LanguagePackStore(
            root = dir, appVersionCode = appVersion, catalogue = catalogue, debug = debug, limits = limits,
            onChanged = onChanged, connect = connect, usableSpace = space, unmetered = unmetered,
            mobileDataChosen = mobileDataChosen, rememberMobileData = rememberMobileData,
        )

    private fun await(store: LanguagePackStore, id: String = "pl", timeoutMs: Long = 15_000,
                      what: (PackState) -> Boolean): PackState {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            val state = store.state(id)
            if (what(state)) return state
            if (System.currentTimeMillis() > end) fail("state never matched, last $state")
            Thread.sleep(15)
        }
    }

    private fun installLocal(store: LanguagePackStore, fixture: PackTestFixtures.Fixture, id: String = "pl") {
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(store, id, fixture.zip))
        assertEquals(PackState.Installed, await(store, id) { it is PackState.Installed })
    }

    @Test fun bundledCataloguePinsTheTrialPackToTheGitHubReleaseAsset() {
        val entry = LanguagePackCatalogue.bundled.single()
        assertEquals("pl", entry.id)
        assertEquals("pl", entry.languageTag)
        assertEquals("Polish", entry.name)
        assertEquals("Polski", entry.nativeName)
        assertEquals(1, entry.version)
        assertEquals(8, entry.minAppVersionCode)
        assertEquals(2_945_834L, entry.sizeBytes)
        assertEquals(10_518_090L, entry.unpackedBytes)
        assertEquals("e098547f88770a4a26442db0020aa8f0cd65cb0c25044c096237f2c74fbd3080", entry.sha256)
        assertEquals("https://github.com/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip", entry.url)
        assertEquals(setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com"),
            LanguagePackCatalogue.redirectHosts)
        assertTrue(LanguagePackCatalogue.MAX_REDIRECTS in 1..5)
        assertEquals(PackCapabilities(true, true, true, true, false, true), entry.capabilities)
        assertTrue(entry.capabilities.names.containsAll(listOf("layout", "longPress", "suggestions", "correction", "capitals")))
        assertFalse(entry.capabilities.autocorrect)

        // No connection is opened at construction or when reading the listing; the URL is offered for Download.
        val dir = root()
        val urls = Collections.synchronizedList(ArrayList<URL>())
        val store = store(dir, LanguagePackCatalogue.bundled, debug = false, connect = {
            urls.add(it); throw IOException("offline injected connection")
        })
        val info = store.list().single()
        assertEquals(entry.sizeBytes, info.sizeBytes)
        assertNull(info.installedBytes)
        assertTrue("the pinned GitHub release path is downloadable", info.downloadable)
        assertEquals(PackState.Available, info.state)
        assertNull(info.installedVersion)
        assertTrue(urls.isEmpty())

        // An explicit tap is the first request, and it goes exactly to the pinned github.com release URL.
        assertEquals(PackResult.Done, store.install("pl"))
        assertEquals(PackState.Failed(PackError.Network), await(store) { it is PackState.Failed })
        assertEquals(listOf(entry.url), urls.map { it.toString() })
        assertTrue("offline failure keeps Download usable", store.list().single().downloadable)
        assertEquals(PackState.Failed(PackError.Network), store.list().single().state)
        assertFalse(File(dir, "active-pl.txt").exists())

        val noUrl = entry.copy(url = null)
        val missing = store(root(), listOf(noUrl), debug = false, connect = { urls.add(it); throw IOException("no") })
        assertEquals(PackResult.Refused(PackError.NoDownloadAddress), missing.install("pl"))
        assertEquals(PackState.Failed(PackError.NoDownloadAddress), missing.state("pl"))
        assertEquals(PackResult.Refused(PackError.Unknown), missing.install("xx"))
    }

    @Test fun packUrlsAllowOnlyTheGitHubReleasePathAndTheTwoAssetRedirectHosts() {
        val release = "https://github.com/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip"
        assertEquals(release, LanguagePackCatalogue.bundled.single().url)
        assertTrue(permitsPackUrl(URL(release)))
        assertTrue(permitsPackUrl(URL("https://github.com/vuhungthang/hex-languages/releases/download/pl-2/pl-2.zip")))
        assertTrue(permitsPackUrl(URL("$release?download=1")))
        for (bad in listOf(
            "http://github.com/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip",
            "https://github.com:8443/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip",
            "https://user@github.com/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip",
            "https://github.com/vuhungthang/hex-languages/releases",
            "https://github.com/vuhungthang/hex-languages/releases/download",
            "https://github.com/vuhungthang/hex-languages/releases/download/",
            "https://github.com/vuhungthang/hex-languages/releases/download-evil/pl-1.zip",
            "https://github.com/vuhungthang/hex-languages/releases/download/../pl-1.zip",
            "https://github.com/vuhungthang/hex-languages/releases/download/%2e%2e/pl-1.zip",
            "https://github.com/vuhungthang/hex-languages/releases/download/pl-1/%2e%2e/other.zip",
            "https://github.com/vuhungthang/other/releases/download/pl-1/pl-1.zip",
            "https://raw.githubusercontent.com/vuhungthang/hex-languages/main/pl-1.zip",
            "https://www.github.com/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip",
            "https://github.com.evil/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip",
            "https://evil.example/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip",
        )) assertFalse("initial must reject $bad", permitsPackUrl(URL(bad), initial = true))

        for (ok in listOf(
            "https://release-assets.githubusercontent.com/github-production-release-asset/pl-1.zip?token=abc",
            "https://objects.githubusercontent.com/github-production-release-asset/pl-1.zip?token=def",
        )) assertTrue("redirect must allow $ok", permitsPackUrl(URL(ok), initial = false))
        for (bad in listOf(
            "https://github.com/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip",
            "https://github.com/login",
            "http://release-assets.githubusercontent.com/asset",
            "https://release-assets.githubusercontent.com:8443/asset",
            "https://user@release-assets.githubusercontent.com/asset",
            "https://sub.release-assets.githubusercontent.com/asset",
            "https://objects.githubusercontent.com.evil/asset",
            "https://cdn.example/asset",
            "https://raw.githubusercontent.com/asset",
        )) assertFalse("redirect must reject $bad", permitsPackUrl(URL(bad), initial = false))
    }

    @Test fun searchMatchesEnglishAndNativeNamesIgnoringCaseAndAccents() {
        val store = store(root(), LanguagePackCatalogue.bundled, debug = false)
        assertEquals("lodz", searchFold("Łódź"))
        assertEquals("polski", searchFold("PÓLSKI"))
        for (query in listOf("", "p", "Polish", "POLISH", "polski", "POLSKI", "PóLsKi", "PÓLSKI")) {
            assertEquals("query '$query'", 1, store.search(query).size)
        }
        assertTrue(store.search("español").isEmpty())
        assertTrue(store.search("zzz").isEmpty())
    }

    @Test fun debugOnlyInstallsFromALocalFileAndRestartsOffline() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixtures"))
        var changes = 0
        val store = store(dir, listOf(fixture.entry), onChanged = { changes++ })
        installLocal(store, fixture)
        assertEquals(1, changes)
        val pack = store.installedForLanguage("pl")
        assertNotNull(pack)
        assertEquals(1, pack!!.version)
        assertEquals(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), pack.layout.rows)
        assertEquals(listOf("z", "ż", "ź"), pack.layout.options('z'))
        assertEquals(listOf("Z", "Ż", "Ź"), pack.layout.options('Z'))
        assertEquals(listOf("a", "ą"), pack.layout.options('a'))
        assertEquals(emptyList<String>(), pack.layout.options('q'))
        assertTrue(pack.modelFile.isFile)
        assertTrue(pack.validFile.isFile)
        assertTrue(pack.capitalsFile!!.isFile)
        assertTrue(pack.licensesFile.isFile)
        assertTrue("installed pack credits stay inside the pack and are readable",
            pack.licensesFile.readText(Charsets.UTF_8).contains("Test pack licences."))
        assertTrue(TypingModel.verified(pack.modelFile, "pl", pack.validFile, pack.capitalsFile))
        val info = store.list().single()
        assertEquals(PackState.Installed, info.state)
        assertEquals(1, info.installedVersion)
        assertEquals(pack.installedBytes, info.installedBytes)
        assertEquals(info.sizeBytes, fixture.entry.sizeBytes)
        assertFalse(info.capabilities.autocorrect)

        // The new process/store verifies stored hashes in the background before reporting the pack usable.
        var network = 0
        val restarted = store(dir, listOf(fixture.entry), connect = {
            network++; throw IOException("offline")
        })
        assertTrue(restarted.awaitBackgroundChecks())
        assertEquals(PackState.Installed, restarted.state("pl"))
        assertEquals(1, restarted.installedForLanguage("pl")!!.version)
        assertEquals(1, restarted.list().single().installedVersion)
        assertEquals(0, network)
    }

    @Test fun localAndLoopbackDebugPathsAreClosedWhenDebugIsOff() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixtures"))
        val store = store(dir, listOf(fixture.entry), debug = false)
        assertEquals(PackResult.Refused(PackError.Disabled), DebugPackInstall.fromFile(store, "pl", fixture.zip))
        assertEquals(PackState.Available, store.state("pl"))
        assertNull(store.installedForLanguage("pl"))
        assertEquals(PackResult.Refused(PackError.Disabled),
            DebugPackInstall.fromLoopback(store, "pl", "http://127.0.0.1:9/pl.zip"))

        assertTrue(DebugPackInstall.permitsLoopback(URL("http://127.0.0.1:8080/pl.zip")))
        assertTrue(DebugPackInstall.permitsLoopback(URL("http://localhost:1234/pl.zip")))
        assertFalse(DebugPackInstall.permitsLoopback(URL("https://127.0.0.1:8080/pl.zip")))
        assertFalse(DebugPackInstall.permitsLoopback(URL("http://example.com:8080/pl.zip")))
        assertFalse(DebugPackInstall.permitsLoopback(URL("http://user@127.0.0.1:8080/pl.zip")))
        assertFalse(DebugPackInstall.permitsLoopback(URL("http://127.0.0.1/pl.zip")))
    }

    @Test fun corruptedTruncatedAndWrongHashArchivesAreRejected() {
        val dir = root()
        val corrupt = PackTestFixtures.binaryFixture(dir.resolve("corrupt"), ByteArray(128) { 7 })
        val corruptStore = store(dir.resolve("store-corrupt"), listOf(corrupt.entry))
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(corruptStore, "pl", corrupt.zip))
        assertEquals(PackState.Failed(PackError.Archive),
            await(corruptStore) { it is PackState.Failed })
        assertNull(corruptStore.installedForLanguage("pl"))

        val good = PackTestFixtures.fixture(dir.resolve("good"))
        val truncatedBytes = good.bytes.copyOf(good.bytes.size - 32)
        val truncated = PackTestFixtures.binaryFixture(dir.resolve("truncated"), truncatedBytes)
        val truncatedStore = store(dir.resolve("store-truncated"), listOf(truncated.entry))
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(truncatedStore, "pl", truncated.zip))
        assertEquals(PackState.Failed(PackError.Archive),
            await(truncatedStore) { it is PackState.Failed })
        assertNull(truncatedStore.installedForLanguage("pl"))

        val wrongHashEntry = good.entry.copy(sha256 = "0".repeat(64))
        val wrongHashStore = store(dir.resolve("store-hash"), listOf(wrongHashEntry))
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(wrongHashStore, "pl", good.zip))
        assertEquals(PackState.Failed(PackError.Checksum),
            await(wrongHashStore) { it is PackState.Failed })
        assertNull(wrongHashStore.installedForLanguage("pl"))
    }

    @Test fun oversizedArchivesAreRejectedWithinBounds() {
        val dir = root()
        val fixtures = dir.resolve("fixtures").apply { mkdirs() }
        val zipBytes = PackTestFixtures.zip(fixtures, mapOf("pl.valid" to ByteArray(2048) { 'a'.code.toByte() }))
        val zip = File(fixtures, "oversized-entry.zip").apply { writeBytes(zipBytes) }
        val entry = CatalogueEntry("pl", "pl", "Polish", "Polski", 1, 8, zipBytes.size.toLong(),
            zipBytes.size.toLong(), PackTestFixtures.sha256(zipBytes), null, PackTestFixtures.capabilities)
        val staging = File(dir.resolve("staging"), "one")
        try {
            PackArchive.extract(zip, staging, entry, 8, PackLimits(maxFileBytes = 1024, maxTotalBytes = 2048))
            fail("expected per-file bound rejection")
        } catch (e: PackRefusal) {
            assertEquals(PackError.Archive, e.error)
        }
        assertFalse(File(dir.resolve("staging"), "evil").exists())

        val manyEntries = mapOf(
            "manifest.json" to "{}".toByteArray(),
            "layout.json" to "{}".toByteArray(),
            "LICENSES.txt" to "x".toByteArray(),
        )
        val manyZipBytes = PackTestFixtures.zip(fixtures, manyEntries)
        val manyZip = File(fixtures, "many-entries.zip").apply { writeBytes(manyZipBytes) }
        val manyEntry = CatalogueEntry("pl", "pl", "Polish", "Polski", 1, 8, manyZipBytes.size.toLong(),
            manyZipBytes.size.toLong(), PackTestFixtures.sha256(manyZipBytes), null, PackTestFixtures.capabilities)
        try {
            PackArchive.extract(manyZip, File(dir.resolve("staging"), "many"), manyEntry, 8,
                PackLimits(maxEntries = 2))
            fail("expected entry count bound rejection")
        } catch (e: PackRefusal) {
            assertEquals(PackError.Archive, e.error)
        }

        // Total extracted size over the ceiling, even when each of the real model/sidecar files fits.
        val files = PackTestFixtures.defaultFiles()
        files["pl.valid"] = ByteArray(300_000) { 'a'.code.toByte() }
        val big = PackTestFixtures.fixture(dir.resolve("big"), files = files)
        val totalStore = store(dir.resolve("store-big"), listOf(big.entry), limits = PackLimits(maxTotalBytes = 3_700_000L))
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(totalStore, "pl", big.zip))
        assertEquals(PackState.Failed(PackError.Archive), await(totalStore) { it is PackState.Failed })
        assertNull(totalStore.installedForLanguage("pl"))
    }

    @Test fun pathTraversalUnexpectedFilesAndExecutableContentAreRejected() {
        val dir = root()
        val traversal = PackTestFixtures.fixture(dir.resolve("fixture-traversal"),
            extra = mapOf("../evil.txt" to "bad".toByteArray()))
        val traversalRoot = dir.resolve("traversal")
        val traversalStore = store(traversalRoot, listOf(traversal.entry))
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(traversalStore, "pl", traversal.zip))
        assertEquals(PackState.Failed(PackError.Archive), await(traversalStore) { it is PackState.Failed })
        assertNull(traversalStore.installedForLanguage("pl"))
        assertFalse(File(dir, "evil.txt").exists())
        assertFalse(File(traversalRoot, "evil.txt").exists())
        assertFalse(File(traversalRoot, "staging/evil.txt").exists())

        val unexpected = PackTestFixtures.fixture(dir.resolve("fixture-unexpected"),
            extra = mapOf("payload.dex" to "dex".toByteArray()))
        val unexpectedStore = store(dir.resolve("unexpected"), listOf(unexpected.entry))
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(unexpectedStore, "pl", unexpected.zip))
        assertEquals(PackState.Failed(PackError.Archive), await(unexpectedStore) { it is PackState.Failed })
        assertNull(unexpectedStore.installedForLanguage("pl"))

        val elf = byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1, 0)
        val executableFiles = PackTestFixtures.defaultFiles(layoutBytes = elf)
        val executable = PackTestFixtures.fixture(dir.resolve("fixture-exec"), files = executableFiles)
        val executableStore = store(dir.resolve("exec"), listOf(executable.entry))
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(executableStore, "pl", executable.zip))
        assertEquals(PackState.Failed(PackError.Archive), await(executableStore) { it is PackState.Failed })
        assertNull(executableStore.installedForLanguage("pl"))
    }

    @Test fun validAndCapitalsListsKeepStrictValidationAfterTheSingleReadParser() {
        val dir = root()
        var caseNo = 0
        fun rejects(files: MutableMap<String, ByteArray>) {
            caseNo++
            val fixture = PackTestFixtures.fixture(dir.resolve("case-$caseNo"), files = files)
            val s = store(dir.resolve("store-case-$caseNo"), listOf(fixture.entry))
            assertEquals(PackResult.Done, DebugPackInstall.fromFile(s, "pl", fixture.zip))
            assertEquals(PackState.Failed(PackError.Manifest), await(s) { it is PackState.Failed })
            assertNull(s.installedForLanguage("pl"))
        }
        fun files(valid: ByteArray = "ala\nżółw\n".toByteArray(), capitals: ByteArray? = PackTestFixtures.capitals) =
            PackTestFixtures.defaultFiles(validWords = emptyList(), capitalsBytes = capitals).also { it["pl.valid"] = valid }

        // Malformed UTF-8: overlong, surrogate, lone continuation, non-BMP letter (previously rejected too).
        rejects(files(valid = byteArrayOf(0xC0.toByte(), 0xAF.toByte(), '\n'.code.toByte())))
        rejects(files(valid = byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte(), '\n'.code.toByte())))
        rejects(files(valid = byteArrayOf(0x80.toByte(), '\n'.code.toByte())))
        rejects(files(valid = byteArrayOf(0xF0.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte(), '\n'.code.toByte())))
        // Uppercase, unsorted, CR, empty line, long word, bad cost digits/range, multiple tabs and tab at start.
        rejects(files(valid = "Ala\n".toByteArray()))
        rejects(files(valid = "żółw\nala\n".toByteArray()))
        rejects(files(valid = "ala\r\n".toByteArray()))
        rejects(files(valid = "ala\n\n".toByteArray()))
        rejects(files(valid = ("a".repeat(65) + "\n").toByteArray()))
        rejects(files(valid = "ala\tx\n".toByteArray()))
        rejects(files(valid = "ala\t256\n".toByteArray()))
        rejects(files(valid = "ala\t1\t2\n".toByteArray()))
        rejects(files(valid = "\t1\n".toByteArray()))
        rejects(files(capitals = "ala\t101\n".toByteArray()))
        rejects(files(capitals = "Ala\t50\n".toByteArray()))
        rejects(files(capitals = "ala\tx\n".toByteArray()))
        rejects(files(capitals = "ala\n".toByteArray()))

        // Valid costs, Polish UTF-8 and capitals still install.
        caseNo++
        val good = PackTestFixtures.fixture(dir.resolve("case-good"),
            files = files(valid = "ala\t255\nżółw\t0\n".toByteArray(), capitals = "ala\t100\nżółw\t50\n".toByteArray()))
        val goodStore = store(dir.resolve("store-good"), listOf(good.entry))
        installLocal(goodStore, good)
    }

    @Test fun wrongAppVersionIsRejected() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixtures"), minApp = 9)
        val store = store(dir.resolve("store"), listOf(fixture.entry), appVersion = 8)
        assertEquals(PackResult.Refused(PackError.AppTooOld), DebugPackInstall.fromFile(store, "pl", fixture.zip))
        assertEquals(PackState.Failed(PackError.AppTooOld), store.state("pl"))
        assertNull(store.installedForLanguage("pl"))

        // Manifest minimum disagreement is refused as an invalid manifest.
        val disagreeing = PackTestFixtures.fixture(dir.resolve("fixtures-disagree"),
            minApp = 8, manifestMinApp = 9)
        val disagreeStore = store(dir.resolve("store-disagree"), listOf(disagreeing.entry), appVersion = 8)
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(disagreeStore, "pl", disagreeing.zip))
        assertEquals(PackState.Failed(PackError.Manifest), await(disagreeStore) { it is PackState.Failed })
    }

    @Test fun interruptedDownloadResumesWithRangeRequestAndInstalls() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixtures"))
        val cut = fixture.bytes.size / 2
        val server = serveResume(fixture.bytes, cut)
        val store = store(dir.resolve("store"), listOf(fixture.entry))
        assertEquals(PackResult.Done, DebugPackInstall.fromLoopback(store, "pl", server.url))
        assertEquals(PackState.Failed(PackError.Network), await(store) { it is PackState.Failed })
        assertNull(store.installedForLanguage("pl"))
        val partDir = File(dir.resolve("store"), "partial")
        assertTrue("partial download should be kept for resume", partDir.listFiles().orEmpty().any { it.length() == cut.toLong() })

        assertEquals(PackResult.Done, DebugPackInstall.fromLoopback(store, "pl", server.url))
        assertEquals(PackState.Installed, await(store) { it is PackState.Installed })
        assertEquals(1, store.installedForLanguage("pl")!!.version)
        val requests = server.awaitRequests(2)
        assertNull(requests[0]["range"])
        assertEquals("bytes=$cut-", requests[1]["range"])
    }

    @Test fun cancelStopsADownloadAndDiscardsItsPartialFile() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixtures"))
        val server = serveSlow(fixture.bytes, fixture.bytes.size / 2)
        val store = store(dir.resolve("store"), listOf(fixture.entry))
        assertEquals(PackResult.Done, DebugPackInstall.fromLoopback(store, "pl", server.url))
        await(store) { it is PackState.Downloading && it.percent > 0 }
        assertEquals(PackResult.Done, store.cancel("pl"))
        assertEquals(PackState.Available, store.state("pl"))
        assertNull(store.installedForLanguage("pl"))
        assertTrue(File(dir.resolve("store"), "partial").listFiles().orEmpty().none { it.length() > 0 })
        server.release()
        Thread.sleep(150)
        assertEquals(PackState.Available, store.state("pl"))
    }

    @Test fun failedUpdateKeepsTheWorkingVersionAndAGoodUpdateReplacesIt() {
        val dir = root()
        val v1 = PackTestFixtures.fixture(dir.resolve("v1"), version = 1)
        val storeV1 = store(dir.resolve("store"), listOf(v1.entry))
        installLocal(storeV1, v1)
        val v1Dir = storeV1.installedForLanguage("pl")!!.directory

        val invalidLayout = PackTestFixtures.defaultFiles(layoutBytes = "{not json\n".toByteArray())
        val badV2 = PackTestFixtures.fixture(dir.resolve("v2-bad"), version = 2, files = invalidLayout)
        val storeV2 = store(dir.resolve("store"), listOf(badV2.entry))
        assertTrue(storeV2.awaitBackgroundChecks())
        assertEquals(PackState.Installed, storeV2.state("pl"))
        assertEquals(1, storeV2.installedForLanguage("pl")!!.version)
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(storeV2, "pl", badV2.zip))
        assertEquals(PackState.Failed(PackError.Layout), await(storeV2) { it is PackState.Failed })
        val still = storeV2.installedForLanguage("pl")
        assertNotNull(still)
        assertEquals(1, still!!.version)
        assertEquals(v1Dir, still.directory)
        assertTrue(still.modelFile.isFile)
        val listing = storeV2.list().single()
        assertEquals(2, listing.version)
        assertEquals(1, listing.installedVersion)
        assertEquals(PackState.Failed(PackError.Layout), listing.state)

        // A subsequent good update switches the pointer atomically and cleans the old version directory.
        val goodV2 = PackTestFixtures.fixture(dir.resolve("v2-good"), version = 2)
        val storeV2Good = store(dir.resolve("store"), listOf(goodV2.entry))
        assertTrue(storeV2Good.awaitBackgroundChecks())
        assertEquals(1, storeV2Good.installedForLanguage("pl")!!.version)
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(storeV2Good, "pl", goodV2.zip))
        assertEquals(PackState.Installed, await(storeV2Good) { it is PackState.Installed })
        val updated = storeV2Good.installedForLanguage("pl")!!
        assertEquals(2, updated.version)
        assertEquals(2, storeV2Good.list().single().installedVersion)
        assertFalse("old version directory should be cleaned", v1Dir.exists())
    }

    @Test fun removalSucceedsWhileTheLanguageIsActiveAndLeavesThePrePackKeyboardPath() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixtures"))
        var changes = 0
        val store = store(dir, listOf(fixture.entry), onChanged = { changes++ })
        installLocal(store, fixture)
        val packDir = store.installedForLanguage("pl")!!.directory
        assertEquals(1, changes)

        // Polish can be the active typing language (packTargetFor returns "pl") and removal still succeeds.
        assertEquals("pl", packTargetFor(ly.anoma.hex.speech.DictationLanguage.Polish, null,
            ly.anoma.hex.speech.DictationLanguage.Polish))
        assertEquals(PackResult.Done, store.remove("pl"))
        assertEquals(PackState.Available, store.state("pl"))
        assertNull(store.installedForLanguage("pl"))
        assertFalse(packDir.exists())
        assertFalse(File(dir, "active-pl.txt").exists())
        assertEquals(2, changes)
        assertEquals(PackResult.Refused(PackError.NotInstalled), store.remove("pl"))
        assertEquals(PackState.Available, store.state("pl"))
    }

    @Test fun localInstallShowsInstallingNotAZeroPercentDownload() {
        val dir = root()
        // A large-enough validity list keeps extraction/validation alive long enough to observe the
        // Installing state without any test hook in the store.
        val words = (0 until 120_000).map { i ->
            val suffix = buildString {
                var n = i
                do {
                    append(('a' + n % 26).toChar())
                    n /= 26
                } while (n > 0)
            }
            "w$suffix"
        }
        val fixture = PackTestFixtures.fixture(dir.resolve("fixtures"),
            files = PackTestFixtures.defaultFiles(validWords = words))
        val store = store(dir, listOf(fixture.entry))
        val seen = Collections.synchronizedList(ArrayList<PackState>())
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val started = CountDownLatch(1)
        val poller = thread(start = true, name = "pack-state-poller") {
            started.countDown()
            while (!stop.get()) {
                val state = store.state("pl")
                synchronized(seen) { if (seen.lastOrNull() != state) seen.add(state) }
                if (state is PackState.Installed) break
                Thread.sleep(1)
            }
        }
        started.await(5, TimeUnit.SECONDS)
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(store, "pl", fixture.zip))
        assertEquals(PackState.Installed, await(store) { it is PackState.Installed })
        stop.set(true)
        poller.join(5_000)
        assertTrue("expected Installing while hashing/validating, saw $seen", seen.any { it is PackState.Installing })
        assertTrue("local inbox install must never show a 0% download, saw $seen",
            seen.none { it is PackState.Downloading })
    }

    @Test fun restartOfflineNeverRequestsNetworkAndReportsInstalled() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixtures"))
        val store = store(dir, listOf(fixture.entry))
        installLocal(store, fixture)

        var requests = 0
        val restarted = store(dir, listOf(fixture.entry.copy(url = DOWNLOAD_URL)), debug = false,
            connect = { requests++; throw IOException("offline") })
        assertTrue(restarted.awaitBackgroundChecks())
        assertEquals(PackState.Installed, restarted.state("pl"))
        assertEquals(1, restarted.list().single().installedVersion)
        assertNotNull(restarted.installedForLanguage("pl"))
        assertEquals(0, requests)
        assertEquals(PackState.Installed, restarted.list().single().state)
    }

    @Test fun downloadUsesGitHubReleaseAddressThenAllowedAssetHostWithPlainHeaders() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val calls = Collections.synchronizedList(ArrayList<URL>())
        val server = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> {
                    assertEquals("/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip",
                        req.targetPathOnly())
                    respond(socket, 302, "Found", headers = mapOf(
                        "Location" to RELEASE_ASSETS,
                        "Set-Cookie" to "session=secret",
                    ))
                }
                "release-assets.githubusercontent.com" -> {
                    assertEquals("/github-production-release-asset/pl-1.zip", req.targetPathOnly())
                    respond(socket, 200, "OK", body = fixture.bytes, headers = mapOf(
                        "Content-Type" to "application/zip",
                        "Set-Cookie" to "session=secret",
                    ))
                }
                else -> respond(socket, 500, "Unexpected host ${req.host()}")
            }
        }
        val store = store(dir.resolve("store"), listOf(entry), debug = false,
            connect = { server.connectWithCalls(calls, it) })
        assertTrue(store.list().single().downloadable)
        assertEquals(PackState.Available, store.state("pl"))
        assertTrue("listing/opening must not start a download", calls.isEmpty())

        assertEquals(PackResult.Done, store.install("pl"))
        assertEquals(PackState.Installed, await(store) { it is PackState.Installed })
        assertEquals(listOf(DOWNLOAD_URL, RELEASE_ASSETS), calls.map { it.toString() })
        val requests = server.awaitRecorded(2)
        assertEquals(2, requests.size)
        assertEquals("github.com", requests[0].host())
        assertEquals("release-assets.githubusercontent.com", requests[1].host())
        val allowedHeaders = setOf("request", "user-agent", "accept-encoding", "host", "accept", "connection")
        for (req in requests) {
            assertEquals("HexLanguagePackDownloader/1", req.headers["user-agent"])
            assertEquals("identity", req.headers["accept-encoding"])
            assertNull(req.headers["range"])
            assertFalse("no cookies on ${req.host()}", req.headers.containsKey("cookie"))
            assertFalse("no authorization on ${req.host()}", req.headers.containsKey("authorization"))
            assertTrue("unexpected identifying headers ${req.headers.keys - allowedHeaders}",
                req.headers.keys.all { it in allowedHeaders })
            assertFalse(req.headers["user-agent"]!!.contains("Android"))
            assertFalse(req.headers["user-agent"]!!.contains("Dalvik"))
        }
    }

    @Test fun bothAssetHostsAreAllowedRedirectTargetsWithinTheSmallLimit() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val calls = Collections.synchronizedList(ArrayList<URL>())
        val server = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> respond(socket, 302, "Found", headers = mapOf("Location" to RELEASE_ASSETS))
                "release-assets.githubusercontent.com" -> respond(socket, 302, "Found",
                    headers = mapOf("Location" to OBJECTS_URL))
                "objects.githubusercontent.com" -> respond(socket, 200, "OK", body = fixture.bytes,
                    headers = mapOf("Content-Type" to "application/zip"))
                else -> respond(socket, 500, "Unexpected host ${req.host()}")
            }
        }
        val store = store(dir.resolve("store"), listOf(entry), debug = false,
            connect = { server.connectWithCalls(calls, it) })
        store.install("pl")
        assertEquals(PackState.Installed, await(store) { it is PackState.Installed })
        assertEquals(listOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"),
            calls.map { it.host })
        val recorded = server.awaitRecorded(3)
        assertEquals("/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip", recorded[0].targetPathOnly())
        assertEquals("/github-production-release-asset/pl-1.zip", recorded[1].targetPathOnly())
        assertEquals("/github-production-release-asset/pl-1.zip", recorded[2].targetPathOnly())
        assertEquals("/github-production-release-asset/pl-1.zip", server.awaitRecorded(3)[2].targetPathOnly())
    }

    @Test fun redirectsOutsideThePolicyNeverConnectAndLoopsStopAtTheLimit() {
        val fixtureDir = root()
        val fixture = PackTestFixtures.fixture(fixtureDir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        for (bad in listOf(
            "https://github.com/login",
            "https://evil.example/pl-1.zip",
            "http://release-assets.githubusercontent.com/pl-1.zip",
            "https://release-assets.githubusercontent.com:8443/pl-1.zip",
            "https://user@objects.githubusercontent.com/pl-1.zip",
        )) {
            val dir = root()
            val calls = Collections.synchronizedList(ArrayList<URL>())
            val server = MappedServer { req, socket ->
                assertEquals("github.com", req.host())
                respond(socket, 302, "Found", headers = mapOf("Location" to bad))
            }
            val store = store(dir.resolve("store"), listOf(entry), debug = false,
                connect = { server.connectWithCalls(calls, it) })
            store.install("pl")
            assertEquals("$bad must be refused", PackState.Failed(PackError.UnsupportedHost),
                await(store) { it is PackState.Failed })
            assertEquals("only the initial github.com hop may connect for $bad", 1, calls.size)
            assertEquals("github.com", calls.single().host)
            assertNull(store.installedForLanguage("pl"))
        }

        // A redirect from an asset host back to github.com is refused too.
        val backDir = root()
        val backCalls = Collections.synchronizedList(ArrayList<URL>())
        val backServer = MappedServer { req, socket ->
            if (req.host() == "github.com") respond(socket, 302, "Found",
                headers = mapOf("Location" to RELEASE_ASSETS))
            else respond(socket, 302, "Found", headers = mapOf("Location" to DOWNLOAD_URL))
        }
        val backStore = store(backDir.resolve("store"), listOf(entry), debug = false,
            connect = { backServer.connectWithCalls(backCalls, it) })
        backStore.install("pl")
        assertEquals(PackState.Failed(PackError.UnsupportedHost), await(backStore) { it is PackState.Failed })
        assertEquals(listOf("github.com", "release-assets.githubusercontent.com"), backCalls.map { it.host })

        // A chain of asset-host redirects stops at the small limit instead of looping.
        val loopDir = root()
        val loopCalls = Collections.synchronizedList(ArrayList<URL>())
        val loopServer = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> respond(socket, 302, "Found",
                    headers = mapOf("Location" to "https://release-assets.githubusercontent.com/hop/1?token=1"))
                else -> {
                    val n = req.targetPathOnly().removePrefix("/hop/").toIntOrNull() ?: 0
                    val nextHost = if (req.host() == "release-assets.githubusercontent.com")
                        "objects.githubusercontent.com" else "release-assets.githubusercontent.com"
                    respond(socket, 302, "Found",
                        headers = mapOf("Location" to "https://$nextHost/hop/${n + 1}?token=$n"))
                }
            }
        }
        val loopStore = store(loopDir.resolve("store"), listOf(entry), debug = false,
            connect = { loopServer.connectWithCalls(loopCalls, it) })
        loopStore.install("pl")
        assertEquals(PackState.Failed(PackError.Server), await(loopStore) { it is PackState.Failed })
        assertEquals(1 + LanguagePackCatalogue.MAX_REDIRECTS, loopCalls.size)
        assertEquals("github.com", loopCalls.first().host)
        assertTrue(loopCalls.drop(1).all { it.host in LanguagePackCatalogue.redirectHosts })
        assertNull(loopStore.installedForLanguage("pl"))
    }

    @Test fun missingReleaseAssetShowsTryLaterAndDownloadStaysUsable() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val calls = Collections.synchronizedList(ArrayList<URL>())
        val published = AtomicBoolean(false)
        val server = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> if (!published.get()) {
                    respond(socket, 404, "Not Found",
                        body = "<!DOCTYPE html><html>Not Found</html>".toByteArray(),
                        headers = mapOf("Content-Type" to "text/html; charset=utf-8"))
                } else {
                    respond(socket, 302, "Found", headers = mapOf("Location" to RELEASE_ASSETS))
                }
                "release-assets.githubusercontent.com" -> respond(socket, 200, "OK", body = fixture.bytes,
                    headers = mapOf("Content-Type" to "application/zip"))
                else -> respond(socket, 500, "Unexpected host ${req.host()}")
            }
        }
        val store = store(dir.resolve("store"), listOf(entry), debug = false,
            connect = { server.connectWithCalls(calls, it) })
        store.install("pl")
        assertEquals(PackState.Failed(PackError.Unavailable), await(store) { it is PackState.Failed })
        assertNull(store.installedForLanguage("pl"))
        val info = store.list().single()
        assertTrue("404 keeps Download usable", info.downloadable)
        assertEquals(PackState.Failed(PackError.Unavailable), info.state)
        assertTrue("404 leaves no partial pack",
            File(dir.resolve("store"), "partial").listFiles().orEmpty().none { it.isFile && it.length() > 0 })
        assertEquals(listOf(DOWNLOAD_URL), calls.map { it.toString() })

        // The same tap works once the asset exists.
        published.set(true)
        calls.clear()
        assertEquals(PackResult.Done, store.install("pl"))
        assertEquals(PackState.Installed, await(store) { it is PackState.Installed })
        assertEquals(listOf(DOWNLOAD_URL, RELEASE_ASSETS), calls.map { it.toString() })
    }

    @Test fun htmlInsteadOfFileWrongSizeAndWrongHashAreRejected() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        fun storeFor(name: String, calls: MutableList<URL>, asset: (Socket) -> Unit): LanguagePackStore {
            val server = MappedServer { req, socket ->
                when (req.host()) {
                    "github.com" -> respond(socket, 302, "Found", headers = mapOf("Location" to RELEASE_ASSETS))
                    "release-assets.githubusercontent.com" -> asset(socket)
                    else -> respond(socket, 500, "Unexpected host ${req.host()}")
                }
            }
            return store(dir.resolve(name), listOf(entry), debug = false,
                connect = { server.connectWithCalls(calls, it) })
        }
        fun noPartial(name: String) {
            assertTrue("partial pack left for $name",
                File(dir.resolve(name), "partial").listFiles().orEmpty().none { it.isFile && it.length() > 0 })
        }

        val htmlCalls = Collections.synchronizedList(ArrayList<URL>())
        val htmlStore = storeFor("store-html", htmlCalls) { socket ->
            respond(socket, 200, "OK", body = "<!DOCTYPE html><html>Sign in to GitHub</html>".toByteArray(),
                headers = mapOf("Content-Type" to "text/html; charset=utf-8"))
        }
        htmlStore.install("pl")
        assertEquals(PackState.Failed(PackError.Server), await(htmlStore) { it is PackState.Failed })
        assertNull(htmlStore.installedForLanguage("pl"))
        assertEquals(2, htmlCalls.size)
        noPartial("store-html")

        val sniffCalls = Collections.synchronizedList(ArrayList<URL>())
        val sniffStore = storeFor("store-sniff", sniffCalls) { socket ->
            respond(socket, 200, "OK", body = "<html><body>Sign in</body></html>".toByteArray(),
                headers = mapOf("Content-Type" to "application/octet-stream"))
        }
        sniffStore.install("pl")
        assertEquals(PackState.Failed(PackError.Server), await(sniffStore) { it is PackState.Failed })
        assertNull(sniffStore.installedForLanguage("pl"))
        noPartial("store-sniff")

        val sizeCalls = Collections.synchronizedList(ArrayList<URL>())
        val wrongSize = fixture.bytes.copyOf(fixture.bytes.size - 16)
        val sizeStore = storeFor("store-size", sizeCalls) { socket ->
            respond(socket, 200, "OK", body = wrongSize, headers = mapOf("Content-Type" to "application/zip"))
        }
        sizeStore.install("pl")
        assertEquals(PackState.Failed(PackError.Server), await(sizeStore) { it is PackState.Failed })
        assertNull(sizeStore.installedForLanguage("pl"))
        assertEquals(2, sizeCalls.size)
        noPartial("store-size")

        val hashCalls = Collections.synchronizedList(ArrayList<URL>())
        val changed = fixture.bytes.copyOf()
        changed[changed.size / 2] = (changed[changed.size / 2].toInt() xor 1).toByte()
        val hashStore = storeFor("store-hash", hashCalls) { socket ->
            respond(socket, 200, "OK", body = changed, headers = mapOf("Content-Type" to "application/zip"))
        }
        hashStore.install("pl")
        assertEquals(PackState.Failed(PackError.Checksum), await(hashStore) { it is PackState.Failed })
        assertNull(hashStore.installedForLanguage("pl"))
        assertEquals(2, hashCalls.size)
        noPartial("store-hash")
    }

    @Test fun droppedConnectionResumesFromGitHubWithRangeHonouredOrIgnored() {
        for (honored in listOf(true, false)) {
            val dir = root()
            val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
            val entry = fixture.entry.copy(url = DOWNLOAD_URL)
            val cut = fixture.bytes.size / 2
            val calls = Collections.synchronizedList(ArrayList<URL>())
            val githubHits = AtomicInteger(0)
            val server = MappedServer { req, socket ->
                when (req.host()) {
                    "github.com" -> {
                        assertEquals("/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip",
                            req.targetPathOnly())
                        val n = githubHits.incrementAndGet()
                        respond(socket, 302, "Found", headers = mapOf("Location" to
                            "https://release-assets.githubusercontent.com/github-production-release-asset/pl-1.zip?token=$n"))
                    }
                    "release-assets.githubusercontent.com" -> {
                        val range = req.headers["range"]
                        if (range == null) {
                            respond(socket, 200, "OK", body = fixture.bytes,
                                declaredLength = fixture.bytes.size, sendBytes = cut,
                                headers = mapOf("Content-Type" to "application/zip"))
                        } else {
                            val from = range.removePrefix("bytes=").substringBefore('-').toInt()
                            assertEquals(cut, from)
                            if (honored) {
                                respond(socket, 206, "Partial Content",
                                    body = fixture.bytes.copyOfRange(from, fixture.bytes.size), headers = mapOf(
                                        "Content-Type" to "application/zip",
                                        "Content-Range" to "bytes $from-${fixture.bytes.size - 1}/${fixture.bytes.size}",
                                    ))
                            } else {
                                respond(socket, 200, "OK", body = fixture.bytes,
                                    headers = mapOf("Content-Type" to "application/zip"))
                            }
                        }
                    }
                    else -> respond(socket, 500, "Unexpected host ${req.host()}")
                }
            }
            val store = store(dir.resolve("store"), listOf(entry), debug = false,
                connect = { server.connectWithCalls(calls, it) })
            store.install("pl")
            assertEquals(PackState.Failed(PackError.Network), await(store) { it is PackState.Failed })
            assertNull(store.installedForLanguage("pl"))
            val partDir = File(dir.resolve("store"), "partial")
            assertTrue("partial download kept for resume, files=${partDir.listFiles()?.map { it.length() }}",
                partDir.listFiles().orEmpty().any { it.length() == cut.toLong() })
            assertEquals(2, calls.size)
            assertEquals(listOf("github.com", "release-assets.githubusercontent.com"), calls.map { it.host })

            // Resume starts again at github.com, follows a fresh signed redirect, and honours/ignores Range.
            store.install("pl")
            assertEquals(PackState.Installed, await(store) { it is PackState.Installed })
            val allCalls = calls.toList()
            assertEquals(4, allCalls.size)
            assertEquals("resume must start at github.com", "github.com", allCalls[2].host)
            assertEquals("/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip", allCalls[2].path)
            assertEquals("release-assets.githubusercontent.com", allCalls[3].host)
            assertEquals("fresh signed address", "token=2", allCalls[3].query)
            assertFalse(allCalls[3].toString() == allCalls[1].toString())
            val records = server.awaitRecorded(4)
            assertEquals(4, records.size)
            assertNull("initial github.com request starts without Range", records[2].headers["range"])
            assertEquals("bytes=$cut-", records[3].headers["range"])
            assertEquals(1, store.installedForLanguage("pl")!!.version)
            assertTrue("completed partial removed", partDir.listFiles().orEmpty().none { it.length() > 0 })
        }
    }

    @Test fun aBadResumedPartialIsDiscardedAndFetchedOnceFromZero() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val cut = fixture.bytes.size / 2
        val partialDir = File(dir.resolve("store"), "partial").apply { mkdirs() }
        File(partialDir, "pl-${entry.sha256.take(16)}.part").writeBytes(ByteArray(cut) { 1 })
        val calls = Collections.synchronizedList(ArrayList<URL>())
        val server = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> respond(socket, 302, "Found", headers = mapOf("Location" to RELEASE_ASSETS))
                "release-assets.githubusercontent.com" -> {
                    val range = req.headers["range"]
                    if (range == null) {
                        respond(socket, 200, "OK", body = fixture.bytes,
                            headers = mapOf("Content-Type" to "application/zip"))
                    } else {
                        val from = range.removePrefix("bytes=").substringBefore('-').toInt()
                        respond(socket, 206, "Partial Content",
                            body = fixture.bytes.copyOfRange(from, fixture.bytes.size), headers = mapOf(
                                "Content-Type" to "application/zip",
                                "Content-Range" to "bytes $from-${fixture.bytes.size - 1}/${fixture.bytes.size}",
                            ))
                    }
                }
                else -> respond(socket, 500, "Unexpected host ${req.host()}")
            }
        }
        val store = store(dir.resolve("store"), listOf(entry), debug = false,
            connect = { server.connectWithCalls(calls, it) })
        store.install("pl")
        assertEquals(PackState.Installed, await(store) { it is PackState.Installed })
        val urls = calls.toList()
        assertEquals(4, urls.size)
        assertEquals(listOf("github.com", "release-assets.githubusercontent.com",
            "github.com", "release-assets.githubusercontent.com"), urls.map { it.host })
        val records = server.awaitRecorded(4)
        assertEquals(4, records.size)
        assertNull(records[0].headers["range"])
        assertEquals("bytes=$cut-", records[1].headers["range"])
        assertNull("fresh retry sends no Range", records[3].headers["range"])
        assertTrue(partialDir.listFiles().orEmpty().none { it.length() > 0 })
        assertEquals(1, store.installedForLanguage("pl")!!.version)
    }

    @Test fun packWaitStateFollowsTheSpeechModelMobileDataRules() {
        val cases = listOf(
            Triple<Boolean?, Boolean, Boolean>(false, false, true),
            Triple<Boolean?, Boolean, Boolean>(false, true, false),
            Triple<Boolean?, Boolean, Boolean>(true, false, false),
            Triple<Boolean?, Boolean, Boolean>(null, false, false),
        )
        for ((metered, chosen, shouldWait) in cases) {
            val dir = root()
            val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
            val entry = fixture.entry.copy(url = DOWNLOAD_URL)
            val calls = Collections.synchronizedList(ArrayList<URL>())
            val store = store(dir.resolve("store"), listOf(entry), debug = false, connect = {
                calls.add(it); throw IOException("offline injected connection")
            }, unmetered = { metered }, mobileDataChosen = { chosen })
            store.install("pl")
            if (shouldWait) {
                assertEquals(PackState.WaitingForWifi, store.state("pl"))
                assertTrue("must not connect while waiting for Wi-Fi", calls.isEmpty())
            } else {
                assertEquals(PackState.Failed(PackError.Network), await(store) { it is PackState.Failed })
                assertTrue("should start immediately for metered=$metered chosen=$chosen", calls.isNotEmpty())
            }
        }

        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val calls = Collections.synchronizedList(ArrayList<URL>())
        val chosen = AtomicBoolean(false)
        val remembered = Collections.synchronizedList(ArrayList<Boolean>())
        val server = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> respond(socket, 302, "Found", headers = mapOf("Location" to RELEASE_ASSETS))
                "release-assets.githubusercontent.com" -> respond(socket, 200, "OK", body = fixture.bytes)
                else -> respond(socket, 500, "Unexpected")
            }
        }
        val store = store(dir.resolve("store"), listOf(entry), debug = false,
            connect = { server.connectWithCalls(calls, it) }, unmetered = { false },
            mobileDataChosen = { chosen.get() },
            rememberMobileData = { _, value -> chosen.set(value); remembered.add(value) })
        store.install("pl")
        assertEquals(PackState.WaitingForWifi, store.state("pl"))
        assertTrue(calls.isEmpty())
        assertTrue(remembered.isEmpty())
        assertEquals(PackResult.Done, store.useMobileData("pl"))
        assertEquals(PackState.Installed, await(store) { it is PackState.Installed })
        assertEquals(listOf(true, false), remembered.toList())
        assertFalse("mobile choice forgotten after install", chosen.get())
        assertEquals(listOf(DOWNLOAD_URL, RELEASE_ASSETS), calls.map { it.toString() })
    }

    @Test fun cancelWorksAtEveryStageAndNoSpaceIsReportedBeforeConnecting() {
        val fixtureDir = root()
        val fixture = PackTestFixtures.fixture(fixtureDir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)

        // Waiting for Wi-Fi: cancel returns to Available without connecting and clears the mobile choice.
        val waitDir = root()
        val waitCalls = Collections.synchronizedList(ArrayList<URL>())
        var waitChosen = false
        val waitRemembered = ArrayList<Boolean>()
        val waitStore = store(waitDir.resolve("store"), listOf(entry), debug = false, connect = {
            waitCalls.add(it); throw IOException("offline")
        }, unmetered = { false }, mobileDataChosen = { waitChosen },
            rememberMobileData = { _, value -> waitChosen = value; waitRemembered.add(value) })
        waitStore.install("pl")
        assertEquals(PackState.WaitingForWifi, waitStore.state("pl"))
        assertEquals(PackResult.Done, waitStore.cancel("pl"))
        assertEquals(PackState.Available, waitStore.state("pl"))
        assertTrue(waitCalls.isEmpty())
        assertFalse(waitChosen)
        assertTrue(waitRemembered.isNotEmpty())

        // Failed: cancel clears the error and partial file.
        val failDir = root()
        val failServer = MappedServer { _, socket -> respond(socket, 404, "Not Found") }
        val failStore = store(failDir.resolve("store"), listOf(entry), debug = false,
            connect = { failServer.connectWithCalls(Collections.synchronizedList(ArrayList()), it) })
        failStore.install("pl")
        assertEquals(PackState.Failed(PackError.Unavailable), await(failStore) { it is PackState.Failed })
        assertEquals(PackResult.Done, failStore.cancel("pl"))
        assertEquals(PackState.Available, failStore.state("pl"))
        assertTrue(File(failDir.resolve("store"), "partial").listFiles().orEmpty().none { it.isFile && it.length() > 0 })

        // Downloading: cancel closes the transfer, removes the partial and leaves Available.
        val downDir = root()
        val cut = fixture.bytes.size / 2
        val release = CountDownLatch(1)
        val downServer = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> respond(socket, 302, "Found", headers = mapOf("Location" to RELEASE_ASSETS))
                else -> {
                    val out = socket.getOutputStream()
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\n" +
                        "Content-Length: ${fixture.bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                    out.write(fixture.bytes, 0, cut)
                    out.flush()
                    release.await(5, TimeUnit.SECONDS)
                }
            }
        }
        val downStore = store(downDir.resolve("store"), listOf(entry), debug = false,
            connect = { downServer.connectWithCalls(Collections.synchronizedList(ArrayList()), it) })
        downStore.install("pl")
        val downloading = await(downStore, timeoutMs = 15_000) {
            it is PackState.Downloading && it.percent > 0
        }
        assertTrue(downloading is PackState.Downloading)
        assertEquals(PackResult.Done, downStore.cancel("pl"))
        assertEquals(PackState.Available, downStore.state("pl"))
        release.countDown()
        Thread.sleep(150)
        assertEquals(PackState.Available, downStore.state("pl"))
        assertNull(downStore.installedForLanguage("pl"))
        assertTrue(File(downDir.resolve("store"), "partial").listFiles().orEmpty()
            .none { it.isFile && it.length() > 0 })

        // Installing: cancel wins over verification/unpacking and leaves no active pointer or pack.
        val instDir = root()
        val words = (0 until 120_000).map { i ->
            val suffix = buildString {
                var n = i
                do {
                    append(('a' + n % 26).toChar())
                    n /= 26
                } while (n > 0)
            }
            "w$suffix"
        }
        val big = PackTestFixtures.fixture(instDir.resolve("fixture"),
            files = PackTestFixtures.defaultFiles(validWords = words))
        val instEntry = big.entry.copy(url = DOWNLOAD_URL)
        val instServer = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> respond(socket, 302, "Found", headers = mapOf("Location" to RELEASE_ASSETS))
                "release-assets.githubusercontent.com" -> respond(socket, 200, "OK", body = big.bytes)
                else -> respond(socket, 500, "Unexpected")
            }
        }
        val instCalls = Collections.synchronizedList(ArrayList<URL>())
        val instStore = store(instDir.resolve("store"), listOf(instEntry), debug = false,
            connect = { instServer.connectWithCalls(instCalls, it) })
        instStore.install("pl")
        val installDeadline = System.currentTimeMillis() + 15_000
        while (instStore.state("pl") != PackState.Installing && System.currentTimeMillis() < installDeadline) {
            if (instStore.state("pl") is PackState.Failed) fail("install failed before Installing: ${instStore.state("pl")}")
            Thread.sleep(1)
        }
        assertEquals(PackState.Installing, instStore.state("pl"))
        assertEquals(PackResult.Done, instStore.cancel("pl"))
        assertEquals(PackState.Available, instStore.state("pl"))
        val cleanDeadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < cleanDeadline &&
            File(instDir.resolve("store"), "staging").listFiles().orEmpty().any { it.exists() }) Thread.sleep(10)
        assertNull(instStore.installedForLanguage("pl"))
        assertFalse(File(instDir.resolve("store"), "active-pl.txt").exists())
        assertTrue(File(instDir.resolve("store"), "staging").listFiles().orEmpty().none { it.exists() })
        assertEquals(PackState.Available, instStore.state("pl"))
        // The cancelled install left the store usable for a fresh tap.
        instStore.install("pl")
        assertEquals(PackState.Installed, await(instStore) { it is PackState.Installed })

        // No space: reported before any connection, with Download usable when space returns.
        val spaceDir = root()
        val free = AtomicLong(0)
        val spaceCalls = Collections.synchronizedList(ArrayList<URL>())
        val spaceServer = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> respond(socket, 302, "Found", headers = mapOf("Location" to RELEASE_ASSETS))
                "release-assets.githubusercontent.com" -> respond(socket, 200, "OK", body = fixture.bytes)
                else -> respond(socket, 500, "Unexpected")
            }
        }
        val spaceStore = store(spaceDir.resolve("store"), listOf(entry), debug = false,
            connect = { spaceServer.connectWithCalls(spaceCalls, it) }, space = { free.get() })
        spaceStore.install("pl")
        assertEquals(PackState.Failed(PackError.Space), await(spaceStore) { it is PackState.Failed })
        assertTrue("no connection may open when space is insufficient", spaceCalls.isEmpty())
        assertNull(spaceStore.installedForLanguage("pl"))
        val unpacked = fixture.files.values.sumOf { it.size.toLong() }
        free.set(fixture.bytes.size.toLong() + unpacked + 4_000_001L)
        spaceStore.install("pl")
        assertEquals(PackState.Installed, await(spaceStore) { it is PackState.Installed })
        assertEquals(listOf(DOWNLOAD_URL, RELEASE_ASSETS), spaceCalls.map { it.toString() })
    }

    @Test fun waitingPackContinuesOnTheSpeechModelForegroundAndNetworkTriggers() {
        // A: metered tap, foreground while still metered stays waiting, then the unmetered network callback starts it.
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val calls = Collections.synchronizedList(ArrayList<URL>())
        val unmetered = AtomicReference<Boolean?>(false)
        val server = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> respond(socket, 302, "Found", headers = mapOf("Location" to RELEASE_ASSETS))
                "release-assets.githubusercontent.com" -> respond(socket, 200, "OK", body = fixture.bytes)
                else -> respond(socket, 500, "Unexpected")
            }
        }
        val store = store(dir.resolve("store"), listOf(entry), debug = false,
            connect = { server.connectWithCalls(calls, it) }, unmetered = { unmetered.get() })
        val wake = PackWake({ store.onAppForeground() }, { store.onNetworkAvailable() })
        store.install("pl")
        assertEquals(PackState.WaitingForWifi, store.state("pl"))
        assertTrue(calls.isEmpty())
        wake.activityStarted()
        assertEquals(PackState.WaitingForWifi, store.state("pl"))
        assertTrue("foreground while still metered must not connect", calls.isEmpty())
        unmetered.set(true)
        wake.networkAvailable()
        assertEquals(PackState.Installed, await(store) { it is PackState.Installed })
        assertEquals(listOf("github.com", "release-assets.githubusercontent.com"), calls.map { it.host })

        // B: the network becomes unmetered while the app is backgrounded: nothing starts; opening a screen does.
        val dir2 = root()
        val fixture2 = PackTestFixtures.fixture(dir2.resolve("fixture"))
        val entry2 = fixture2.entry.copy(url = DOWNLOAD_URL)
        val calls2 = Collections.synchronizedList(ArrayList<URL>())
        val unmetered2 = AtomicReference<Boolean?>(false)
        val server2 = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> respond(socket, 302, "Found", headers = mapOf("Location" to RELEASE_ASSETS))
                "release-assets.githubusercontent.com" -> respond(socket, 200, "OK", body = fixture2.bytes)
                else -> respond(socket, 500, "Unexpected")
            }
        }
        val store2 = store(dir2.resolve("store"), listOf(entry2), debug = false,
            connect = { server2.connectWithCalls(calls2, it) }, unmetered = { unmetered2.get() })
        val wake2 = PackWake({ store2.onAppForeground() }, { store2.onNetworkAvailable() })
        store2.install("pl")
        assertEquals(PackState.WaitingForWifi, store2.state("pl"))
        unmetered2.set(true)
        wake2.networkAvailable()
        assertEquals(PackState.WaitingForWifi, store2.state("pl"))
        assertTrue("background network callback must not start", calls2.isEmpty())
        wake2.activityStarted()
        assertEquals(PackState.Installed, await(store2) { it is PackState.Installed })
        assertEquals(listOf("github.com", "release-assets.githubusercontent.com"), calls2.map { it.host })
    }

    @Test fun cancelRemoveAndCompletedInstallationEndWaitingConsent() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val calls = Collections.synchronizedList(ArrayList<URL>())
        val unmetered = AtomicReference<Boolean?>(false)
        val server = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> respond(socket, 302, "Found", headers = mapOf("Location" to RELEASE_ASSETS))
                "release-assets.githubusercontent.com" -> respond(socket, 200, "OK", body = fixture.bytes)
                else -> respond(socket, 500, "Unexpected")
            }
        }
        val store = store(dir.resolve("store"), listOf(entry), debug = false,
            connect = { server.connectWithCalls(calls, it) }, unmetered = { unmetered.get() })
        val wake = PackWake({ store.onAppForeground() }, { store.onNetworkAvailable() })
        wake.activityStarted()
        store.install("pl")
        assertEquals(PackState.WaitingForWifi, store.state("pl"))
        assertEquals(PackResult.Done, store.cancel("pl"))
        assertEquals(PackState.Available, store.state("pl"))
        unmetered.set(true)
        wake.networkAvailable()
        wake.activityStarted()
        store.onAppForeground()
        store.onNetworkAvailable()
        assertEquals(PackState.Available, store.state("pl"))
        assertTrue("cancel ends the consent: no download may start", calls.isEmpty())
        assertTrue("cancelled waiting never even opened a connection", server.awaitRecorded(0).isEmpty())

        // A fresh tap on Wi-Fi completes, and neither a network callback nor reopening the page repeats it.
        store.install("pl")
        assertEquals(PackState.Installed, await(store) { it is PackState.Installed })
        val afterInstall = calls.size
        wake.activityStopped()
        wake.networkAvailable()
        wake.activityStarted()
        store.onAppForeground()
        store.onNetworkAvailable()
        assertEquals(PackState.Installed, store.state("pl"))
        assertEquals("completed installation ends the consent", afterInstall, calls.size)

        // Remove also ends the download consent; a returning network cannot start it again.
        assertEquals(PackResult.Done, store.remove("pl"))
        assertEquals(PackState.Available, store.state("pl"))
        unmetered.set(false)
        wake.networkAvailable()
        store.onAppForeground()
        store.onNetworkAvailable()
        assertEquals(PackState.Available, store.state("pl"))
        assertEquals("remove ends the consent", afterInstall, calls.size)
    }

    @Test fun restartWhileWaitingShowsDownloadAgainAndStartsOnlyOnTap() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val firstCalls = Collections.synchronizedList(ArrayList<URL>())
        val first = store(dir.resolve("store"), listOf(entry), debug = false,
            connect = { firstCalls.add(it); throw IOException("must not connect while waiting") },
            unmetered = { false })
        first.install("pl")
        assertEquals(PackState.WaitingForWifi, first.state("pl"))
        assertTrue(firstCalls.isEmpty())

        // New process (store instance) after the app was closed while waiting: the row is honestly Download again,
        // not a permanent waiting line, and no trigger starts anything without a fresh tap.
        val calls = Collections.synchronizedList(ArrayList<URL>())
        val server = MappedServer { req, socket ->
            when (req.host()) {
                "github.com" -> respond(socket, 302, "Found", headers = mapOf("Location" to RELEASE_ASSETS))
                "release-assets.githubusercontent.com" -> respond(socket, 200, "OK", body = fixture.bytes)
                else -> respond(socket, 500, "Unexpected")
            }
        }
        val restarted = store(dir.resolve("store"), listOf(entry), debug = false,
            connect = { server.connectWithCalls(calls, it) }, unmetered = { true })
        assertEquals(PackState.Available, restarted.state("pl"))
        val row = restarted.list().single()
        assertEquals(PackState.Available, row.state)
        assertTrue("row honestly shows Download again", row.downloadable)
        val wake = PackWake({ restarted.onAppForeground() }, { restarted.onNetworkAvailable() })
        wake.activityStarted()
        wake.networkAvailable()
        restarted.onAppForeground()
        restarted.onNetworkAvailable()
        assertEquals(PackState.Available, restarted.state("pl"))
        assertTrue("no earlier tap in this process means no start", calls.isEmpty())

        restarted.install("pl")
        assertEquals(PackState.Installed, await(restarted) { it is PackState.Installed })
        assertEquals(listOf("github.com", "release-assets.githubusercontent.com"), calls.map { it.host })
    }

    @Test fun packWakeUsesTheSpeechModelForegroundAndNetworkTriggerRules() {
        var foreground = 0
        var network = 0
        val wake = PackWake({ foreground++ }, { network++ })
        wake.networkAvailable()
        assertEquals("background network callback does nothing", 0, network)
        wake.activityStopped()
        wake.activityStarted()
        assertEquals("first started screen wakes waiting packs once", 1, foreground)
        wake.activityStarted()
        assertEquals("a second screen does not double-wake", 1, foreground)
        wake.networkAvailable()
        assertEquals("foreground unmetered network wakes", 1, network)
        wake.activityStopped()
        wake.networkAvailable()
        assertEquals("still one screen in front", 2, network)
        wake.activityStopped()
        wake.networkAvailable()
        assertEquals("background again: network callback does nothing", 2, network)
    }

    // --- loopback servers ---------------------------------------------------------------------------------

    private interface CloseableServer : AutoCloseable {
        val url: String
        fun awaitRequests(count: Int): List<Map<String, String>>
        fun release() {}
        override fun close()
    }

    private fun readHeaders(socket: Socket): MutableMap<String, String> {
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
        val headers = linkedMapOf<String, String>()
        val request = reader.readLine() ?: return headers
        headers["request"] = request
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        return headers
    }

    private fun serveResume(data: ByteArray, cut: Int): CloseableServer {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val requests = Collections.synchronizedList(ArrayList<Map<String, String>>())
        val thread = thread(start = true, name = "pack-resume-test") {
            try {
                repeat(2) {
                    server.accept().use { socket ->
                        val headers = readHeaders(socket)
                        requests.add(headers)
                        val out = socket.getOutputStream()
                        val range = headers["range"]
                        if (range == null) {
                            out.write(("HTTP/1.1 200 OK\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n")
                                .toByteArray(Charsets.ISO_8859_1))
                            out.write(data, 0, cut)
                            out.flush()
                        } else {
                            val from = range.removePrefix("bytes=").substringBefore('-').toInt()
                            assertEquals(cut, from)
                            out.write(("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $from-${data.size - 1}/${data.size}\r\n" +
                                "Content-Length: ${data.size - from}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                            out.write(data, from, data.size - from)
                            out.flush()
                        }
                    }
                }
            } catch (_: IOException) {
                // The test closes the server after it got what it needed.
            }
        }
        return object : CloseableServer {
            override val url = "http://127.0.0.1:${server.localPort}/pl-1.zip"
            override fun awaitRequests(count: Int): List<Map<String, String>> {
                val end = System.currentTimeMillis() + 10_000
                while (requests.size < count && System.currentTimeMillis() < end) Thread.sleep(15)
                return requests.toList()
            }
            override fun close() {
                runCatching { server.close() }
                thread.join(1_000)
            }
        }.also { servers += it }
    }

    private fun serveSlow(data: ByteArray, first: Int): CloseableServer {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val thread = thread(start = true, name = "pack-slow-test") {
            try {
                server.accept().use { socket ->
                    readHeaders(socket)
                    val out = socket.getOutputStream()
                    out.write(("HTTP/1.1 200 OK\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n")
                        .toByteArray(Charsets.ISO_8859_1))
                    out.write(data, 0, first)
                    out.flush()
                    started.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            } catch (_: IOException) {
            } catch (_: SocketException) {
            }
        }
        return object : CloseableServer {
            override val url = "http://127.0.0.1:${server.localPort}/pl-1.zip"
            override fun awaitRequests(count: Int): List<Map<String, String>> = emptyList()
            override fun release() = release.countDown()
            override fun close() {
                release.countDown()
                runCatching { server.close() }
                thread.join(1_000)
            }
        }.also { servers += it }
    }

    private data class RecordedRequest(val raw: String, val path: String, val headers: Map<String, String>) {
        fun host(): String = path.removePrefix("/").substringBefore('/')
        fun targetPath(): String = "/" + path.removePrefix("/").substringAfter('/', "")
        fun targetPathOnly(): String = targetPath().substringBefore('?')
    }

    /** A local HTTP server whose paths carry the original allowed host name; injected connections map
     * github.com and the GitHub asset hosts to it, so no test ever contacts GitHub. */
    private inner class MappedServer(
        private val handler: (RecordedRequest, Socket) -> Unit,
    ) : CloseableServer {
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val clients = Collections.synchronizedList(ArrayList<Socket>())
        private val recorded = Collections.synchronizedList(ArrayList<RecordedRequest>())
        private val acceptThread = thread(start = true, name = "pack-mapped-test") {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                clients.add(client)
                thread(start = true) {
                    try {
                        client.use { socket ->
                            val headers = readHeaders(socket)
                            val raw = headers["request"] ?: return@use
                            val path = raw.split(' ').getOrNull(1) ?: return@use
                            val req = RecordedRequest(raw, path, HashMap(headers))
                            recorded.add(req)
                            handler(req, client)
                        }
                    } catch (_: IOException) {
                    } catch (_: SocketException) {
                    } finally {
                        clients.remove(client)
                    }
                }
            }
        }

        override val url: String get() = "http://127.0.0.1:${server.localPort}/"

        fun awaitRecorded(count: Int, timeoutMs: Long = 15_000): List<RecordedRequest> {
            val end = System.currentTimeMillis() + timeoutMs
            while (recorded.size < count && System.currentTimeMillis() < end) Thread.sleep(5)
            return recorded.toList()
        }

        fun connectWithCalls(calls: MutableList<URL>, target: URL): HttpURLConnection {
            calls.add(target)
            val host = target.host.lowercase(java.util.Locale.ROOT)
            return URL("http://127.0.0.1:${server.localPort}/$host${target.file}")
                .openConnection() as HttpURLConnection
        }

        override fun awaitRequests(count: Int): List<Map<String, String>> =
            awaitRecorded(count).map { it.headers }

        override fun release() {}

        override fun close() {
            runCatching { server.close() }
            synchronized(clients) { clients.toList() }.forEach { runCatching { it.close() } }
            acceptThread.join(1_000)
        }

        init {
            servers += this
        }
    }

    private fun respond(
        socket: Socket,
        code: Int,
        status: String,
        body: ByteArray = ByteArray(0),
        headers: Map<String, String> = emptyMap(),
        declaredLength: Int = body.size,
        sendBytes: Int = body.size,
    ) {
        val out = socket.getOutputStream()
        val head = buildString {
            append("HTTP/1.1 $code $status\r\n")
            for ((name, value) in headers) append("$name: $value\r\n")
            append("Content-Length: $declaredLength\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        if (sendBytes > 0 && body.isNotEmpty()) out.write(body, 0, minOf(sendBytes, body.size))
        out.flush()
    }
}
