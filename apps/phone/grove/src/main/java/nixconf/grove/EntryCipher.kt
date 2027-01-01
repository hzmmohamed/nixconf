package nixconf.grove

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

// Sealed entry file format, version 1. Read by this module and by the
// offline Python recovery tool (Task 4), so the byte layout here is load-bearing:
//
// header: magic "PDY1" | u8 recipient_count | per recipient: u8 id_len, id (ascii),
//         u16 wrapped_len, wrapped (RSA-OAEP-SHA256 of the 32-byte entry key)
//         | 4-byte nonce_prefix
// frames: repeated  u32 ct_len | ct  (AES-256-GCM, nonce = nonce_prefix . u64 frame_index,
//         AAD = "PDY1" . file_role byte (0x01 meta, 0x02 audio, 0x03 transcript, 0x04 photo,
//         0x05 analysis, 0x06 names)
//         . u64 frame_index)
//         ct_len is capped at MAX_FRAME_CT (4 MiB) and must be at least 16
//         (the GCM tag alone); outside that range a reader treats it as
//         end of stream rather than trusting it as an allocation size.
//
// A meta file has exactly one frame, and so does a photo file (the whole JPEG);
// an audio file has one frame per flushed chunk. Readers stop at the first frame that is short, out of range or fails
// authentication, and keep everything decoded before it (see FrameReader).

const val ROLE_META: Byte = 1
const val ROLE_AUDIO: Byte = 2

/** A transcript diary-brain sent back, cached sealed next to the entry (protocol §6.2): one frame of JSON. */
const val ROLE_TRANSCRIPT: Byte = 3

/** One picture attached to an entry (photo-<id>.pdy): exactly one frame, the JPEG bytes. */
const val ROLE_PHOTO: Byte = 4

/** The mood guess and mentions diary-brain derived (analysis.pdy, protocol §6.3): one frame of JSON. */
const val ROLE_ANALYSIS: Byte = 5

/** Grove's keep/drop book of suggested names (names.pdy, [NameStore]): one frame of JSON, never uploaded. */
const val ROLE_NAMES: Byte = 6

/** Largest ciphertext a single frame may carry; a larger ct_len is rejected (write) or treated as end of stream (read). */
const val MAX_FRAME_CT = 4_194_304

private val MAGIC = byteArrayOf('P'.code.toByte(), 'D'.code.toByte(), 'Y'.code.toByte(), '1'.code.toByte())
private const val NONCE_PREFIX_LEN = 4
private const val KEY_BYTES = 32

/** Length of a file's nonce prefix and of its AES-256 key, for whoever keeps them ([ResumeKeys]). */
internal const val NONCE_PREFIX_BYTES = NONCE_PREFIX_LEN
internal const val ENTRY_KEY_BYTES = KEY_BYTES
private const val GCM_TAG_BITS = 128
private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8

/**
 * OAEP-SHA256/MGF1-SHA256: what the recovery key (and the golden fixture / Python recovery
 * tool, which never change) use, and the default for [EntryKey.open] so existing callers that
 * don't pass [EntryKey.open]'s oaep keep working.
 */
val OAEP_SHA256: OAEPParameterSpec = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)

/**
 * OAEP-SHA256/MGF1-SHA1: what AndroidKeyStore supports for RSA-OAEP before API 34 (minSdk is
 * 31) - the device key's recipients use this spec instead of [OAEP_SHA256].
 */
val OAEP_DEVICE: OAEPParameterSpec = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

/** A public key an entry key is wrapped to; [id] e.g. "device:diary-device-v1" or "recovery:<fingerprint>". [oaep] is the spec this recipient's wrap/unwrap must use (device recipients use [OAEP_DEVICE]; everyone else, [OAEP_SHA256]). */
class Recipient(val id: String, val publicKey: PublicKey, val oaep: OAEPParameterSpec = OAEP_SHA256)

/** The header as parsed off the wire: each recipient's still-wrapped key, and the file's nonce prefix. */
class Header(val recipients: Map<String, ByteArray>, val noncePrefix: ByteArray)

/** No private key in hand unwraps the entry key (wrong key, or the Keystore key was invalidated). */
class KeyUnavailable(cause: Throwable) : Exception(cause)

/**
 * The per-entry AES-256-GCM key: unique per entry, wrapped with RSA-OAEP to
 * every recipient so either the device key or the recovery key opens it.
 * [header] is written once, up front; frames follow it.
 *
 * [canEncrypt] is true only for a key made by [new]. A key unwrapped by
 * [open] is read-only: nothing it was ever used to encrypt has a frame
 * index left for this process to know about, so letting it write risks
 * nonce reuse against frames already on disk. [FrameWriter] enforces this.
 * Task 3 re-seals an existing entry's meta from a fresh single-frame file
 * written with its own [new]-made key, never by resuming an opened one.
 *
 * The one sanctioned exception is [resumed]: the audio file key kept by [ResumeKeys], writable
 * again from the number of whole frames already on disk. Every writable key refuses to encrypt
 * an index below one it has already used ([encrypt]), so within one key no index is sealed twice.
 */
