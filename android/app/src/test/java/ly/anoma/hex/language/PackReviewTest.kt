package ly.anoma.hex.language

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import ly.anoma.hex.typing.TypingModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Reproductions for the independent installer review: job ownership races, HXTM structural validation,
 * immediate disconnect on Cancel/Remove, pinned unpacked space, startup cleanup and restored-pack checks. */
class PackReviewTest {
    private companion object {
        const val DOWNLOAD_URL =
            "https://github.com/vuhungthang/hex-languages/releases/download/pl-1/pl-1.zip"
    }

    private val roots = ArrayList<File>()
    private val releases = ArrayList<() -> Unit>()

    @After fun cleanUp() {
        releases.forEach { runCatching(it) }
        roots.forEach { runCatching { it.deleteRecursively() } }
    }

    private fun root(): File = createTempDirectory("hex-pack-review").toFile().also { roots += it }
    private fun hold(latch: CountDownLatch) { releases += { latch.countDown() } }

    private fun store(dir: File, catalogue: List<CatalogueEntry>, debug: Boolean = false,
                      space: () -> Long = { dir.usableSpace },
                      connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
                      gate: CountDownLatch? = null): LanguagePackStore =
        LanguagePackStore(root = dir, appVersionCode = 8, catalogue = catalogue, debug = debug,
            connect = connect, usableSpace = space, maintenanceGate = gate)

