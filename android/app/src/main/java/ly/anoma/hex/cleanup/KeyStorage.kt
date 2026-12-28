package ly.anoma.hex.cleanup

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.InvalidKeyException
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The result of reading a saved key. Invalid is only proven damage: malformed structure, failed
 * authentication tag, undecodable/blank content, a missing/permanently invalidated Keystore key,
 * or an unconfirmed legacy file. Every other failure is temporarily unavailable. */
internal sealed interface KeyRead {
    data class Usable(val key: String) : KeyRead
    data object Missing : KeyRead
    data class Invalid(val legacy: Boolean = false) : KeyRead
    data object TemporarilyUnavailable : KeyRead
}

/** The saved API key behind an interface: AES-GCM under a non-exportable Android Keystore key, only
 * ciphertext and IV in a file the backup exclusions already cover. Loading never deletes the file;
 * invalid data stays unusable until replaced or deleted. [clear] deletes both the ciphertext and the
 * Keystore key and reports whether both are gone. */
internal interface AiKeyStore {
    fun save(key: String, binding: String)
    fun load(binding: String): KeyRead
    fun clear(): Boolean
    fun hasSaved(): Boolean
}

private const val KEY_TRANSFORMATION = "AES/GCM/NoPadding"
private const val KEY_TAG_BITS = 128
private const val KEY_BOUND_FLAG = 0x80
private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val FILE_NAME = "ai_cleanup_key.bin"
private const val ALIAS = "ai_cleanup_key"

/** Seals [key] for [binding] with AES-GCM, authenticating [binding] as associated data. The first
 * byte's high bit marks the bound format; earlier files carry only the IV length. Pure crypto over
 * an injected key, testable on the JVM. */
internal fun sealKey(key: String, binding: String, secret: SecretKey): ByteArray {
    val cipher = Cipher.getInstance(KEY_TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, secret)
    cipher.updateAAD(binding.toByteArray(StandardCharsets.UTF_8))
    val iv = cipher.iv
    val sealed = cipher.doFinal(key.toByteArray(StandardCharsets.UTF_8))
    return ByteArray(1 + iv.size + sealed.size).also { out ->
        out[0] = ((iv.size and 0x7F) or KEY_BOUND_FLAG).toByte()
        iv.copyInto(out, 1)
        sealed.copyInto(out, 1 + iv.size)
    }
}

/** Opens [stored] for [binding], distinguishing a proven Invalid key from a TemporarilyUnavailable
 * failure. The cipher init and final lambdas are injected for JVM failure tests; all other
 * exceptions from them are temporary, only a failed GCM tag is Invalid. */
internal fun openKeyResult(
    stored: ByteArray,
    binding: String,
    secret: SecretKey,
    initCipher: (SecretKey, ByteArray, ByteArray?) -> Cipher = { key, iv, aad ->
        Cipher.getInstance(KEY_TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(KEY_TAG_BITS, iv))
            if (aad != null) updateAAD(aad)
        }
    },
    finishCipher: (Cipher, ByteArray, Int, Int) -> ByteArray = { cipher, bytes, offset, length ->
        cipher.doFinal(bytes, offset, length)
    },
): KeyRead {
    if (stored.isEmpty()) return KeyRead.Invalid()
    val flags = stored[0].toInt() and 0xFF
    val bound = flags and KEY_BOUND_FLAG != 0
    val ivLength = flags and 0x7F
    if (ivLength <= 0 || 1 + ivLength >= stored.size) return KeyRead.Invalid()
    val iv = stored.copyOfRange(1, 1 + ivLength)
    val aad = if (bound) binding.toByteArray(StandardCharsets.UTF_8) else null
    val cipher = try {
        initCipher(secret, iv, aad)
    } catch (_: KeyPermanentlyInvalidatedException) {
        return KeyRead.Invalid()
    } catch (_: Exception) {
        return KeyRead.TemporarilyUnavailable
    }
    val plain = try {
        finishCipher(cipher, stored, 1 + ivLength, stored.size - 1 - ivLength)
    } catch (_: AEADBadTagException) {
        return KeyRead.Invalid()
    } catch (_: Exception) {
        return KeyRead.TemporarilyUnavailable
    }
    val text = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(plain)).toString()
            .takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }
    return when {
        text == null -> KeyRead.Invalid()
        !bound -> KeyRead.Invalid(legacy = true)
        else -> KeyRead.Usable(text)
    }
}

internal sealed interface KeySecretRead {
    data class Usable(val secret: SecretKey) : KeySecretRead
    data object Invalid : KeySecretRead
    data object TemporarilyUnavailable : KeySecretRead
}

internal interface KeySecretSource {
    fun read(): KeySecretRead
    fun create(): SecretKey
    fun delete(): Boolean
}

internal interface KeyFileStorage {
    fun exists(): Boolean
    fun readBytes(): ByteArray
    fun writeAtomic(bytes: ByteArray)
    fun delete(): Boolean
}

