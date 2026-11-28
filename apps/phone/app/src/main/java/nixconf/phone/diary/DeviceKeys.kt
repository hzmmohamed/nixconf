package nixconf.phone.diary

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher

// Device key: RSA-3072 in AndroidKeyStore, alias "diary-device-v<N>" (N starts at 1 and only
// ever goes up). It's locked behind biometric/device-credential auth
// (setUserAuthenticationRequired) so a passive snoop with the phone unlocked-but-idle can't
// read entries just by opening the list; encryption itself (wrapping a fresh entry key to the
// device's *public* key) is done in software from the exported public key, so capture never
// waits on auth (constraints.md: "Capture never depends on unlock"). The recovery key is the
// user's own backup: its public half lives in SharedPreferences (pasted in, see
// RecoveryKey.parsePem), its private half never touches this phone -
// apps/phone/tools/diary_recover.py is the only thing that ever uses it.
//
// R24: privateKey() never generates or rotates - it returns the current alias's key, or
// throws. Rotation happens two other ways: publicRecipients() creates/regenerates the current
// alias lazily when it needs public recipients to seal with (first use, or an alias that's
// simply missing); probeOnce() runs once per process and checks whether the *current* key is
// still usable at all (it may be present but KeyPermanentlyInvalidatedException-unusable,
// which publicRecipients()'s own generation check can't see), persisting a rotation if not.

private const val PREFS = "diary"
private const val PREF_DEVICE_KEY_VERSION = "deviceKeyVersion"
private const val PREF_LOST_VERSION = "deviceKeyLostVersion"
private const val PREF_RECOVERY_PEM = "recoveryPem"
private const val ALIAS_PREFIX = "diary-device-v"
private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val RSA_KEY_SIZE = 3072
private const val USER_AUTH_WINDOW_SECONDS = 300

enum class KeyStatus { Ok, NoRecoveryKey, DeviceKeyLost, DeviceKeyUnavailable }

/**
 * The exact copy shown for [s], or null when there's nothing to say. Never mentions entry
 * content - these are process states, not diary data.
 */
fun keyStatusMessage(s: KeyStatus): String? = when (s) {
    KeyStatus.NoRecoveryKey -> "Entries can only be read on this phone. Add a recovery key in Diary settings."
    KeyStatus.DeviceKeyLost -> "This phone's key is gone; entries can be read with your recovery key."
    KeyStatus.DeviceKeyUnavailable -> "Set a screen lock to read entries on this phone. New entries are sealed to your recovery key only."
    KeyStatus.Ok -> null
}

/** Thrown by [DeviceKeys.publicRecipients] (R23) when neither a device key nor a recovery key could back an entry - never silently seals to an empty recipient list. */
class NoRecipients : Exception("Set a screen lock or add a recovery key before recording.")

/**
 * Pure mapping from a failure (if any) plus whether a recovery key is set, to [KeyStatus]. [t]
 * is what a caller saw trying to use the device key - e.g. the [KeyUnavailable] an
 * [EntryStore.list]/[EntryStore.openForRead] call threw, or null when nothing failed.
 *
 * `KeyPermanentlyInvalidatedException` (thrown by AndroidKeyStore once its auth enrollment
 * changes - e.g. the screen lock is removed) means [KeyStatus.DeviceKeyLost], whether it's [t]
 * itself or buried in a cause chain (that's how it arrives wrapped in [KeyUnavailable]).
 * `UserNotAuthenticatedException` is deliberately not matched here: that's "ask for unlock"
 * ([needsUnlock]), not a status this function reports.
 *
 * Matched by simple class name, not `is KeyPermanentlyInvalidatedException`: that real class
 * lives in android.jar stubs and throws "not mocked" if ever constructed on the JVM test
 * runner, so [KeyStatusTest] exercises this with a fake class of the same simple name instead
 * of the real one - matching by name keeps that test honest about what it's actually proving
 * (the mapping logic) while staying constructible outside a device/emulator.
 */
fun keyStatusOf(t: Throwable?, recoverySet: Boolean): KeyStatus {
    if (isKeyPermanentlyInvalidated(t)) return KeyStatus.DeviceKeyLost
    if (!recoverySet) return KeyStatus.NoRecoveryKey
    return KeyStatus.Ok
}

