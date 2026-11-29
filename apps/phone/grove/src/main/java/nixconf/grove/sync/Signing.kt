package nixconf.grove.sync

import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.util.Base64

// DIARY-SIG-1, the request signature diary-brain checks on every call but three (protocol
// §3, docs/plans/2026-11-29-diary-brain-protocol.md). The canonical string is seven lines:
// version, METHOD, the request target exactly as sent, timestamp, nonce, device id, body
// SHA-256. diary-brain's auth.py is the other half; both are checked against the same
// vectors (src/test/resources/diary/sig-vectors.json).

/** The phone's P-256 signing key: its SPKI DER public half and DER ECDSA-SHA256 signatures. */
interface DeviceSigner {
    val publicKeyDer: ByteArray

    /** `device_id`: what diary-brain knows this install by. */
    val deviceId: String get() = DiarySig.deviceId(publicKeyDer)

    fun sign(message: ByteArray): ByteArray
}

/** A [DeviceSigner] over any JCA EC key: AndroidKeyStore on the phone, a software key in tests. */
class JcaSigner(private val privateKey: PrivateKey, override val publicKeyDer: ByteArray) : DeviceSigner {
    override fun sign(message: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(privateKey)
        update(message)
        sign()
    }
}

object DiarySig {
    const val VERSION = "DIARY-SIG-1"
    const val H_DEVICE = "X-Diary-Device"
    const val H_TIMESTAMP = "X-Diary-Timestamp"
    const val H_NONCE = "X-Diary-Nonce"
    const val H_CONTENT = "X-Diary-Content-SHA256"
    const val H_SIGNATURE = "X-Diary-Signature"

    val EMPTY_SHA256: String = sha256Hex(ByteArray(0))

    fun canonical(method: String, target: String, timestamp: Long, nonce: String, deviceId: String, contentSha256: String): ByteArray =
        listOf(VERSION, method.uppercase(), target, timestamp.toString(), nonce, deviceId, contentSha256)
            .joinToString("\n")
            .toByteArray(Charsets.UTF_8)

    /** First 16 lowercase hex chars of SHA-256 over the key's SPKI DER (the recovery key's fingerprint convention). */
    fun deviceId(spkiDer: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(spkiDer)).take(16)

    /** 16 random bytes, base64url without padding: 22 characters. */
    fun newNonce(random: SecureRandom): String = b64url(ByteArray(16).also(random::nextBytes))

    /** The five signing headers for one request whose body hashes to [contentSha256]. */
    fun headers(signer: DeviceSigner, method: String, target: String, contentSha256: String, timestamp: Long, nonce: String): Map<String, String> {
        val deviceId = signer.deviceId
        val signature = signer.sign(canonical(method, target, timestamp, nonce, deviceId, contentSha256))
        return linkedMapOf(
            H_DEVICE to deviceId,
            H_TIMESTAMP to timestamp.toString(),
            H_NONCE to nonce,
            H_CONTENT to contentSha256,
            H_SIGNATURE to b64url(signature),
        )
    }

    fun sha256Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun b64url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
