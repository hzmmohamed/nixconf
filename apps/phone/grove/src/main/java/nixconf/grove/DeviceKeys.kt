package nixconf.grove

import android.app.KeyguardManager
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
// apps/phone/grove/tools/diary_recover.py is the only thing that ever uses it.
//
// R24: privateKey() never generates or rotates - it returns the current alias's key, or
// throws. Rotation happens two other ways: ensureGenerated() (called from publicRecipients()
// and warmUp(), never from status() - round 3 fix #1, see status()'s own doc) creates the
// current version's alias lazily and retries on every call until it succeeds (first use, or no
// secure lock screen yet); probeOnce() runs once per process (also only from publicRecipients()
// and warmUp()) and checks whether the *current* key - if it was ever actually generated - is
// still usable at all (it may be present but KeyPermanentlyInvalidatedException-unusable, which
// ensureGenerated()'s own containsAlias check can't see), persisting a rotation if not.
// warmUp() exists purely so GroveServices (Task 7) can run that work once, off the main thread,
// at app start, rather than status() (read on the main thread, e.g. a UI banner) ever having to.
//
// GroveServices (Task 7) holds the single DeviceKeys for the process; this class assumes that
// (one Keystore, one SharedPreferences file) but the alias/version/probe state is still kept
// process-wide (companion LOCK + probed) in case more than one instance is ever constructed,
// so two instances can't both generate the same alias or both decide to rotate.

private const val PREFS = "diary"
private const val PREF_DEVICE_KEY_VERSION = "deviceKeyVersion"
private const val PREF_GENERATED_VERSION = "deviceKeyGeneratedVersion"
private const val PREF_LOST_VERSION = "deviceKeyLostVersion"
private const val PREF_RECOVERY_PEM = "recoveryPem"
private const val ALIAS_PREFIX = "diary-device-v"
private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val RSA_KEY_SIZE = 3072
private const val USER_AUTH_WINDOW_SECONDS = 300
private const val NO_KEYS_MESSAGE = "Set a screen lock or add a recovery key before recording."

enum class KeyStatus { Ok, NoRecoveryKey, DeviceKeyLost, DeviceKeyUnavailable, NoKeys }

/**
 * The exact copy shown for [s], or null when there's nothing to say. Never mentions entry
 * content - these are process states, not diary data.
 */
fun keyStatusMessage(s: KeyStatus): String? = when (s) {
    KeyStatus.NoRecoveryKey -> "Entries can only be read on this phone. Add a recovery key in Diary settings."
    KeyStatus.DeviceKeyLost -> "This phone's key is gone; entries can be read with your recovery key."
    KeyStatus.DeviceKeyUnavailable -> "Set a screen lock to read entries on this phone. New entries are sealed to your recovery key only."
    KeyStatus.NoKeys -> NO_KEYS_MESSAGE
    KeyStatus.Ok -> null
}

/** Thrown by [DeviceKeys.publicRecipients] (R23) when neither a device key nor a recovery key could back an entry - never silently seals to an empty recipient list. */
class NoRecipients : Exception(NO_KEYS_MESSAGE)

/** What DiaryActivity's Home banner shows: [message] (always non-blank), and whether "Got it" dismisses it. */
data class Banner(val message: String, val showDismiss: Boolean)

/**
 * Pure decision for DiaryActivity's single key-status banner (Task 8 review: previously two
 * separate banners could both say "key is gone", and the dismiss button on one of them didn't
 * actually make it disappear). [status] is [DeviceKeys.status] (cheap, main-thread safe);
 * [causeStatus] is [keyStatusOf] applied to whatever a [nixconf.grove.Listed.cause] the
 * most recent listing surfaced (null if listing hasn't yet surfaced anything, or nothing
 * failed). [dismissed] is whether the user already tapped "Got it" for the current
 * DeviceKeyLost episode (remembered by the caller for the life of the process - see
 * [DeviceKeys.dismissKeyLost], which clears the underlying persisted flag so a *future* loss
 * is reported again; this function doesn't know about persistence, only what it's told).
 *
 * DeviceKeyLost - from either source - always offers "Got it" and wins over every other
 * status, unless already [dismissed] (then no banner at all, even if the cause-derived signal
 * still says Lost: that's exactly the case "Got it" exists to silence). Otherwise, whatever
 * [keyStatusMessage] has to say about [status] (null for [KeyStatus.Ok]: no banner).
 */
fun keyBanner(status: KeyStatus, causeStatus: KeyStatus?, dismissed: Boolean): Banner? {
    val lost = status == KeyStatus.DeviceKeyLost || causeStatus == KeyStatus.DeviceKeyLost
    if (lost) {
        if (dismissed) return null
        return Banner(keyStatusMessage(KeyStatus.DeviceKeyLost)!!, showDismiss = true)
    }
    val message = keyStatusMessage(status) ?: return null
    return Banner(message, showDismiss = false)
}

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