/**
 * True when [t] (or something in its cause chain) is a Keystore `UserNotAuthenticatedException`
 * - "ask for unlock", not any [KeyStatus]. Same simple-name matching as [isKeyPermanentlyInvalidated],
 * for the same reason (the real class is an unconstructable android.jar stub on the JVM test runner).
 */
fun needsUnlock(t: Throwable?): Boolean = matchesByName(t, "UserNotAuthenticatedException")

private fun isKeyPermanentlyInvalidated(t: Throwable?): Boolean = matchesByName(t, "KeyPermanentlyInvalidatedException")

private fun matchesByName(t: Throwable?, simpleName: String): Boolean {
    var cur: Throwable? = t
    var hops = 0
    while (cur != null && hops < 16) {
        if (cur.javaClass.simpleName == simpleName) return true
        cur = cur.cause
        hops++
    }
    return false
}

/** What [DeviceKeys]' once-per-process probe of the current device key decided. */
enum class ProbeOutcome { Ok, Rotate }

/**
 * Pure decision for the device key health probe (R24): [aliasPresent] is whether the current
 * alias is still in the Keystore; [initError] is whatever a `Cipher.init(DECRYPT_MODE, ...)`
 * against it threw (null if it didn't throw, or the probe wasn't attempted because the alias
 * was already missing). An alias that's simply gone, or a key that's permanently invalidated
 * (even buried in [initError]'s cause chain), both mean [ProbeOutcome.Rotate] - the current key
 * can never decrypt again, so the caller should move to the next version before sealing
 * anything else to it. `UserNotAuthenticatedException` (just locked) is [ProbeOutcome.Ok]: that
 * means the key is fine, it's just waiting for unlock.
 */
fun keyProbeOutcome(aliasPresent: Boolean, initError: Throwable?): ProbeOutcome =
    if (!aliasPresent || isKeyPermanentlyInvalidated(initError)) ProbeOutcome.Rotate else ProbeOutcome.Ok

/** Parses and fingerprints a recovery key's *public* half, pasted in as PEM. */
object RecoveryKey {
    /**
     * [text] must contain an SPKI "-----BEGIN PUBLIC KEY-----" PEM block of an RSA key >= 3072
     * bits; surrounding prose (an email, a chat message) around that block is tolerated - only
     * the first such block is read. Any header containing "PRIVATE KEY-----" (PKCS8 "BEGIN
     * PRIVATE KEY", PKCS1 "BEGIN RSA PRIVATE KEY", "BEGIN EC PRIVATE KEY", "BEGIN ENCRYPTED
     * PRIVATE KEY", OpenSSH's "BEGIN OPENSSH PRIVATE KEY") gets a specific error instead, so the
     * user knows they pasted the wrong half rather than garbage.
     */
    fun parsePem(text: String): Result<PublicKey> {
        if (text.contains("PRIVATE KEY-----")) {
            return Result.failure(IllegalArgumentException("this is a private key; paste the public one"))
        }
        val match = PUBLIC_KEY_BLOCK.find(text)
            ?: return Result.failure(IllegalArgumentException("not a public key (PEM)"))
        val der = try {
            Base64.getDecoder().decode(match.groupValues[1].filterNot { it.isWhitespace() })
        } catch (e: IllegalArgumentException) {
            return Result.failure(IllegalArgumentException("not a public key (PEM)"))
        }
        val key = try {
            KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("not a public key (PEM)"))
        }
        val rsa = key as? RSAPublicKey ?: return Result.failure(IllegalArgumentException("not a public key (PEM)"))
        if (rsa.modulus.bitLength() < RSA_KEY_SIZE) {
            return Result.failure(IllegalArgumentException("needs RSA 3072 or larger"))
        }
        return Result.success(key)
    }

    /** First 16 hex chars of SHA-256(SPKI DER), lowercase, grouped by 4 with spaces: "ab12 cd34 ef56 7890". */
    fun fingerprint(key: PublicKey): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.encoded)
        val hex = digest.joinToString("") { "%02x".format(it) }.take(16)
        return hex.chunked(4).joinToString(" ")
    }

    /** Re-encodes [key] as a clean SPKI PEM - what [DeviceKeys.recoveryPem] actually stores, dropping any pasted-in prose. */
    fun toPem(key: PublicKey): String {
        val b64 = Base64.getEncoder().encodeToString(key.encoded)
        return "-----BEGIN PUBLIC KEY-----\n" + b64.chunked(64).joinToString("\n") + "\n-----END PUBLIC KEY-----\n"
    }

    private val PUBLIC_KEY_BLOCK = Regex("-----BEGIN PUBLIC KEY-----([\\s\\S]*?)-----END PUBLIC KEY-----")
}

