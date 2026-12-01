package nixconf.grove

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// The resume key (spec §4, approach A): while an entry's audio may still grow (recording,
// paused, or cut off by a crash), its audio file key and nonce prefix are kept wrapped under
// a device-bound key that needs no fingerprint, so Grove can append to the same audio.pdy
// after its process died. Saved when audio.pdy is created, deleted on finish and discard.
// Never exported, uploaded or backed up: resume.key lives in the entry's directory under
// files/diary/, which the backup rules exclude, and exportSealed only copies sealed names.

/** The wrapped resume key's file in entry [entryId]'s directory under [root]. */
internal fun resumeKeyFile(root: File, entryId: String): File = File(File(root, entryId), RESUME_KEY_FILE)

internal const val RESUME_KEY_FILE = "resume.key"
private const val RESUME_KEY_TMP = "resume.key.tmp"
private const val RESUME_FORMAT: Byte = 1
private const val RESUME_IV_BYTES = 12
private const val RESUME_TAG_BITS = 128

/** Where an entry's audio file key is kept while it can still be resumed. */
interface ResumeKeys {
    /** Keeps [secret] and [noncePrefix] (the audio file's) for [entryId], replacing any earlier one. */
    fun save(entryId: String, secret: ByteArray, noncePrefix: ByteArray)

    /** The (secret, noncePrefix) saved for [entryId], or null when there is none (or it can't be unwrapped). */
    fun load(entryId: String): Pair<ByteArray, ByteArray>?

    /** Forgets [entryId]'s key; nothing to forget is fine. */
    fun delete(entryId: String)

    /** Whether a key is saved for [entryId], without unwrapping it (what [EntryStore.list] asks). */
    fun has(entryId: String): Boolean = load(entryId) != null
}

/**
 * [ResumeKeys] as files: `<root>/<entryId>/resume.key` = u8 format (1) | 12-byte IV | AES-GCM
 * of (nonce prefix | secret) under [wrappingKey], AAD = the entry id (a key file copied into
 * another entry's directory doesn't open there). Written atomically (`.tmp`, fsync, rename,
 * fsync dir) like the store's sealed files. [wrappingKey] is the Keystore key in production
 * ([KeystoreResumeKeys]); the JVM tests pass a software key.
 */
open class FileResumeKeys(private val root: File, private val wrappingKey: () -> SecretKey) : ResumeKeys {
    override fun save(entryId: String, secret: ByteArray, noncePrefix: ByteArray) {
        val file = resumeKeyFile(root, entryId)
        val dir = file.parentFile!!
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        // No IV passed: the cipher picks a random one (and AndroidKeyStore insists on that).
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
        cipher.updateAAD(entryId.toByteArray(Charsets.UTF_8))
        val plain = noncePrefix + secret
        val ct = try {
            cipher.doFinal(plain)
        } finally {
            plain.fill(0)
        }
        val iv = cipher.iv
        check(iv.size == RESUME_IV_BYTES) { "unexpected IV length ${iv.size}" }
        val tmp = File(dir, RESUME_KEY_TMP)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(byteArrayOf(RESUME_FORMAT))
                out.write(iv)
                out.write(ct)
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) throw IOException("cannot write $dir/$RESUME_KEY_FILE")
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        fsyncDir(dir)
    }

    override fun load(entryId: String): Pair<ByteArray, ByteArray>? {
        val file = resumeKeyFile(root, entryId)
        if (!file.isFile) return null
        return try {
            val bytes = file.readBytes()
            if (bytes.size < 1 + RESUME_IV_BYTES || bytes[0] != RESUME_FORMAT) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(RESUME_TAG_BITS, bytes, 1, RESUME_IV_BYTES))
            cipher.updateAAD(entryId.toByteArray(Charsets.UTF_8))
            val plain = cipher.doFinal(bytes, 1 + RESUME_IV_BYTES, bytes.size - 1 - RESUME_IV_BYTES)
            if (plain.size != NONCE_PREFIX_BYTES + ENTRY_KEY_BYTES) return null
            val buf = ByteBuffer.wrap(plain)
            val prefix = ByteArray(NONCE_PREFIX_BYTES).also { buf.get(it) }
            val secret = ByteArray(ENTRY_KEY_BYTES).also { buf.get(it) }
            plain.fill(0)
            secret to prefix
        } catch (e: Exception) {
            // Corrupt, or the wrapping key is gone: as good as no key (the entry reads Interrupted
            // once the file is gone, NotResumable until then).
            null
        }
    }

    override fun delete(entryId: String) {
        val file = resumeKeyFile(root, entryId)
        File(file.parentFile, RESUME_KEY_TMP).delete()
        if (file.exists() && !file.delete()) throw IOException("cannot delete ${file.parent}/$RESUME_KEY_FILE")
        file.parentFile?.takeIf { it.isDirectory }?.let { fsyncDir(it) }
    }

    override fun has(entryId: String): Boolean = resumeKeyFile(root, entryId).isFile
}

private const val RESUME_ALIAS = "grove-resume-v1"
private const val ANDROID_KEYSTORE = "AndroidKeyStore"

/**
 * [FileResumeKeys] wrapped under the AndroidKeyStore AES-256-GCM key [RESUME_ALIAS]: no user
 * authentication (resuming must not wait on a fingerprint), non-exportable, made on first use.
 * A thin adapter; everything else is [FileResumeKeys], tested on the JVM.
 */
class KeystoreResumeKeys(root: File) : FileResumeKeys(root, ::keystoreKey)

private val keystoreLock = Any()

private fun keystoreKey(): SecretKey = synchronized(keystoreLock) {
    val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    (ks.getKey(RESUME_ALIAS, null) as SecretKey?) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
        init(
            KeyGenParameterSpec.Builder(RESUME_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        generateKey()
    }
}