class EntryKey private constructor(
    private val secret: ByteArray,
    private val noncePrefix: ByteArray,
    private val wrapped: Map<String, ByteArray>,
    internal val canEncrypt: Boolean,
    firstIndex: Long = 0,
) {
    private val keySpec = SecretKeySpec(secret, "AES")

    /** The lowest frame index this key may still encrypt: one past the highest it has used. */
    private var nextIndex: Long = firstIndex

    /** Test seam: told (role, frame index) after every encryption this key performs. */
    internal var onEncrypt: ((Byte, Long) -> Unit)? = null

    /** The file key and nonce prefix, for [ResumeKeys.save] only. Copies; the caller wipes them. */
    internal fun resumeMaterial(): Pair<ByteArray, ByteArray> = secret.copyOf() to noncePrefix.copyOf()

    /** The exact header bytes for this entry: magic, recipients, nonce prefix. */
    fun header(): ByteArray = headerBytes(wrapped, noncePrefix)

    private fun nonceFor(frameIndex: Long): ByteArray =
        ByteBuffer.allocate(noncePrefix.size + 8).put(noncePrefix).putLong(frameIndex).array()

    private fun aad(role: Byte, frameIndex: Long): ByteArray =
        ByteBuffer.allocate(MAGIC.size + 1 + 8).put(MAGIC).put(role).putLong(frameIndex).array()

    /**
     * Seals [plain] as frame [frameIndex]. Throws [IllegalStateException] for a decrypt-only key
     * and for an index below [nextIndex] (already used by this key, or below where a resumed
     * key starts): the nonce is prefix . index, so that would be nonce reuse.
     */
    internal fun encrypt(plain: ByteArray, role: Byte, frameIndex: Long): ByteArray {
        check(canEncrypt) { "EntryKey from open() is decrypt-only; FrameWriter needs a key from new()" }
        synchronized(this) {
            check(frameIndex >= nextIndex) { "frame index $frameIndex already used (next free is $nextIndex)" }
            nextIndex = frameIndex + 1
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonceFor(frameIndex)))
        cipher.updateAAD(aad(role, frameIndex))
        val ct = cipher.doFinal(plain)
        onEncrypt?.invoke(role, frameIndex)
        return ct
    }

    /** Throws (AEADBadTagException or similar) on a bad tag; the caller treats that as end-of-stream. */
    internal fun decrypt(ct: ByteArray, role: Byte, frameIndex: Long): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonceFor(frameIndex)))
        cipher.updateAAD(aad(role, frameIndex))
        return cipher.doFinal(ct)
    }

    companion object {
        /** A fresh random entry key, wrapped to every recipient. */
        fun new(recipients: List<Recipient>, random: SecureRandom = SecureRandom()): EntryKey {
            val secret = ByteArray(KEY_BYTES).also { random.nextBytes(it) }
            val noncePrefix = ByteArray(NONCE_PREFIX_LEN).also { random.nextBytes(it) }
            val wrapped = LinkedHashMap<String, ByteArray>()
            for (r in recipients) {
                val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
                cipher.init(Cipher.ENCRYPT_MODE, r.publicKey, r.oaep)
                wrapped[r.id] = cipher.doFinal(secret)
            }
            return EntryKey(secret, noncePrefix, wrapped, canEncrypt = true)
        }

        /**
         * Unwraps the entry key from [header] using [privateKey], trying every
         * recipient whose id starts with [idPrefix] ("device:" or "recovery:").
         * [oaep] must match how that recipient's key was wrapped ([OAEP_DEVICE] for
         * a device recipient, [OAEP_SHA256] - the default - for everyone else).
         * Throws [KeyUnavailable] when none of them unwrap.
         */
        fun open(header: Header, privateKey: PrivateKey, idPrefix: String, oaep: OAEPParameterSpec = OAEP_SHA256): EntryKey =
            EntryKey(unwrapSecret(header, privateKey, idPrefix, oaep), header.noncePrefix, header.recipients, canEncrypt = false)

        /**
         * The audio file key [ResumeKeys] kept, writable again from frame [nextIndex]: the number
         * of whole frames on disk after the file was cut back to [wholeFramesEnd]. [header] is
         * the file's own header bytes; its nonce prefix must be [noncePrefix] (otherwise the key
         * belongs to another file, and IllegalArgumentException). Only [EntryStore.resume] calls
         * this, with one writer per entry at a time ([EntryStore.activeId]).
         */
        fun resumed(secret: ByteArray, noncePrefix: ByteArray, header: ByteArray, nextIndex: Long): EntryKey {
            require(secret.size == KEY_BYTES && noncePrefix.size == NONCE_PREFIX_LEN) { "not an entry key" }
            require(nextIndex >= 0) { "negative frame index" }
            val parsed = readHeader(header.inputStream())
            require(parsed.length() == header.size) { "trailing bytes after the header" }
            require(parsed.noncePrefix.contentEquals(noncePrefix)) { "resume key belongs to another file" }
            return EntryKey(secret.copyOf(), noncePrefix.copyOf(), parsed.recipients, canEncrypt = true, firstIndex = nextIndex)
        }
    }
}