    private fun awaitState(store: LanguagePackStore, id: String = "pl", timeoutMs: Long = 5000,
                           what: (PackState) -> Boolean): PackState {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            val state = store.state(id)
            if (what(state)) return state
            if (System.currentTimeMillis() > end) fail("state never matched; last $state")
            Thread.sleep(10)
        }
    }

    private fun installLocal(store: LanguagePackStore, fixture: PackTestFixtures.Fixture, id: String = "pl") {
        assertEquals(PackResult.Done, DebugPackInstall.fromFile(store, id, fixture.zip))
        awaitState(store, id) { it is PackState.Installed }
    }

    private fun poll(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return true
            Thread.sleep(10)
        }
        return runCatching(condition).getOrDefault(false)
    }

    private open class ScriptedHttp(
        url: URL,
        private val headers: Map<String, String> = emptyMap(),
        private val body: () -> InputStream = { ByteArrayInputStream(ByteArray(0)) },
        private val response: () -> Int = { 200 },
        private val onDisconnect: () -> Unit = {},
    ) : HttpURLConnection(url) {
        @Volatile var disconnectCount = 0
        override fun disconnect() { disconnectCount++; onDisconnect() }
        override fun usingProxy(): Boolean = false
        override fun connect() { connected = true }
        override fun getResponseCode(): Int = response()
        override fun getHeaderField(name: String?): String? = headers[name]
        override fun getInputStream(): InputStream = body()
        override fun getResponseMessage(): String = ""
    }

    /** Delivers [prefix], then holds the next read until [allowRest] opens (or fails after timeout), then
     * delivers [rest] and EOF. */
    private class HoldAfterPrefixStream(
        private val prefix: ByteArray,
        private val rest: ByteArray,
        private val allowRest: CountDownLatch,
        private val prefixDelivered: CountDownLatch,
    ) : InputStream() {
        private var prefixPos = 0
        private var restPos = 0
        private var waited = false

        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (prefixPos < prefix.size) {
                val n = minOf(len, prefix.size - prefixPos)
                System.arraycopy(prefix, prefixPos, b, off, n)
                prefixPos += n
                if (prefixPos == prefix.size) prefixDelivered.countDown()
                return n
            }
            if (!waited) {
                waited = true
                prefixDelivered.countDown()
                if (!allowRest.await(10, TimeUnit.SECONDS)) throw IOException("test hold timed out")
            }
            if (restPos < rest.size) {
                val n = minOf(len, rest.size - restPos)
                System.arraycopy(rest, restPos, b, off, n)
                restPos += n
                return n
            }
            return -1
        }
    }

    /** Delivers all [bytes], then holds inside close() before letting the store continue to its checksum check. */
    private class CloseHoldStream(
        private val bytes: ByteArray,
        private val closeEntered: CountDownLatch,
        private val allowClose: CountDownLatch,
        private val closeExited: CountDownLatch,
    ) : InputStream() {
        private var pos = 0
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= bytes.size) return -1
            val n = minOf(len, bytes.size - pos)
            System.arraycopy(bytes, pos, b, off, n)
            pos += n
            return n
        }
        override fun close() {
            closeEntered.countDown()
            if (!allowClose.await(10, TimeUnit.SECONDS)) throw IOException("test close hold timed out")
            closeExited.countDown()
        }
    }

    private fun headersFor(fixture: PackTestFixtures.Fixture) = mapOf(
        "Content-Length" to fixture.bytes.size.toString(),
        "Content-Type" to "application/zip",
    )

    private fun partialFiles(dir: File): List<File> = File(dir, "partial").listFiles().orEmpty().filter { it.isFile }

    // --- Review point 1: cancelled job A cannot delete/truncate newer job B's partial -------------------

    @Test fun cancelledJobLate416CannotDeleteNewerJobPartialAndRestartInstalls() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val cut = fixture.bytes.size / 2
        val storeRoot = dir.resolve("store")
        val codeEntered = CountDownLatch(1)
        val allow416 = CountDownLatch(1)
        val allowRest = CountDownLatch(1)
        val prefixDelivered = CountDownLatch(1)
        hold(allow416); hold(allowRest)
        val calls = AtomicInteger()
        lateinit var bConn: ScriptedHttp
        val store = store(storeRoot, listOf(entry), connect = { url ->
            when (calls.incrementAndGet()) {
                1 -> ScriptedHttp(url, response = {
                    codeEntered.countDown()
                    if (!allow416.await(10, TimeUnit.SECONDS)) throw IOException("416 hold timed out")
                    416
                })
                2 -> ScriptedHttp(url, headers = headersFor(fixture), body = {
                    HoldAfterPrefixStream(fixture.bytes.copyOfRange(0, cut),
                        fixture.bytes.copyOfRange(cut, fixture.bytes.size), allowRest, prefixDelivered)
                }).also { bConn = it }
                else -> ScriptedHttp(url, response = { 416 })
            }
        })
        try {
            assertEquals(PackResult.Done, store.install("pl"))
            assertTrue("job A never reached the delayed response", codeEntered.await(5, TimeUnit.SECONDS))
            assertEquals(PackResult.Done, store.cancel("pl")) // A cancelled, B starts immediately
            assertEquals(PackState.Available, store.state("pl"))
            assertEquals(PackResult.Done, store.install("pl"))
            assertTrue("job B did not deliver its first chunk",
                prefixDelivered.await(5, TimeUnit.SECONDS))
            assertTrue("job B partial did not appear", poll(5000) {
                partialFiles(storeRoot).any { it.length() == cut.toLong() }
            })
            allow416.countDown() // A's late 416 must not delete job B's partial
            Thread.sleep(300)
            val partial = partialFiles(storeRoot).singleOrNull { it.length() == cut.toLong() }
            assertNotNull("cancelled job A deleted or truncated newer job B's partial", partial)
            assertTrue("job B connection was disconnected by A", bConn.disconnectCount == 0)
            allowRest.countDown()
            awaitState(store) { it is PackState.Installed }
            assertNotNull(store.installedForLanguage("pl"))
            assertTrue("completed partial should be removed",
                partialFiles(storeRoot).none { it.length() > 0 })
        } finally {
            allowRest.countDown()
        }
    }

    @Test fun cancelledJobLateChecksumFailureCannotDeleteNewerJobPartialAndRestartInstalls() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val cut = fixture.bytes.size / 2
        val storeRoot = dir.resolve("store")
        val corrupt = fixture.bytes.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }
        val closeEntered = CountDownLatch(1)
        val allowClose = CountDownLatch(1)
        val closeExited = CountDownLatch(1)
        val allowRest = CountDownLatch(1)
        val prefixDelivered = CountDownLatch(1)
        hold(allowClose); hold(allowRest)
        val calls = AtomicInteger()
        lateinit var aConn: ScriptedHttp
        lateinit var bConn: ScriptedHttp
        val store = store(storeRoot, listOf(entry), connect = { url ->
            when (calls.incrementAndGet()) {
                1 -> ScriptedHttp(url, headers = headersFor(fixture), body = {
                    CloseHoldStream(corrupt, closeEntered, allowClose, closeExited)
                }).also { aConn = it }
                2 -> ScriptedHttp(url, headers = headersFor(fixture), body = {
                    HoldAfterPrefixStream(fixture.bytes.copyOfRange(0, cut),
                        fixture.bytes.copyOfRange(cut, fixture.bytes.size), allowRest, prefixDelivered)
                }).also { bConn = it }
                else -> throw IOException("unexpected extra connection")
            }
        })
        try {
            assertEquals(PackResult.Done, store.install("pl"))
            assertTrue("job A never reached checksum/close", closeEntered.await(5, TimeUnit.SECONDS))
            assertEquals(PackResult.Done, store.cancel("pl"))
            assertEquals(PackState.Available, store.state("pl"))
            assertEquals(PackResult.Done, store.install("pl"))
            assertTrue(prefixDelivered.await(5, TimeUnit.SECONDS))
            assertTrue("job B partial did not appear", poll(5000) {
                partialFiles(storeRoot).any { it.length() == cut.toLong() }
            })
            allowClose.countDown() // A continues to its late failed checksum
            assertTrue("job A did not reach disconnect", poll(5000) { aConn.disconnectCount > 0 })
            Thread.sleep(250)
            val partial = partialFiles(storeRoot).singleOrNull { it.length() == cut.toLong() }
            assertNotNull("cancelled job A's failed checksum deleted newer job B's partial", partial)
            assertTrue("job B connection was disconnected by A", bConn.disconnectCount == 0)
            allowRest.countDown()
            awaitState(store) { it is PackState.Installed }
            assertNotNull(store.installedForLanguage("pl"))
        } finally {
            allowClose.countDown()
            allowRest.countDown()
        }
    }

    // --- Review point 2: deep HXTM structural validation at installation ---------------------------------

    private class Hxtm(bytes: ByteArray) {
        val bytes = bytes.copyOf()
        val buffer: ByteBuffer = ByteBuffer.wrap(this.bytes).order(ByteOrder.LITTLE_ENDIAN)
        val words = buffer.getInt(8)
        val pairs = buffer.getInt(12)
        val blobBytes = buffer.getInt(16)
        val alphabet = buffer.getInt(20)
        val starts = 28 + 8 * alphabet
        val uni = starts + 4 * (words + 1)
        val rows = (uni + words + 3) and -4
        val seconds = rows + 4 * (words + 1)
        val bi = seconds + 4 * pairs
        val blob = bi + pairs
    }

    private fun malformedModels(): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        Hxtm(PackTestFixtures.model).let { m ->
            m.buffer.putInt(m.starts + 4, m.blobBytes + 1)
            out["word offset out of range"] = m.bytes
        }
        Hxtm(PackTestFixtures.model).let { m ->
            m.buffer.putInt(m.rows + 4, m.pairs + 1)
            out["bigram row offset out of range"] = m.bytes
        }
        Hxtm(PackTestFixtures.model).let { m ->
            m.bytes[m.blob] = 0
            out["encoded letter zero"] = m.bytes
        }
        Hxtm(PackTestFixtures.model).let { m ->
            m.bytes[m.blob] = (m.alphabet + 1).toByte()
            out["encoded letter beyond alphabet"] = m.bytes
        }
        Hxtm(PackTestFixtures.model).let { m ->
            m.buffer.putInt(m.seconds, m.words + 5)
            out["referenced word ID beyond word count"] = m.bytes
        }
        Hxtm(PackTestFixtures.model).let { m ->
            var pairAt = -1
            for (row in 0 until m.words) {
                val start = m.buffer.getInt(m.rows + 4 * row)
                val end = m.buffer.getInt(m.rows + 4 * (row + 1))
                if (end - start >= 2) { pairAt = start; break }
            }
            if (pairAt < 0) throw IllegalStateException("test model has no two-pair row")
            val nextWord = m.buffer.getInt(m.seconds + 4 * (pairAt + 1))
            m.buffer.putInt(m.seconds + 4 * pairAt, nextWord)
            out["bigram references not strictly ordered"] = m.bytes
        }
        Hxtm(PackTestFixtures.model).let { m ->
            var pairAt = -1
            for (i in 0 until m.words - 1) {
                val aStart = m.buffer.getInt(m.starts + 4 * i)
                val aLen = m.buffer.getInt(m.starts + 4 * (i + 1)) - aStart
                val bLen = m.buffer.getInt(m.starts + 4 * (i + 2)) - m.buffer.getInt(m.starts + 4 * (i + 1))
                if (aLen == bLen && aLen > 0) {
                    val bStart = m.buffer.getInt(m.starts + 4 * (i + 1))
                    val a = m.bytes.copyOfRange(m.blob + aStart, m.blob + aStart + aLen)
                    val b = m.bytes.copyOfRange(m.blob + bStart, m.blob + bStart + bLen)
                    if (!a.contentEquals(b)) { pairAt = i; break }
                }
            }
            if (pairAt < 0) throw IllegalStateException("test model has no equal-length adjacent words")
            val aStart = m.buffer.getInt(m.starts + 4 * pairAt)
            val bStart = m.buffer.getInt(m.starts + 4 * (pairAt + 1))
            val len = bStart - aStart
            val a = m.bytes.copyOfRange(m.blob + aStart, m.blob + aStart + len)
            val b = m.bytes.copyOfRange(m.blob + bStart, m.blob + bStart + len)
            System.arraycopy(b, 0, m.bytes, m.blob + aStart, len)
            System.arraycopy(a, 0, m.bytes, m.blob + bStart, len)
            out["word list not ordered"] = m.bytes
        }
        return out
    }

    @Test fun installationRejectsEveryMalformedHxtmStructureBeforeActivation() {
        val dir = root()
        val rejected = ArrayList<String>()
        val accepted = ArrayList<String>()
        for ((label, model) in malformedModels()) {
            val fixture = PackTestFixtures.fixture(dir.resolve("fixture-${label.hashCode()}"),
                files = PackTestFixtures.defaultFiles(modelBytes = model))
            val storeRoot = dir.resolve("store-${label.hashCode()}")
            val store = store(storeRoot, listOf(fixture.entry), debug = true)
            assertEquals(PackResult.Done, DebugPackInstall.fromFile(store, "pl", fixture.zip))
            val state = awaitState(store) { it is PackState.Failed || it is PackState.Installed }
            if (state == PackState.Failed(PackError.Model) && store.installedForLanguage("pl") == null &&
                !File(storeRoot, "active-pl.txt").exists())
                rejected += label
            else accepted += "$label -> $state"
        }
        assertTrue("malformed HXTM accepted at installation: $accepted", accepted.isEmpty())
        assertEquals(7, rejected.size)
    }

    @Test fun deepHxtmValidationRunsForPacksNotBuiltInAssetOpens() {
        val dir = root()
        val source = File("src/main/java/ly/anoma/hex/typing/TypingModel.kt").readText()
        val verified = source.substringAfter("fun verified", "")
        assertTrue("Pack verification must run the full structural validator",
            verified.contains("validate = true") || verified.contains("validateStructure") || source.contains("validatePacked"))
        assertTrue(source.contains("if (validate) it.validateStructure()"))
        // The built-in asset/file paths stay on the cheap header open (no full scan cost for built-ins).
        val asset = source.substringAfter("fun asset(", "").substringBefore("fun file(")
        assertFalse("built-in asset opening must not scan the whole model", asset.contains("validateStructure"))

        val good = PackTestFixtures.fixture(dir.resolve("fixture"))
        val store = store(dir.resolve("store"), listOf(good.entry), debug = true)
        installLocal(store, good)
        val pack = store.installedForLanguage("pl")!!
        assertTrue(TypingModel.verified(pack.modelFile, "pl", pack.validFile, pack.capitalsFile))
    }

    // --- Review point 5: Cancel and Remove disconnect the active connection at once ---------------------

    @Test fun cancelAndRemoveDisconnectTheActiveConnectionImmediately() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val cut = fixture.bytes.size / 2

        fun activeStore(storeRoot: File): Pair<LanguagePackStore, () -> ScriptedHttp> {
            val allowRest = CountDownLatch(1)
            val prefixDelivered = CountDownLatch(1)
            hold(allowRest)
            val conn = arrayOfNulls<ScriptedHttp>(1)
            val store = store(storeRoot, listOf(entry), connect = { url ->
                ScriptedHttp(url, headers = headersFor(fixture), body = {
                    HoldAfterPrefixStream(fixture.bytes.copyOfRange(0, cut),
                        fixture.bytes.copyOfRange(cut, fixture.bytes.size), allowRest, prefixDelivered)
                }).also { conn[0] = it }
            })
            return store to { conn[0] ?: error("no active connection yet") }
        }

        // Downloading: Cancel disconnects the live connection at once.
        val cancelRoot = dir.resolve("cancel-store")
        val (cancelStore, cancelConnection) = activeStore(cancelRoot)
        assertEquals(PackResult.Done, cancelStore.install("pl"))
        assertTrue(poll(5000) { cancelStore.state("pl") is PackState.Downloading && (cancelStore.state("pl") as PackState.Downloading).percent > 0 })
        assertEquals(PackResult.Done, cancelStore.cancel("pl"))
        assertTrue("Cancel must disconnect the active HTTP connection immediately",
            poll(1000) { cancelConnection().disconnectCount > 0 })

        // Downloading while not installed: Remove refuses NotInstalled but still disconnects at once.
        val removeRoot = dir.resolve("remove-store")
        val (removeStore, removeConnection) = activeStore(removeRoot)
        assertEquals(PackResult.Done, removeStore.install("pl"))
        assertTrue(poll(5000) { removeStore.state("pl") is PackState.Downloading && (removeStore.state("pl") as PackState.Downloading).percent > 0 })
        assertEquals(PackResult.Refused(PackError.NotInstalled), removeStore.remove("pl"))
        assertTrue("Remove must disconnect the active HTTP connection immediately",
            poll(1000) { removeConnection().disconnectCount > 0 })
    }

    @Test fun cancelAndRemoveDisconnectOutsideTheStoreLockAndOffTheMainThread() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val cut = fixture.bytes.size / 2

        fun check(label: String, remove: Boolean, storeRoot: File) {
            val allowRest = CountDownLatch(1)
            val allowDisconnect = CountDownLatch(1)
            val prefixDelivered = CountDownLatch(1)
            val disconnectStarted = CountDownLatch(1)
            val disconnectThread = AtomicReference<Thread?>()
            hold(allowRest); hold(allowDisconnect)
            val conn = arrayOfNulls<ScriptedHttp>(1)
            val store = store(storeRoot, listOf(entry), connect = { url ->
                ScriptedHttp(url, headers = headersFor(fixture), body = {
                    HoldAfterPrefixStream(fixture.bytes.copyOfRange(0, cut),
                        fixture.bytes.copyOfRange(cut, fixture.bytes.size), allowRest, prefixDelivered)
                }, onDisconnect = {
                    disconnectThread.set(Thread.currentThread())
                    disconnectStarted.countDown()
                    allowDisconnect.await(10, TimeUnit.SECONDS)
                }).also { conn[0] = it }
            })
            try {
                assertEquals(PackResult.Done, store.install("pl"))
                assertTrue(poll(5000) {
                    store.state("pl") is PackState.Downloading && (store.state("pl") as PackState.Downloading).percent > 0
                })
                val caller = Thread.currentThread()
                val releaser = thread(isDaemon = true) {
                    Thread.sleep(600)
                    allowDisconnect.countDown()
                }
                val started = System.nanoTime()
                val result = if (remove) store.remove("pl") else store.cancel("pl")
                val elapsedMs = (System.nanoTime() - started) / 1_000_000
                assertTrue("$label must return while disconnect is still blocked (${elapsedMs}ms)", elapsedMs < 300)
                assertTrue("$label must start disconnect immediately", disconnectStarted.await(1, TimeUnit.SECONDS))
                assertTrue("$label disconnect must run off the caller thread", disconnectThread.get() != caller)
                assertEquals(PackState.Available, store.state("pl"))
                assertEquals(if (remove) PackResult.Refused(PackError.NotInstalled) else PackResult.Done, result)
                assertTrue("$label must disconnect the active connection once", conn[0]!!.disconnectCount >= 1)
                allowDisconnect.countDown()
                releaser.join(1000)
            } finally {
                allowDisconnect.countDown()
                allowRest.countDown()
            }
        }

        check("Cancel", remove = false, storeRoot = dir.resolve("cancel-lock-store"))
        check("Remove", remove = true, storeRoot = dir.resolve("remove-lock-store"))
    }

    @Test fun completePartialAfterSpaceFailureIsVerifiedAndUsedWithoutAnyRequest() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val storeRoot = dir.resolve("store")
        val partialDir = File(storeRoot, "partial").apply { mkdirs() }
        val partial = File(partialDir, "pl-${entry.sha256.take(16)}.part").apply { writeBytes(fixture.bytes) }
        val calls = AtomicInteger()
        val margin = 4_000_000L
        val store = store(storeRoot, listOf(entry),
            space = { entry.unpackedBytes + margin },
            connect = { url ->
                calls.incrementAndGet()
                ScriptedHttp(url, response = { 416 })
            })
        assertEquals(PackResult.Done, store.install("pl"))
        val state = awaitState(store, timeoutMs = 2000) { it is PackState.Installed || it is PackState.Failed }
        assertEquals("a complete valid partial must be verified and used, not re-requested", 0, calls.get())
        assertEquals(PackState.Installed, state)
        assertFalse("completed partial is removed after activation", partial.exists())
        assertTrue(store.awaitBackgroundChecks())
        assertNotNull(store.installedForLanguage("pl"))
    }

    // --- Review point 6: pinned unpacked size and free space for remaining download + extraction + margin

    @Test fun spaceCheckBeforeStartingIncludesRemainingDownloadUnpackedSizeAndMargin() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val unpacked = fixture.entry.unpackedBytes
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val margin = 4_000_000L
        val cut = fixture.bytes.size / 3
        for ((label, existing) in listOf("fresh" to 0, "partial" to cut)) {
            val storeRoot = dir.resolve("store-$label")
            if (existing > 0) {
                val partialDir = File(storeRoot, "partial").apply { mkdirs() }
                File(partialDir, "pl-${entry.sha256.take(16)}.part").writeBytes(fixture.bytes.copyOf(existing))
            }
            val remaining = fixture.bytes.size - existing
            val justShort = remaining + unpacked + margin - 1
            val calls = AtomicInteger()
            val store = store(storeRoot, listOf(entry), space = { justShort }, connect = { url ->
                calls.incrementAndGet()
                ScriptedHttp(url, headers = headersFor(fixture),
                    body = { ByteArrayInputStream(fixture.bytes) })
            })
            assertEquals("$label: insufficient free space must fail before connecting " +
                "(justShort=$justShort, size=${fixture.bytes.size}, unpacked=$unpacked, entry=${entry.unpackedBytes})",
                PackResult.Refused(PackError.Space), store.install("pl"))
            val state = awaitState(store, timeoutMs = 3000) { it is PackState.Failed || it is PackState.Installed }
            assertEquals("$label: insufficient free space must fail before connecting",
                PackState.Failed(PackError.Space), state)
            assertEquals("$label: no connection may open with insufficient space", 0, calls.get())
            assertEquals(PackState.Failed(PackError.Space), store.state("pl"))
            assertNull(store.installedForLanguage("pl"))
        }
    }

    // --- Review point 7: background cleanup at start ----------------------------------------------------

    @Test fun startupCleanupRemovesAbandonedStagingOldVersionsAndTempPointersButKeepsActiveAndPartial() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val storeRoot = dir.resolve("store")
        val first = store(storeRoot, listOf(entry), debug = true)
        installLocal(first, fixture)
        val active = first.installedForLanguage("pl")!!.directory
        val stagingAbandoned = File(storeRoot, "staging/abandoned").apply { mkdirs() }
        File(stagingAbandoned, "leftover").writeText("x")
        val oldVersion = File(storeRoot, "versions/pl/old-version").apply { mkdirs() }
        File(oldVersion, "leftover").writeText("x")
        val tempPointer = File(storeRoot, ".active-pl-abandoned.tmp").apply { writeText("old-version\n") }
        val partialDir = File(storeRoot, "partial").apply { mkdirs() }
        val partial = File(partialDir, "pl-${entry.sha256.take(16)}.part").apply { writeBytes(ByteArray(1024) { 1 }) }

        val restarted = store(storeRoot, listOf(entry))
        val cleaned = poll(3000) {
            !stagingAbandoned.exists() && !oldVersion.exists() && !tempPointer.exists()
        }
        assertTrue("abandoned staging folder, old version folder and temp pointer must be cleaned at startup",
            cleaned)
        assertTrue("active version must remain", active.isDirectory)
        assertTrue("active pointer must remain", File(storeRoot, "active-pl.txt").isFile)
        assertTrue("valid partial download must remain", partial.isFile && partial.length() == 1024L)
        assertTrue("active pack must still restore after cleanup",
            poll(3000) { restarted.installedForLanguage("pl") != null })
    }

    @Test fun startupCleanupExceptionDoesNotPreventBackgroundVerificationOfInstalledPacks() {
        var verified = false
        var thrown: Throwable? = null
        try {
            runPackStartupMaintenance(
                gate = null,
                cleanup = { throw IllegalStateException("startup cleanup failed") },
                verify = { verified = true },
            )
        } catch (e: Throwable) {
            thrown = e
        }
        assertNull("cleanup failure must be isolated from verification", thrown)
        assertTrue("an exception in startup cleanup must not prevent verification of installed packs", verified)
    }

    @Test fun startupCleanupKeepsRunningDownloadJobsAndTheirPartial() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val cut = fixture.bytes.size / 2
        val storeRoot = dir.resolve("store")
        val gate = CountDownLatch(1)
        val allowRest = CountDownLatch(1)
        val prefixDelivered = CountDownLatch(1)
        hold(allowRest); hold(gate)
        val conn = arrayOfNulls<ScriptedHttp>(1)
        val store = store(storeRoot, listOf(entry), gate = gate, connect = { url ->
            ScriptedHttp(url, headers = headersFor(fixture), body = {
                HoldAfterPrefixStream(fixture.bytes.copyOfRange(0, cut),
                    fixture.bytes.copyOfRange(cut, fixture.bytes.size), allowRest, prefixDelivered)
            }).also { conn[0] = it }
        })
        assertEquals(PackResult.Done, store.install("pl"))
        assertTrue(prefixDelivered.await(5, TimeUnit.SECONDS))
        assertTrue(poll(5000) { partialFiles(storeRoot).any { it.length() == cut.toLong() } })
        gate.countDown()
        assertTrue("maintenance checks never finished", store.awaitBackgroundChecks())
        assertTrue("running job's partial must be kept by startup cleanup",
            partialFiles(storeRoot).any { it.length() == cut.toLong() })
        assertEquals(0, conn[0]!!.disconnectCount)
        allowRest.countDown()
        awaitState(store) { it is PackState.Installed }
        assertTrue(poll(5000) { store.installedForLanguage("pl") != null })
    }

    @Test fun installedPackWithEarlierManifestTotalStillRestoresWhenVersionAndCapabilitiesMatch() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val storeRoot = dir.resolve("store")
        val first = store(storeRoot, listOf(fixture.entry), debug = true)
        installLocal(first, fixture)
        // Simulate an rc1-installed pack (same version/language/capabilities, slightly different license total)
        // while rc2 pins a new unpacked size in the catalogue.
        val rc2Entry = fixture.entry.copy(unpackedBytes = fixture.entry.unpackedBytes + 100)
        val restarted = store(storeRoot, listOf(rc2Entry))
        assertTrue(restarted.awaitBackgroundChecks())
        assertNotNull(restarted.installedForLanguage("pl"))
    }

    @Test fun restoredPackIsUnavailableToDecoderUntilBackgroundVerificationFinishes() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val storeRoot = dir.resolve("store")
        val first = store(storeRoot, listOf(entry), debug = true)
        installLocal(first, fixture)
        val gate = CountDownLatch(1)
        hold(gate)
        val restarted = store(storeRoot, listOf(entry), gate = gate)
        // Metadata is restored for the row, but installedForLanguage gates the decoder on verified hashes.
        assertEquals(PackState.Installed, restarted.state("pl"))
        assertNotNull(restarted.installed("pl"))
        assertNull(restarted.installedForLanguage("pl"))
        gate.countDown()
        assertTrue(restarted.awaitBackgroundChecks())
        assertNotNull(restarted.installedForLanguage("pl"))
    }

    // --- Review point 8: restored pack metadata and background stored-hash verification -----------------

    @Test fun restartRejectsRestoredPackWithWrongVersionAndCapabilities() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val storeRoot = dir.resolve("store")
        val first = store(storeRoot, listOf(entry), debug = true)
        installLocal(first, fixture)
        val manifest = File(first.installedForLanguage("pl")!!.directory, "manifest.json")
        val text = manifest.readText()
            .replace("\"version\": 1", "\"version\": 2")
            .replace("\"autocorrect\": false", "\"autocorrect\": true")
        manifest.writeText(text)

        val restarted = store(storeRoot, listOf(entry))
        val state = awaitState(restarted, timeoutMs = 1500) { it is PackState.Failed || it is PackState.Installed }
        assertEquals("restored pack must match the catalogue version/capabilities before activation",
            PackState.Failed(PackError.Manifest), state)
        assertNull(restarted.installedForLanguage("pl"))
    }

    @Test fun restartVerifiesStoredHashesInBackgroundBeforeUse() {
        val dir = root()
        val fixture = PackTestFixtures.fixture(dir.resolve("fixture"))
        val entry = fixture.entry.copy(url = DOWNLOAD_URL)
        val storeRoot = dir.resolve("store")
        val first = store(storeRoot, listOf(entry), debug = true)
        installLocal(first, fixture)
        val pack = first.installedForLanguage("pl")!!
        val licenses = pack.licensesFile
        val bytes = licenses.readBytes()
        bytes[0] = if (bytes[0] == 'X'.code.toByte()) 'Y'.code.toByte() else 'X'.code.toByte()
        licenses.writeBytes(bytes)

        val restarted = store(storeRoot, listOf(entry))
        val rejected = poll(3000) {
            restarted.state("pl") == PackState.Failed(PackError.Manifest) &&
                restarted.installedForLanguage("pl") == null
        }
        assertTrue("stored hash mismatch must be detected in background before the decoder can use the pack",
            rejected)
        assertNull(restarted.installedForLanguage("pl"))
    }
}
