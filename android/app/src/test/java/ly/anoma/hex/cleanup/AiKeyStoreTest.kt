package ly.anoma.hex.cleanup

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.security.InvalidKeyException
import java.security.UnrecoverableKeyException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AiKeyStoreTest {
    /** In-memory stand-in for the Android Keystore store: ciphertext at rest, bound to its destination. */
    private class FakeAiKeyStore : AiKeyStore {
        private var stored: String? = null
        private var boundTo: String? = null
        var damaged = false
        var clearFails = false
        override fun save(key: String, binding: String) {
            stored = "cipher:" + key.reversed(); boundTo = binding; damaged = false
        }
        override fun load(binding: String): KeyRead {
            val key = stored?.removePrefix("cipher:")?.reversed() ?: return KeyRead.Missing
            if (damaged || boundTo != binding) return KeyRead.Invalid()
            return KeyRead.Usable(key)
        }
        override fun clear(): Boolean {
            if (clearFails) return false
            stored = null; boundTo = null; damaged = false
            return true
        }
        override fun hasSaved(): Boolean = stored != null
    }

    private class MemoryKeyFile(var bytes: ByteArray? = null) : KeyFileStorage {
        var existsFails = false
        var readFails = false
        var deleteCalls = 0
        override fun exists(): Boolean {
            if (existsFails) throw IOException("temporarily unstat-able")
            return bytes != null
        }
        override fun readBytes(): ByteArray {
            if (readFails) throw IOException("temporarily unreadable")
            return bytes?.copyOf() ?: throw IOException("missing")
        }
        override fun writeAtomic(bytes: ByteArray) { this.bytes = bytes.copyOf() }
        override fun delete(): Boolean { deleteCalls++; bytes = null; return true }
    }

    private class MemorySecrets(var secret: SecretKey?,
                                var readOverride: KeySecretRead? = null,
                                var deleteResult: Boolean = true) : KeySecretSource {
        var deleted = false
        var readThrows = false
        override fun read(): KeySecretRead {
            if (readThrows) throw IllegalStateException("temporarily locked keystore")
            return readOverride ?: secret?.let { KeySecretRead.Usable(it) } ?: KeySecretRead.Invalid
        }
        override fun create(): SecretKey = secret ?: throw IOException("no key")
        override fun delete(): Boolean { deleted = true; secret = null; return deleteResult }
    }

    private fun aes(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun usable(store: AiKeyStore, binding: String): String =
        (store.load(binding) as KeyRead.Usable).key

    private fun rawSealed(plain: ByteArray, binding: String?, secret: SecretKey, bound: Boolean): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        if (bound) cipher.updateAAD(binding!!.toByteArray(StandardCharsets.UTF_8))
        val iv = cipher.iv
        val sealed = cipher.doFinal(plain)
        return ByteArray(1 + iv.size + sealed.size).also { out ->
            out[0] = (iv.size or (if (bound) 0x80 else 0)).toByte()
            iv.copyInto(out, 1)
            sealed.copyInto(out, 1 + iv.size)
        }
    }

    @Test fun saveLoadClearRoundTrip() {
        val store = FakeAiKeyStore()
        assertFalse(store.hasSaved())
        assertEquals(KeyRead.Missing, store.load("api.example.com:443"))
        store.save("sk-test-value", "api.example.com:443")
        assertTrue(store.hasSaved())
        assertEquals(KeyRead.Usable("sk-test-value"), store.load("api.example.com:443"))
        assertEquals(KeyRead.Invalid(), store.load("other.example.com:443"))
        assertTrue(store.clear())
        assertFalse(store.hasSaved())
        assertEquals(KeyRead.Missing, store.load("api.example.com:443"))
    }

    @Test fun clearReportsFailureAndLeavesTheKeyBoundUntilSettingsUnbindsIt() {
        val store = FakeAiKeyStore()
        store.save("sk-test-value", "api.example.com:443")
        store.clearFails = true
        assertFalse(store.clear())
        assertTrue(store.hasSaved())
        assertEquals(KeyRead.Usable("sk-test-value"), store.load("api.example.com:443"))
    }

    @Test fun newKeysAuthenticateDestinationAndLegacyFilesAreUnconfirmed() {
        val secret = aes()
        val bound = sealKey("sk-bound", "api.example.com:443", secret)
        assertEquals(KeyRead.Usable("sk-bound"), openKeyResult(bound, "api.example.com:443", secret))
        assertEquals("bound key cannot open for another destination",
            KeyRead.Invalid(), openKeyResult(bound, "other.example.com:443", secret))
        assertEquals(KeyRead.Invalid(), openKeyResult(bound, "api.example.com:8443", secret))

        // An earlier file has no authenticated destination marker: unusable until saved again.
        val legacy = rawSealed("sk-legacy".toByteArray(StandardCharsets.UTF_8),
            binding = null, secret = secret, bound = false)
        assertEquals(KeyRead.Invalid(legacy = true), openKeyResult(legacy, "api.example.com:443", secret))
        assertEquals(KeyRead.Invalid(legacy = true), openKeyResult(legacy, "other.example.com:443", secret))
    }

    @Test fun provenInvalidReadsNeverDeleteTheFileOrBecomeUsable() {
        val secret = aes()
        val binding = "api.example.com:443"
        val file = MemoryKeyFile()
        val secrets = MemorySecrets(secret)
        val store = FileAiKeyStore(file, secrets)

        // Malformed structure.
        file.bytes = byteArrayOf(0x8c.toByte())
        assertEquals(KeyRead.Invalid(), store.load(binding))
        assertTrue(file.bytes != null)
        // Failed authentication tag.
        val good = sealKey("sk-good", binding, secret)
        file.bytes = good.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }
        assertEquals(KeyRead.Invalid(), store.load(binding))
        // Undecodable UTF-8 content.
        file.bytes = rawSealed(byteArrayOf(0xC3.toByte(), 0x28), binding, secret, bound = true)
        assertEquals(KeyRead.Invalid(), store.load(binding))
        // Blank content.
        file.bytes = rawSealed("   ".toByteArray(StandardCharsets.UTF_8), binding, secret, bound = true)
        assertEquals(KeyRead.Invalid(), store.load(binding))
        // Absent Keystore key.
        file.bytes = good
        val absent = MemorySecrets(null)
        val absentStore = FileAiKeyStore(file, absent)
        assertEquals(KeyRead.Invalid(), absentStore.load(binding))
        assertEquals("a read never deletes the stored file", 0, file.deleteCalls)
        assertTrue(file.bytes != null)

        // Replacing the key clears the invalid file and works.
        assertTrue(store.clear())
        assertTrue(file.deleteCalls > 0)
        secrets.secret = secret
        store.save("sk-replacement", binding)
        assertEquals(KeyRead.Usable("sk-replacement"), store.load(binding))
        assertEquals("replacement needs no re-entering after recovery", "sk-replacement", usable(store, binding))
    }

    @Test fun temporaryFailuresAtFileReadLookupInitAndFinalKeepTheKeyAndRecover() {
        val secret = aes()
        val binding = "api.example.com:443"
        val good = sealKey("sk-recover", binding, secret)
        val file = MemoryKeyFile(good.copyOf())
        val secrets = MemorySecrets(secret)
        val store = FileAiKeyStore(file, secrets)

        // 1. File existence/read failures.
        file.existsFails = true
        assertEquals(KeyRead.TemporarilyUnavailable, store.load(binding))
        assertEquals("file existence failure deletes nothing", 0, file.deleteCalls)
        assertTrue(file.bytes.contentEquals(good))
        file.existsFails = false
        file.readFails = true
        assertEquals(KeyRead.TemporarilyUnavailable, store.load(binding))
        assertEquals("file read failure deletes nothing", 0, file.deleteCalls)
        assertTrue(file.bytes.contentEquals(good))
        file.readFails = false
        assertEquals(KeyRead.Usable("sk-recover"), store.load(binding))

        // 2. Keystore lookup failures (returned unavailable or thrown exception).
        secrets.readOverride = KeySecretRead.TemporarilyUnavailable
        assertEquals(KeyRead.TemporarilyUnavailable, store.load(binding))
        secrets.readThrows = true
        secrets.readOverride = null
        assertEquals(KeyRead.TemporarilyUnavailable, store.load(binding))
        assertEquals("lookup failure deletes nothing", 0, file.deleteCalls)
        assertTrue(file.bytes.contentEquals(good))
        secrets.readThrows = false
        secrets.readOverride = null
        assertEquals(KeyRead.Usable("sk-recover"), store.load(binding))

        // 3. Cipher init failure (temporary), including an UnrecoverableKeyException that may be temporary.
        val initFailed = openKeyResult(good, binding, secret,
            initCipher = { _, _, _ -> throw IllegalStateException("cipher init failed") })
        assertEquals(KeyRead.TemporarilyUnavailable, initFailed)
        val unrecoverable = openKeyResult(good, binding, secret,
            initCipher = { _, _, _ -> throw UnrecoverableKeyException("temporarily unavailable") })
        assertEquals(KeyRead.TemporarilyUnavailable, unrecoverable)
        assertEquals(KeyRead.Usable("sk-recover"), openKeyResult(good, binding, secret))

        // 4. Cipher doFinal failure (other than a proven bad tag).
        val finalFailed = openKeyResult(good, binding, secret,
            finishCipher = { _, _, _, _ -> throw IllegalStateException("cipher final failed") })
        assertEquals(KeyRead.TemporarilyUnavailable, finalFailed)
        assertEquals(KeyRead.Usable("sk-recover"), openKeyResult(good, binding, secret))
        assertEquals(0, file.deleteCalls)
    }

    @Test fun stalePartIsRemovedAtCreationAndClearReportsRemainingPart() {
        val dir = Files.createTempDirectory("hex-part-test").toFile()
        try {
            val target = File(dir, "key.bin")
            val part = File(dir, "key.bin.part")
            part.writeBytes(byteArrayOf(1, 2, 3, 4))
            DiskKeyFile(target)
            assertFalse("store creation removes an abandoned .part", part.exists())

            val secrets = MemorySecrets(aes())
            val store = FileAiKeyStore(DiskKeyFile(target), secrets)
            secrets.secret?.let { store.save("sk-old", "api.example.com:443") }
            File(dir, "key.bin.part").writeBytes(byteArrayOf(9, 9))
            assertTrue("clear succeeds when part can be removed", store.clear())
            assertFalse("clear removes abandoned .part", part.exists())
            assertFalse("clear removes saved key file", target.exists())

            val failingSecrets = MemorySecrets(aes())
            val failing = FileAiKeyStore(DiskKeyFile(target), failingSecrets)
            failingSecrets.secret?.let { failing.save("sk-old", "api.example.com:443") }
            part.mkdir()
            File(part, "child").writeText("kept")
            assertFalse("clear reports failure if .part stays", failing.clear())
            assertTrue(part.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun keyStorageUsesAtomicReplacementOnlyAndCreateDoesNotDeleteOnTemporaryFailure() {
        val source = File("src/main/java/ly/anoma/hex/cleanup/KeyStorage.kt").readText()
        assertFalse("no non-atomic replacement fallback",
            source.contains("catch (_: AtomicMoveNotSupportedException)"))
        val create = source.substringAfter("override fun create()").substringBefore("override fun delete()")
        val createCode = create.lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        assertFalse("create must not treat UnrecoverableKeyException as deletable",
            createCode.contains("UnrecoverableKeyException"))
        val catchBlock = createCode.substringAfter("catch (_: InvalidKeyException)")
        assertTrue("delete only happens for proven InvalidKeyException invalidation",
            catchBlock.contains("ops.delete()"))
    }

    private class FakeKeySecretOps(var key: SecretKey?, var generated: SecretKey,
                                   var existingFailure: Throwable? = null) : KeySecretOps {
        var deleteCalls = 0
        var generateCalls = 0
        override fun existing(): SecretKey? {
            existingFailure?.let { throw it }
            return key
        }
        override fun delete(): Boolean {
            deleteCalls++; key = null; return true
        }
        override fun generate(): SecretKey {
            generateCalls++; key = generated; return generated
        }
    }

    @Test fun keystoreSourceKeepsOldAliasOnTemporaryFailureAndReplacesOnlyProvenInvalid() {
        val old = aes()
        val fresh = aes()
        val binding = "api.example.com:443"
        val oldBytes = sealKey("sk-old", binding, old)
        val file = MemoryKeyFile(oldBytes.copyOf())
        val ops = FakeKeySecretOps(old, fresh, UnrecoverableKeyException("temporarily unavailable"))
        val source = AndroidKeySecretSource("alias", ops)
        val store = FileAiKeyStore(file, source)

        assertTrue("save fails cleanly", runCatching { store.save("sk-new", binding) }.isFailure)
        assertEquals("temporary failure never deletes the old alias", 0, ops.deleteCalls)
        assertEquals("temporary failure never generates a replacement", 0, ops.generateCalls)
        assertTrue("old ciphertext untouched", file.bytes.contentEquals(oldBytes))
        assertEquals(KeySecretRead.TemporarilyUnavailable, source.read())

        // Recovery without re-entering the key still reads the old key.
        ops.existingFailure = null
        assertEquals(KeyRead.Usable("sk-old"), store.load(binding))
        assertSame("an existing usable alias is reused without deleting it", old, source.create())
        assertEquals(0, ops.deleteCalls)

        // Only a proven InvalidKeyException (permanently invalidated) may replace the alias.
        ops.existingFailure = InvalidKeyException("permanently invalidated")
        assertEquals(KeySecretRead.Invalid, source.read())
        assertSame(fresh, source.create())
        assertEquals(1, ops.deleteCalls)
        assertEquals(1, ops.generateCalls)
    }

    @Test fun atomicMoveUnavailableFailsSaveCleanlyWithOldKeyUntouched() {
        val dir = Files.createTempDirectory("hex-atomic-test").toFile()
        try {
            val target = File(dir, "key.bin")
            val binding = "api.example.com:443"
            val secrets = MemorySecrets(aes())
            val good = FileAiKeyStore(DiskKeyFile(target), secrets)
            good.save("sk-old", binding)
            assertEquals(KeyRead.Usable("sk-old"), good.load(binding))

            val noAtomic = FileAiKeyStore(DiskKeyFile(target, moveAtomic = { _, _ ->
                throw AtomicMoveNotSupportedException(null, null, "atomic move unavailable")
            }), secrets)
            val failure = runCatching { noAtomic.save("sk-new", binding) }
            assertTrue("save fails when atomic move is unavailable",
                failure.exceptionOrNull() is AtomicMoveNotSupportedException)
            assertEquals("old key remains untouched", KeyRead.Usable("sk-old"), good.load(binding))
            assertFalse("no temp file remains", File(dir, "key.bin.part").exists())

            good.save("sk-new", binding)
            assertEquals(KeyRead.Usable("sk-new"), good.load(binding))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun activeSavePartIsNeverRemovedByAnotherStoreCreationOrClear() {
        val dir = Files.createTempDirectory("hex-active-part").toFile()
        val executor = Executors.newFixedThreadPool(2)
        try {
            val target = File(dir, "key.bin")
            val part = File(dir, "key.bin.part")
            val binding = "api.example.com:443"
            val secret = aes()
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val writer = FileAiKeyStore(DiskKeyFile(target, writeTemp = { p, bytes ->
                p.writeBytes(bytes.copyOf(4))
                started.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                p.writeBytes(bytes)
            }), MemorySecrets(secret))
            val save = executor.submit { writer.save("sk-new", binding) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertTrue(part.exists())

            val created = CountDownLatch(1)
            val other = executor.submit {
                FileAiKeyStore(DiskKeyFile(target), MemorySecrets(secret))
                created.countDown()
            }
            assertFalse("new store waits for the running save",
                created.await(150, TimeUnit.MILLISECONDS))
            assertTrue("running save's .part is not removed", part.exists())
            assertTrue("running save's .part still has its partial bytes", part.length() == 4L)
            release.countDown()
            save.get(5, TimeUnit.SECONDS)
            assertTrue("new store completes after the save", created.await(5, TimeUnit.SECONDS))
            assertFalse("finished save leaves no .part", part.exists())
            other.get(5, TimeUnit.SECONDS)
            assertEquals(KeyRead.Usable("sk-new"),
                FileAiKeyStore(DiskKeyFile(target), MemorySecrets(secret)).load(binding))
        } finally {
            executor.shutdownNow()
            dir.deleteRecursively()
        }
    }

    @Test fun failedSaveNeverLeavesTruncatedFileThatPassesAsValid() {
        val secret = aes()
        val secrets = MemorySecrets(secret)
        val dir = Files.createTempDirectory("hex-key-store").toFile()
        try {
            val target = File(dir, "key.bin")
            val binding = "api.example.com:443"
            val goodStore = FileAiKeyStore(DiskKeyFile(target), secrets)
            goodStore.save("sk-old", binding)
            assertEquals(KeyRead.Usable("sk-old"), goodStore.load(binding))

            // Partial temp write then failure: old target stays valid, no truncated valid key.
            val partialWrite = FileAiKeyStore(DiskKeyFile(target, writeTemp = { part, bytes ->
                part.writeBytes(bytes.copyOf(5))
                throw IOException("disk full")
            }), secrets)
            assertTrue(runCatching { partialWrite.save("sk-new", binding) }.isFailure)
            assertEquals(KeyRead.Usable("sk-old"), goodStore.load(binding))
            assertEquals("sk-old", usable(goodStore, binding))

            // Failure while replacing the temp file: old target stays valid.
            val failedReplace = FileAiKeyStore(DiskKeyFile(target, moveAtomic = { _, _ ->
                throw IOException("rename failed")
            }), secrets)
            assertTrue(runCatching { failedReplace.save("sk-new", binding) }.isFailure)
            assertEquals(KeyRead.Usable("sk-old"), goodStore.load(binding))
            assertTrue("no temp file left behind", dir.listFiles().orEmpty().none { it.name.endsWith(".part") })

            // Failure on a first save leaves Missing, never a partial file that reads as valid.
            val fresh = File(dir, "fresh.bin")
            val firstWriteFails = FileAiKeyStore(DiskKeyFile(fresh, writeTemp = { part, bytes ->
                part.writeBytes(bytes.copyOf(3))
                throw IOException("disk full")
            }), secrets)
            assertTrue(runCatching { firstWriteFails.save("sk-first", binding) }.isFailure)
            assertFalse(fresh.exists())
            assertEquals(KeyRead.Missing, firstWriteFails.load(binding))

            goodStore.save("sk-new", binding)
            assertEquals(KeyRead.Usable("sk-new"), goodStore.load(binding))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun snapshotIsFrozenAtCapture() {
        // A dictation keeps the config it started with, even if settings change under it.
        val store = FakeAiKeyStore()
        store.save("sk-one", "a.example.com:443")
        val snapshot = CleanupConfig(enabled = true, baseUrl = "https://a.example.com/v1",
            model = "m1", apiKey = usable(store, "a.example.com:443"))
        store.save("sk-two", "a.example.com:443")
        assertEquals("sk-one", snapshot.apiKey)
        assertEquals("a.example.com", snapshot.destination)
        assertTrue(snapshot.hasKey)
        assertFalse(snapshot.copy(apiKey = null).hasKey)
    }

    @Test fun hostChangeClearsASavedKeyOnlyAcrossHosts() {
        assertTrue(CleanupUrls.hostClearsKey("api.example.com", "other.example.com", hasKey = true))
        assertFalse(CleanupUrls.hostClearsKey("api.example.com", "api.example.com", hasKey = true))
        assertFalse(CleanupUrls.hostClearsKey("api.example.com", "other.example.com", hasKey = false))
    }
}
