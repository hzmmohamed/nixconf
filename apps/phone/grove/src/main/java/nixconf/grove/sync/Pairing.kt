package nixconf.grove.sync

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.PublicKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nixconf.grove.OAEP_SHA256
import nixconf.grove.Recipient
import nixconf.grove.RecoveryKey

// Pairing with diary-brain (protocol §4): the phone asks to enrol with a fresh signing key and
// shows a short code; the owner approves it on the brain host (`doas diary-brain enrol approve
// <code>`); the phone polls until it reads "approved". No secret is ever shown or typed.

enum class PairState { Pending, Approved }

/** This phone's pairing, as saved: where the brain is, its key, and this install's signing key. */
@Serializable
data class Pairing(
    val url: String,
    val recipientId: String,
    /** The brain fingerprint grouped by four ("ab12 cd34 ef56 7890"), as `enrol approve` prints it. */
    val fingerprint: String,
    val publicKeyPem: String,
    val deviceId: String,
    val keyAlias: String,
    val state: PairState,
    val code: String? = null,
    val expiresAt: Long? = null,
    val approvedAt: Long? = null,
) {
    val label: String get() = BrainUrl.label(url)

    /** The brain as an entry recipient (§5.1): OAEP SHA-256 / MGF1-SHA-256, like the recovery key. */
    fun recipient(): Recipient = Recipient(recipientId, brainKey(publicKeyPem), OAEP_SHA256)
}

/** Why pairing stopped; the UI says each in its own fixed words. */
class PairingError(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        /** Not an `https://host[:port]` address. */
        BadAddress,

        /** No answer (Tailscale off, wrong address, the brain down). */
        Unreachable,

        /** Something answered, but not a diary-brain we can trust (bad key, fingerprint not its key's). */
        NotABrain,

        /** The brain has four requests pending already. */
        Busy,

        /** The code ran out (10 minutes) or the owner rejected it: start again. */
        Expired,
        Rejected,

        /** Anything else (an odd answer, the Keystore): try again. */
        Failed,
    }
}

/** The brain's RSA public key; throws [PairingError] (NotABrain) unless it is SPKI RSA >= 3072. */
fun brainKey(pem: String): PublicKey =
    RecoveryKey.parsePem(pem).getOrElse { throw PairingError(PairingError.Reason.NotABrain) }

/** §4.1: `recipient_id` must be `brain:` + the fingerprint of the key it came with. */
fun verifyBrain(info: BrainInfo): PublicKey {
    if (info.api != 1) throw PairingError(PairingError.Reason.NotABrain)
    val key = brainKey(info.publicKeyPem)
    val fp = RecoveryKey.fingerprint(key)
    if (info.recipientId != "brain:" + fp.replace(" ", "")) throw PairingError(PairingError.Reason.NotABrain)
    return key
}

/**
 * The pairing steps against one brain. [client] is built for the address being paired and
 * signs with the new install key ([signer], alias [keyAlias]).
 */
class PairingFlow(private val client: BrainClient, private val signer: DeviceSigner, private val keyAlias: String) {
    /** Steps 1-2: fetch and check the brain, ask to enrol. The result is [PairState.Pending] with the code to show. */
    fun begin(url: String, name: String, app: String, appVersion: String): Pairing {
        val info = call { client.brainInfo() }
        val key = verifyBrain(info)
        val enrol = try {
            call { client.enrol(name, app, appVersion) }
        } catch (e: BrainError) {
            when (e.code) {
                // This key is enrolled already (an earlier approval whose answer we lost).
                "already_enrolled" -> return pairing(url, info, key, PairState.Approved, null, null)
                "rate_limited" -> throw PairingError(PairingError.Reason.Busy)
                else -> throw e
            }
        }
        if (enrol.deviceId != signer.deviceId) throw PairingError(PairingError.Reason.NotABrain)
        return pairing(url, info, key, PairState.Pending, enrol.code, enrol.expiresAt)
    }

    /** Step 5, once: the same pairing approved, unchanged while pending; [PairingError] when it can't be any more. */
    fun poll(p: Pairing, now: Long): Pairing = when (call { client.enrolStatus() }) {
        "approved" -> p.copy(state = PairState.Approved, code = null, expiresAt = null, approvedAt = now)
        "pending" -> p
        "rejected" -> throw PairingError(PairingError.Reason.Rejected)
        else -> throw PairingError(PairingError.Reason.Expired) // expired, unknown
    }

    private fun pairing(url: String, info: BrainInfo, key: PublicKey, state: PairState, code: String?, expiresAt: Long?) = Pairing(
        url = url,
        recipientId = info.recipientId,
        fingerprint = RecoveryKey.fingerprint(key),
        publicKeyPem = RecoveryKey.toPem(key),
        deviceId = signer.deviceId,
        keyAlias = keyAlias,
        state = state,
        code = code,
        expiresAt = expiresAt,
    )

    private inline fun <T> call(f: () -> T): T = try {
        f()
    } catch (e: IOException) {
        throw PairingError(PairingError.Reason.Unreachable)
    }
}

/** [Pairing] in one small JSON file (public data only: an address, a public key, ids). */
class PairingStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): Pairing? = try {
        if (file.isFile) json.decodeFromString(Pairing.serializer(), file.readText()) else null
    } catch (e: Exception) {
        null
    }

    fun save(p: Pairing?) {
        if (p == null) {
            file.delete()
            return
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(json.encodeToString(Pairing.serializer(), p).toByteArray())
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) throw IOException("cannot save pairing")
    }
}