/** The ciphertext file on disk: replacement saves write a sibling and replace the target with an
 * atomic move only (a non-atomic move fails cleanly with the old key untouched). An abandoned
 * `.part` file is removed when the store is created and by clear; the per-path lock ensures a
 * running save's `.part` file is never removed by another store or clear. */
internal class DiskKeyFile(
    private val file: File,
    private val writeTemp: (File, ByteArray) -> Unit = { target, bytes -> target.writeBytes(bytes) },
    private val moveAtomic: (File, File) -> Unit = { part, target ->
        Files.move(part.toPath(), target.toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    },
) : KeyFileStorage {
    private val sharedLock = locks.computeIfAbsent(
        runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)) { Any() }
    private val partFile = File(file.parentFile, "${file.name}.part")

    init {
        synchronized(sharedLock) {
            runCatching { if (partFile.exists()) partFile.delete() }
        }
    }

    override fun exists(): Boolean = file.exists()
    override fun readBytes(): ByteArray = file.readBytes()

    override fun writeAtomic(bytes: ByteArray) {
        val parent = file.parentFile ?: throw IOException("No parent directory")
        val part = File(parent, "${file.name}.part")
        synchronized(sharedLock) {
            try {
                writeTemp(part, bytes)
                moveAtomic(part, file)
            } finally {
                runCatching { if (part.exists()) part.delete() }
            }
        }
    }

    override fun delete(): Boolean = synchronized(sharedLock) {
        var gone = true
        try {
            if (file.exists() && !file.delete()) gone = false
        } catch (_: Exception) { gone = false }
        try {
            if (partFile.exists() && !partFile.delete()) gone = false
        } catch (_: Exception) { gone = false }
        gone
    }

    private companion object {
        private val locks = ConcurrentHashMap<String, Any>()
    }
}

/** The file-backed store used both on Android and by JVM tests through injected storage/secrets. */
internal class FileAiKeyStore(
    private val file: KeyFileStorage,
    private val secrets: KeySecretSource,
) : AiKeyStore {
    override fun save(key: String, binding: String) {
        val bytes = sealKey(key, binding, secrets.create())
        file.writeAtomic(bytes)
    }

    override fun load(binding: String): KeyRead {
        val exists = try { file.exists() } catch (_: Exception) { return KeyRead.TemporarilyUnavailable }
        if (!exists) return KeyRead.Missing
        val stored = try { file.readBytes() } catch (_: Exception) { return KeyRead.TemporarilyUnavailable }
        val secret = when (val secretRead = try { secrets.read() } catch (_: Exception) {
            return KeyRead.TemporarilyUnavailable
        }) {
            is KeySecretRead.Usable -> secretRead.secret
            KeySecretRead.Invalid -> return KeyRead.Invalid()
            KeySecretRead.TemporarilyUnavailable -> return KeyRead.TemporarilyUnavailable
        }
        return openKeyResult(stored, binding, secret)
    }

    override fun clear(): Boolean {
        val fileGone = try { file.delete() } catch (_: Exception) { false }
        val keyGone = try { secrets.delete() } catch (_: Exception) { false }
        return fileGone && keyGone
    }

    override fun hasSaved(): Boolean = try { file.exists() } catch (_: Exception) { false }
}

internal interface KeySecretOps {
    fun existing(): SecretKey?
    fun delete(): Boolean
    fun generate(): SecretKey
}

internal class AndroidKeystoreOps(private val alias: String) : KeySecretOps {
    override fun existing(): SecretKey? {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return store.getKey(alias, null) as? SecretKey
    }

    override fun delete(): Boolean = try {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (store.containsAlias(alias)) store.deleteEntry(alias)
        true
    } catch (_: Exception) { false }

    override fun generate(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
        return generator.generateKey()
    }
}

internal class AndroidKeySecretSource(
    private val alias: String,
    private val ops: KeySecretOps = AndroidKeystoreOps(alias),
) : KeySecretSource {
    override fun read(): KeySecretRead = try {
        ops.existing()?.let { KeySecretRead.Usable(it) } ?: KeySecretRead.Invalid
    } catch (_: InvalidKeyException) {
        KeySecretRead.Invalid
    } catch (_: Exception) {
        KeySecretRead.TemporarilyUnavailable
    }

    override fun create(): SecretKey = try {
        ops.existing() ?: ops.generate()
    } catch (_: InvalidKeyException) {
        // Only a proven invalidated key may be replaced; a temporary UnrecoverableKeyException
        // propagates before any delete, so a failed save cannot destroy a usable old key.
        runCatching { ops.delete() }
        ops.generate()
    }

    override fun delete(): Boolean = try { ops.delete() } catch (_: Exception) { false }
}

internal class AndroidAiKeyStore(context: Context,
                                 fileName: String = FILE_NAME,
                                 alias: String = ALIAS) : AiKeyStore by FileAiKeyStore(
    DiskKeyFile(File(context.filesDir, fileName)),
    AndroidKeySecretSource(alias))