/** What the paused entry's Resume/Stop does about the device key ([keyGate]). */
enum class KeyGate { Run, Prompt, Fail }

/**
 * Pure (KeyStatusTest): [needsKey] false runs at once; else [probe], what [DeviceKeys.probeUse]
 * threw (null: the key works now), decides: locked asks for the unlock, anything else (gone,
 * invalidated) can't be helped by one and is said as a failure.
 */
fun keyGate(needsKey: Boolean, probe: Throwable?): KeyGate = when {
    !needsKey || probe == null -> KeyGate.Run
    needsUnlock(probe) -> KeyGate.Prompt
    else -> KeyGate.Fail
}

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
 * Pure decision for the device key health probe (R24). [versionGenerated] is whether the
 * *current* version's alias was ever actually generated (tracked separately from the version
 * counter itself - see [DeviceKeys] - so a version that's only been recorded as current but
 * never successfully generated, e.g. because there's no secure lock screen yet, doesn't count).
 * [aliasPresent] is whether that alias is still in the Keystore (only meaningful when
 * [versionGenerated] is true; a never-generated version was never there to begin with).
 * [initError] is whatever a `Cipher.init(DECRYPT_MODE, ...)` against it threw.
 *
 * [ProbeOutcome.Rotate] only when [versionGenerated] is true *and* either the alias is now gone
 * or it's permanently invalidated (even buried in [initError]'s cause chain): a key that was
 * never generated isn't "lost", it's just pending - the next [DeviceKeys] call retries
 * generating it, with no lost flag and no version bump (R24 fix: without this,
 * `ensureVersionRecorded()` running ahead of a failed generation made every restart rotate the
 * version again, since v1-recorded-but-never-generated looked exactly like v1-lost).
 * `UserNotAuthenticatedException` (just locked) is [ProbeOutcome.Ok]: the key is fine, it's
 * just waiting for unlock.
 */
fun keyProbeOutcome(versionGenerated: Boolean, aliasPresent: Boolean, initError: Throwable?): ProbeOutcome =
    if (versionGenerated && (!aliasPresent || isKeyPermanentlyInvalidated(initError))) ProbeOutcome.Rotate else ProbeOutcome.Ok

/**
 * Pure decision for [DeviceKeys.status] (round 3 fix: `status()` must be side-effect-free and
 * cheap - no Keystore generation, no probe, no `commit()` - so it's safe to call from the main
 * thread, e.g. a UI banner). [lost] is whether the current device key version is known lost
 * (the persisted flag [probeOnce]/[DeviceKeys.warmUp] sets, or a caller's own observation -
 * e.g. [keyStatusOf] on a read failure - folded in by the caller). [deviceKeyReady] is whether
 * the current version's alias has actually been generated and is still present - a cheap,
 * read-only Keystore check ([KeyStore.containsAlias]), not a generation attempt. [deviceSecure]
 * is `KeyguardManager.isDeviceSecure()`: whether generating a key is even possible right now.
 * [recoverySet] is whether a recovery key is on file.
 *
 * Ordering (round 3 fix #3): when the current key is lost *and* there's no recovery key, the
 * more actionable [KeyStatus.NoKeys] ("set a screen lock or add a recovery key") wins over
 * [KeyStatus.DeviceKeyLost] ("read with your recovery key") - that copy would otherwise point
 * the user at a recovery key that doesn't exist, with no warning that new entries can't be
 * sealed at all. A device key that's merely pending (not ready, but the screen lock is there to
 * generate one) is reported as if it were already ready - [DeviceKeys.publicRecipients] and
 * [DeviceKeys.warmUp] are what actually produce it, on the next call.
 */
fun keyStatusFrom(lost: Boolean, deviceKeyReady: Boolean, deviceSecure: Boolean, recoverySet: Boolean): KeyStatus = when {
    lost && !recoverySet -> KeyStatus.NoKeys
    lost -> KeyStatus.DeviceKeyLost
    deviceKeyReady || deviceSecure -> if (recoverySet) KeyStatus.Ok else KeyStatus.NoRecoveryKey
    recoverySet -> KeyStatus.DeviceKeyUnavailable
    else -> KeyStatus.NoKeys
}

/**
 * Why [RecoveryKey.parsePem] turned a paste down, so the Settings screen can say it in its own
 * fixed words ([reason]); [message] stays the short English text the logs and tests read.
 */