/** The file key off [header] through the first recipient starting with [idPrefix] that unwraps; [KeyUnavailable] if none does. */
private fun unwrapSecret(header: Header, privateKey: PrivateKey, idPrefix: String, oaep: OAEPParameterSpec): ByteArray {
    var lastError: Throwable? = null
    for ((id, w) in header.recipients) {
        if (!id.startsWith(idPrefix)) continue
        try {
            val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
            cipher.init(Cipher.DECRYPT_MODE, privateKey, oaep)
            return cipher.doFinal(w)
        } catch (e: Exception) {
            lastError = e
        }
    }
    throw KeyUnavailable(lastError ?: IOException("no recipient matches '$idPrefix'"))
}

/** Header bytes: magic, the recipients in order, the nonce prefix (the layout at the top of this file). */
private fun headerBytes(wrapped: Map<String, ByteArray>, noncePrefix: ByteArray): ByteArray {
    require(wrapped.size <= 255) { "too many recipients" }
    val out = ByteArrayOutputStream()
    out.write(MAGIC)
    out.write(wrapped.size)
    for ((id, w) in wrapped) {
        val idBytes = id.toByteArray(Charsets.US_ASCII)
        require(idBytes.size <= 255 && w.size <= 0xFFFF) { "recipient id or wrapped key too long" }
        out.write(idBytes.size)
        out.write(idBytes)
        out.write((w.size ushr 8) and 0xFF)
        out.write(w.size and 0xFF)
        out.write(w)
    }
    out.write(noncePrefix)
    return out.toByteArray()
}

/** How many bytes [header] takes on disk, i.e. where the first frame starts. */
fun Header.length(): Int =
    MAGIC.size + 1 + recipients.entries.sumOf { (id, w) -> 1 + id.toByteArray(Charsets.US_ASCII).size + 2 + w.size } + NONCE_PREFIX_LEN

/**
 * A new header for a file that already has [header]: the same recipients in the same order,
 * plus each of [add] (an id already there is re-wrapped in place), and the same nonce prefix.
 * The file key is unwrapped with [privateKey] through a recipient starting with [idPrefix]
 * ([oaep] as for [EntryKey.open]) and wrapped to every [add] recipient with its own spec.
 * The frames after the header are untouched, so this is a re-wrap, not a re-seal: nothing is
 * encrypted again and no nonce is reused (protocol §5.1; diary-brain's `sealed.rewrap()`
 * is the reference). Throws [KeyUnavailable] when nothing unwraps.
 */
fun rewrapHeader(header: Header, privateKey: PrivateKey, idPrefix: String, oaep: OAEPParameterSpec, add: List<Recipient>): ByteArray {
    val secret = unwrapSecret(header, privateKey, idPrefix, oaep)
    try {
        val wrapped = LinkedHashMap(header.recipients)
        for (r in add) {
            val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
            cipher.init(Cipher.ENCRYPT_MODE, r.publicKey, r.oaep)
            wrapped[r.id] = cipher.doFinal(secret)
        }
        return headerBytes(wrapped, header.noncePrefix)
    } finally {
        secret.fill(0)
    }
}

/**
 * Where the last whole frame of a sealed file ends, reading only the length prefixes (no key
 * needed): the file's size for one written to the end, less when a crash left a partial frame.
 * What an upload sends (protocol §5.3). The first frame starts [headerLength] bytes in; [file]'s
 * size is read once, so a file still growing is measured as it was.
 */
fun wholeFramesEnd(file: FileChannel, headerLength: Int): Long {
    val size = file.size()
    var off = headerLength.toLong()
    val lenBuf = ByteBuffer.allocate(4)
    while (off + 4 <= size) {
        lenBuf.clear()
        while (lenBuf.hasRemaining()) {
            if (file.read(lenBuf, off + lenBuf.position()) < 0) return off
        }
        val len = lenBuf.getInt(0)
        if (len < GCM_TAG_BYTES || len > MAX_FRAME_CT || off + 4 + len > size) break
        off += 4 + len
    }
    return off
}

/**
 * How many frames lie between [headerLength] and [end] (a [wholeFramesEnd] of the same file),
 * walking only the length prefixes: the frame index the next frame appended at [end] must use.
 */