/**
 * The device's own Keystore key (generation, export, auth-gated private access) plus the
 * recovery key preference. Thin by design: no UI here (BiometricPrompt is Task 8).
 */
class DeviceKeys(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    /** Set once per process by [probeOnce]; read by [status]. */
    @Volatile private var probed = false

    /** Set by the most recent [publicRecipients] call: true iff it couldn't get a device recipient at all. */
    @Volatile private var deviceKeyUnavailable = false

    /**
     * SharedPreferences-backed; null means no recovery key has been set. The setter validates
     * with [RecoveryKey.parsePem] and stores only the re-encoded SPKI PEM - never raw pasted-in
     * text - so a stored value always parses (an invalid paste is rejected here, by throwing
     * [RecoveryKey.parsePem]'s own [IllegalArgumentException], rather than being stored and
     * silently counting as "no recovery key set" later). `null` or blank clears it.
     */
    var recoveryPem: String?
        get() = prefs.getString(PREF_RECOVERY_PEM, null)
        set(value) {
            if (value.isNullOrBlank()) {
                prefs.edit().remove(PREF_RECOVERY_PEM).apply()
                return
            }
            val key = RecoveryKey.parsePem(value).getOrElse { throw it }
            prefs.edit().putString(PREF_RECOVERY_PEM, RecoveryKey.toPem(key)).apply()
        }

    /** True iff a recovery key is set *and* still parses (defensive: [recoveryPem]'s setter already guarantees this). */
    private fun recoverySet(): Boolean = recoveryPem?.let { RecoveryKey.parsePem(it).isSuccess } ?: false

    private fun aliasFor(version: Int) = "$ALIAS_PREFIX$version"

    private fun currentVersion(): Int = prefs.getInt(PREF_DEVICE_KEY_VERSION, 1)

    /** Records v1 as current if no version has ever been recorded. Idempotent; doesn't touch the Keystore. */
    @Synchronized
    private fun ensureVersionRecorded() {
        if (!prefs.contains(PREF_DEVICE_KEY_VERSION)) {
            prefs.edit().putInt(PREF_DEVICE_KEY_VERSION, 1).commit()
        }
    }

    /**
     * Generates [alias] unless it's already in the Keystore. The containsAlias check (R24's
     * "before generating alias N, reuse it if already present") matters for more than just
     * avoiding wasted work: a crash or a race between two callers both resolving the same
     * "missing" alias must not regenerate a *second* key pair under the same name - the first
     * writer's generation wins, and the existing cert/key is reused.
     */
    @Synchronized
    private fun ensureGenerated(alias: String) {
        if (keyStore.containsAlias(alias)) return
        generate(alias)
    }

    private fun generate(alias: String) {
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(RSA_KEY_SIZE)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(
                USER_AUTH_WINDOW_SECONDS,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
            .setInvalidatedByBiometricEnrollment(false)
            .build()
        gen.initialize(spec)
        // Throws (e.g. InvalidAlgorithmParameterException: "Secure lock screen must be enabled")
        // when there's no secure lock screen to gate auth on - publicRecipients() is what
        // catches that (R23).
        gen.generateKeyPair()
    }

    /** The device key's public half, re-derived from the Keystore certificate so it never needs auth. */
    private fun publicKeyFor(alias: String): PublicKey {
        val cert = keyStore.getCertificate(alias)
        return KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(cert.publicKey.encoded))
    }

    /**
     * Runs once per process: checks whether the *current* device key is still usable, beyond
     * just "is the alias present" (which [ensureGenerated] already handles on its own path).
     * `Cipher.init` against it is what actually surfaces `KeyPermanentlyInvalidatedException` -
     * `KeyStore.getKey` alone does not. On [ProbeOutcome.Rotate], persists which version was
     * lost (so [status] can report [KeyStatus.DeviceKeyLost] until [dismissKeyLost]) and moves
     * the current version forward, all via `commit()` so a process that dies right after still
     * leaves a consistent pref, never a dangling in-flight rotation.
     */
    @Synchronized
    private fun probeOnce() {
        if (probed) return
        probed = true
        if (!prefs.contains(PREF_DEVICE_KEY_VERSION)) return // never created yet - nothing to probe
        val version = currentVersion()
        val alias = aliasFor(version)
        val aliasPresent = keyStore.containsAlias(alias)
        val initError = if (aliasPresent) tryInitCipher(alias) else null
        if (keyProbeOutcome(aliasPresent, initError) == ProbeOutcome.Rotate) {
            prefs.edit().putInt(PREF_LOST_VERSION, version).commit()
            prefs.edit().putInt(PREF_DEVICE_KEY_VERSION, version + 1).commit()
        }
    }

    private fun tryInitCipher(alias: String): Throwable? = try {
        val key = keyStore.getKey(alias, null) as PrivateKey
        Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding").init(Cipher.DECRYPT_MODE, key, OAEP_DEVICE)
        null
    } catch (e: Exception) {
        e
    }

    /**
     * The device recipient (current alias, [OAEP_DEVICE]) plus the recovery recipient when set
     * ([OAEP_SHA256]). Creates the device key on first use; needs no auth to call.
     *
     * R23: if the device key can't be made at all (typically: no secure lock screen set, so
     * [generate] throws) and a recovery key is set, this falls back to recovery-only recipients
     * instead of propagating - new entries are still sealed, just to the recovery key alone
     * ([status] reports [KeyStatus.DeviceKeyUnavailable] until this succeeds again). With
     * neither a device key nor a recovery key, there is nothing to seal to at all: this throws
     * [NoRecipients] rather than ever return an empty list.
     */
    fun publicRecipients(): List<Recipient> {
        probeOnce()
        val deviceRecipient = try {
            ensureVersionRecorded()
            val alias = aliasFor(currentVersion())
            ensureGenerated(alias)
            deviceKeyUnavailable = false
            Recipient("device:$alias", publicKeyFor(alias), OAEP_DEVICE)
        } catch (e: Exception) {
            deviceKeyUnavailable = true
            null
        }
        val recoveryKey = recoveryPem?.let { RecoveryKey.parsePem(it).getOrNull() }
        val recoveryRecipient = recoveryKey?.let { key ->
            Recipient("recovery:${RecoveryKey.fingerprint(key).replace(" ", "")}", key, OAEP_SHA256)
        }
        val recipients = listOfNotNull(deviceRecipient, recoveryRecipient)
        if (recipients.isEmpty()) throw NoRecipients()
        return recipients
    }

    /**
     * The current alias's private half - never generates or rotates (R24): just the current
     * key, or a thrown failure. `KeyStore.getKey` on an auth-gated key does *not* itself throw
     * for being locked; that's `UserNotAuthenticatedException`, surfaced only once something
     * (e.g. [EntryKey.open]'s `Cipher.init`) actually tries to use the returned key - see
     * [needsUnlock]. Likewise `KeyPermanentlyInvalidatedException` shows up there, not here
     * (that's what [probeOnce] exists to catch proactively).
     */
    fun privateKey(): PrivateKey {
        val alias = aliasFor(currentVersion())
        return keyStore.getKey(alias, null) as? PrivateKey ?: throw KeyUnavailable(KeyStoreException("no key for alias $alias"))
    }

    /**
     * Current key status. Runs [probeOnce] first, so a key invalidated since the last call is
     * already reflected without the caller having to trigger a read. [lastError] lets a caller
     * fold in what it just saw unwrapping an entry (e.g. an [EntryStore.list]/[EntryStore.openForRead]
     * failure) on top of that, via [keyStatusOf].
     */
    fun status(lastError: Throwable? = null): KeyStatus {
        probeOnce()
        return when {
            prefs.contains(PREF_LOST_VERSION) -> KeyStatus.DeviceKeyLost
            deviceKeyUnavailable -> KeyStatus.DeviceKeyUnavailable
            else -> keyStatusOf(lastError, recoverySet())
        }
    }

    /** Clears the [KeyStatus.DeviceKeyLost] flag once the user has acknowledged it (Task 8). */
    fun dismissKeyLost() {
        prefs.edit().remove(PREF_LOST_VERSION).apply()
    }
}