class RecoveryKeyRejected(val reason: Reason, message: String) : IllegalArgumentException(message) {
    enum class Reason { PrivateKey, NotPublicKey, TooSmall }
}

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
            return Result.failure(RecoveryKeyRejected(RecoveryKeyRejected.Reason.PrivateKey, "this is a private key; paste the public one"))
        }
        val match = PUBLIC_KEY_BLOCK.find(text)
            ?: return Result.failure(RecoveryKeyRejected(RecoveryKeyRejected.Reason.NotPublicKey, "not a public key (PEM)"))
        val der = try {
            Base64.getDecoder().decode(match.groupValues[1].filterNot { it.isWhitespace() })
        } catch (e: IllegalArgumentException) {
            return Result.failure(RecoveryKeyRejected(RecoveryKeyRejected.Reason.NotPublicKey, "not a public key (PEM)"))
        }
        val key = try {
            KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
        } catch (e: Exception) {
            return Result.failure(RecoveryKeyRejected(RecoveryKeyRejected.Reason.NotPublicKey, "not a public key (PEM)"))
        }
        val rsa = key as? RSAPublicKey ?: return Result.failure(RecoveryKeyRejected(RecoveryKeyRejected.Reason.NotPublicKey, "not a public key (PEM)"))
        if (rsa.modulus.bitLength() < RSA_KEY_SIZE) {
            return Result.failure(RecoveryKeyRejected(RecoveryKeyRejected.Reason.TooSmall, "needs RSA 3072 or larger"))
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
 * recovery key preference. Thin by design: no UI here (BiometricPrompt is Task 8). GroveServices
 * (Task 7) constructs and holds a single instance for the process; [LOCK]/[probed] are kept
 * process-wide regardless, so that invariant being violated can't cause two instances to both
 * generate the same alias or both decide to rotate.
 */
class DeviceKeys(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    private val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

    companion object {
        /** Guards every alias/version/probe mutation below - process-wide, not per-instance. */
        private val LOCK = Any()

        /** Whether [probeOnce] has already run in this process. Process-wide for the same reason as [LOCK]. */
        @Volatile private var probed = false
    }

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

    /** The version whose alias has actually been generated at least once, or null if none has. */
    private fun generatedVersion(): Int? = if (prefs.contains(PREF_GENERATED_VERSION)) prefs.getInt(PREF_GENERATED_VERSION, -1) else null

    /**
     * Ensures the *current* version's alias exists, generating it if needed. Retried on every
     * call until it succeeds (e.g. the user adds a screen lock later; the very next call picks
     * it up) - there is deliberately no "already failed, don't bother" short-circuit. Records
     * [PREF_GENERATED_VERSION] (via `commit()`) only once [generate] actually returns
     * successfully, never ahead of it - that's what lets [keyProbeOutcome] tell "never
     * generated" from "generated, then lost" (R24 fix). The containsAlias check reuses an
     * existing alias rather than regenerating it - needed so a crash or a race between two
     * calls (or, defensively, two [DeviceKeys] instances - see the class doc) resolving the same
     * alias can't produce two key pairs under one name; that's also why this whole method runs
     * under [LOCK]. The short-circuit also re-checks `containsAlias` (round 3 fix #2) rather
     * than trusting [PREF_GENERATED_VERSION] alone - the alias can vanish mid-process (the same
     * event [probeOnce] exists to catch, but that only runs once per process) without this
     * pref ever being cleared, and a caller blindly trusting it would otherwise NPE on
     * [publicKeyFor] rather than regenerate or fall back.
     */
    private fun ensureGenerated(): Result<Unit> = synchronized(LOCK) {
        if (!prefs.contains(PREF_DEVICE_KEY_VERSION)) {
            prefs.edit().putInt(PREF_DEVICE_KEY_VERSION, 1).commit()
        }
        val version = currentVersion()
        val alias = aliasFor(version)
        if (generatedVersion() == version && keyStore.containsAlias(alias)) return@synchronized Result.success(Unit)
        try {
            if (!keyStore.containsAlias(alias)) generate(alias)
            prefs.edit().putInt(PREF_GENERATED_VERSION, version).commit()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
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
        // when there's no secure lock screen to gate auth on - ensureGenerated()'s caller is
        // what reports that (R23/NoKeys/DeviceKeyUnavailable).
        gen.generateKeyPair()
    }

    /** The device key's public half, re-derived from the Keystore certificate so it never needs auth. */
    private fun publicKeyFor(alias: String): PublicKey {
        val cert = keyStore.getCertificate(alias)
        return KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(cert.publicKey.encoded))
    }

    /**
     * Runs once per process ([probed], process-wide): checks whether the *current* device key
     * is still usable, beyond just "is the alias present" (which [ensureGenerated]'s own path
     * already handles for the "never generated at all" case). `Cipher.init` against it is what
     * actually surfaces `KeyPermanentlyInvalidatedException` - `KeyStore.getKey` alone does
     * not. On [ProbeOutcome.Rotate], persists which version was lost (so [status] can report
     * [KeyStatus.DeviceKeyLost] until [dismissKeyLost]) and moves the current version forward,
     * all via `commit()` so a process that dies right after still leaves a consistent pref,
     * never a dangling in-flight rotation.
     */
    private fun probeOnce() {
        if (probed) return
        synchronized(LOCK) {
            if (probed) return
            probed = true
            val version = currentVersion()
            val versionGenerated = generatedVersion() == version
            val alias = aliasFor(version)
            val aliasPresent = versionGenerated && keyStore.containsAlias(alias)
            val initError = if (aliasPresent) tryInitCipher(alias) else null
            if (keyProbeOutcome(versionGenerated, aliasPresent, initError) == ProbeOutcome.Rotate) {
                prefs.edit().putInt(PREF_LOST_VERSION, version).commit()
                prefs.edit().putInt(PREF_DEVICE_KEY_VERSION, version + 1).commit()
            }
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
     * ([OAEP_SHA256]). Creates the device key on first use (and retries on every call until
     * that succeeds - see [ensureGenerated]); needs no auth to call. Runs [probeOnce] and
     * Keystore generation, so - like [warmUp] - this belongs off the main thread when possible,
     * though capture (the caller) can't avoid needing it synchronously.
     *
     * R23: if the device key can't be made at all (typically: no secure lock screen set), or
     * [publicKeyFor] itself fails (round 3 fix #2: `mapCatching`, not `map` - the alias can
     * vanish between [ensureGenerated] succeeding and this reading its certificate, e.g. a race
     * with another process clearing Keystore state) and a recovery key is set, this falls back
     * to recovery-only recipients instead of propagating - new entries are still sealed, just to
     * the recovery key alone. With neither a device key nor a recovery key, there is nothing to
     * seal to at all: this throws [NoRecipients] rather than ever return an empty list.
     */
    fun publicRecipients(): List<Recipient> {
        probeOnce()
        val deviceRecipient = ensureGenerated().mapCatching {
            val alias = aliasFor(currentVersion())
            Recipient("device:$alias", publicKeyFor(alias), OAEP_DEVICE)
        }.getOrNull()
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
    /**
     * Whether the current key can be used *now*: null if a decrypting `Cipher.init` works,
     * else what it threw (`UserNotAuthenticatedException` while locked: see [needsUnlock]).
     * [privateKey] can't tell, as `getKey` never throws for a locked key. Keystore I/O: off
     * the main thread.
     */
    fun probeUse(): Throwable? = tryInitCipher(aliasFor(currentVersion()))

    fun privateKey(): PrivateKey {
        val alias = aliasFor(currentVersion())
        return keyStore.getKey(alias, null) as? PrivateKey ?: throw KeyUnavailable(KeyStoreException("no key for alias $alias"))
    }

    /**
     * Current key status - side-effect-free and cheap (round 3 fix #1): no Keystore
     * generation, no [probeOnce], no `commit()`, safe to call from the main thread (e.g. a UI
     * banner). Reads only the persisted lost flag, a read-only `containsAlias` check, device
     * security (`KeyguardManager.isDeviceSecure()`) and whether a recovery key is set, and
     * folds them through the pure [keyStatusFrom]. [lastError] lets a caller add what it just
     * saw unwrapping an entry (e.g. an [EntryStore.list]/[EntryStore.openForRead] failure) -
     * if it's a `KeyPermanentlyInvalidatedException`-shaped failure, that counts as "lost" even
     * before [warmUp]'s probe has had a chance to persist it itself.
     *
     * Generation (so this can ever report [KeyStatus.Ok] instead of a pending state) happens
     * in [publicRecipients] and [warmUp], never here.
     */
    fun status(lastError: Throwable? = null): KeyStatus {
        val lost = prefs.contains(PREF_LOST_VERSION) || isKeyPermanentlyInvalidated(lastError)
        val version = currentVersion()
        val deviceKeyReady = generatedVersion() == version && keyStore.containsAlias(aliasFor(version))
        return keyStatusFrom(lost, deviceKeyReady, keyguardManager.isDeviceSecure, recoverySet())
    }

    /**
     * Proactively probes the device key's health and generates it if it's missing - the same
     * work [publicRecipients] does, exposed on its own so a caller (GroveServices, Task 7) can
     * run it once from a background coroutine at app start. RSA-3072 Keystore generation takes
     * real time (seconds) and this also takes [LOCK]; call it off the main thread. Doing this
     * eagerly means [publicRecipients] - on the capture path, which can't choose its thread -
     * usually finds the key already generated and [status] usually finds it already ready.
     * Idempotent and safe to call more than once (e.g. speculatively, on every app start).
     */
    fun warmUp() {
        probeOnce()
        ensureGenerated()
    }

    /** Clears the [KeyStatus.DeviceKeyLost] flag once the user has acknowledged it (Task 8). */
    fun dismissKeyLost() {
        prefs.edit().remove(PREF_LOST_VERSION).apply()
    }
}