fun countFrames(file: FileChannel, headerLength: Int, end: Long): Long {
    var off = headerLength.toLong()
    var n = 0L
    val lenBuf = ByteBuffer.allocate(4)
    while (off < end) {
        lenBuf.clear()
        while (lenBuf.hasRemaining()) {
            if (file.read(lenBuf, off + lenBuf.position()) < 0) throw IOException("frame ends early")
        }
        off += 4 + lenBuf.getInt(0)
        n++
    }
    check(off == end) { "frames don't end at $end" }
    return n
}

/** Parses the header written by [EntryKey.header] off [input], positioned at its start. */
fun readHeader(input: InputStream): Header {
    val magic = ByteArray(MAGIC.size)
    readFully(input, magic)
    if (!magic.contentEquals(MAGIC)) throw IOException("bad magic: not a sealed entry file")
    val count = readU8(input)
    val recipients = LinkedHashMap<String, ByteArray>()
    repeat(count) {
        val idLen = readU8(input)
        val idBytes = ByteArray(idLen)
        readFully(input, idBytes)
        val id = String(idBytes, Charsets.US_ASCII)
        val wrappedLen = readU16(input)
        val wrapped = ByteArray(wrappedLen)
        readFully(input, wrapped)
        recipients[id] = wrapped
    }
    val noncePrefix = ByteArray(NONCE_PREFIX_LEN)
    readFully(input, noncePrefix)
    return Header(recipients, noncePrefix)
}

private fun readFully(input: InputStream, buf: ByteArray) {
    var off = 0
    while (off < buf.size) {
        val n = input.read(buf, off, buf.size - off)
        if (n < 0) throw IOException("truncated header")
        off += n
    }
}

private fun readU8(input: InputStream): Int {
    val b = input.read()
    if (b < 0) throw IOException("truncated header")
    return b
}

private fun readU16(input: InputStream): Int = (readU8(input) shl 8) or readU8(input)

/**
 * Writes AES-GCM frames of [role] to [out] (positioned after the header, or after the last
 * whole frame when resuming), indexed from [startIndex]. [key] must be one made by
 * [EntryKey.new] (start 0) or [EntryKey.resumed] (start = its nextIndex): a key from
 * [EntryKey.open] is decrypt-only (reusing it to write risks a nonce/frame-index collision with
 * what's already on disk), and [write] throws [IllegalStateException] rather than let that
 * happen - as it does for an index the key has already used.
 */
class FrameWriter(private val out: OutputStream, private val key: EntryKey, private val role: Byte, startIndex: Long = 0) {
    /** The index the next [write] seals: [startIndex] plus the frames written so far. */
    var frames: Long = startIndex
        private set

    fun write(plain: ByteArray) {
        val ct = key.encrypt(plain, role, frames)
        require(ct.size <= MAX_FRAME_CT) { "frame ciphertext ${ct.size} exceeds MAX_FRAME_CT ($MAX_FRAME_CT)" }
        out.write(ByteBuffer.allocate(4).putInt(ct.size).array())
        out.write(ct)
        frames++
    }
}

/**
 * Reads AES-GCM frames of [role] from [input] (positioned after the header), in order from
 * index 0. Stops cleanly - without throwing - at the first frame that is short (truncated
 * write), out of range (ct_len outside 16..MAX_FRAME_CT: too small to hold a GCM tag, or too
 * large to trust as an allocation size - a corrupted length prefix is not a reason to try to
 * allocate gigabytes), or fails authentication (tampering, or frames out of order: the index
 * is in the AAD).
 */
class FrameReader(private val input: InputStream, private val key: EntryKey, private val role: Byte) : Iterator<ByteArray> {
    private var index = 0L
    private var pending: ByteArray? = null
    private var done = false

    private fun fill() {
        if (pending != null || done) return
        val lenBuf = ByteArray(4)
        if (!tryReadFully(lenBuf)) {
            done = true
            return
        }
        val len = ByteBuffer.wrap(lenBuf).int
        if (len < GCM_TAG_BYTES || len > MAX_FRAME_CT) {
            done = true
            return
        }
        val ct = ByteArray(len)
        if (!tryReadFully(ct)) {
            done = true
            return
        }
        pending = try {
            key.decrypt(ct, role, index)
        } catch (e: java.security.GeneralSecurityException) {
            // AEADBadTagException (bad/missing tag) and friends (e.g. Conscrypt's
            // IllegalBlockSizeException) all mean this frame doesn't decode: stop here.
            done = true
            return
        }
        index++
    }

    private fun tryReadFully(buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }

    override fun hasNext(): Boolean {
        fill()
        return pending != null
    }

    override fun next(): ByteArray {
        if (!hasNext()) throw NoSuchElementException()
        val result = pending!!
        pending = null
        return result
    }
}
