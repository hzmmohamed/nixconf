package nixconf.grove

import java.security.KeyPair
import java.security.KeyPairGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Stands in for android.security.keystore.KeyPermanentlyInvalidatedException, which can't be
 * constructed on the JVM test runner (it's a stub class in android.jar and throws "not mocked").
 * [keyStatusOf]/[keyProbeOutcome] match by simple class name, so a fake with the same name
 * exercises the real mapping logic without needing the real class or a device.
 */
private class KeyPermanentlyInvalidatedException(message: String) : Exception(message)

/** Same idea, for android.security.keystore.UserNotAuthenticatedException ([needsUnlock]). */
private class UserNotAuthenticatedException(message: String) : Exception(message)

class KeyStatusTest {
    companion object {
        private lateinit var device: KeyPair

        @BeforeClass
        @JvmStatic
        fun generateKeys() {
            device = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair()
        }
    }

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun messages() {
        assertEquals(
            "Entries can only be read on this phone. Add a recovery key in Diary settings.",
            keyStatusMessage(KeyStatus.NoRecoveryKey),
        )
        assertEquals(
            "This phone's key is gone; entries can be read with your recovery key.",
            keyStatusMessage(KeyStatus.DeviceKeyLost),
        )
        assertEquals(
            "Set a screen lock to read entries on this phone. New entries are sealed to your recovery key only.",
            keyStatusMessage(KeyStatus.DeviceKeyUnavailable),
        )
        assertEquals(
            "Set a screen lock or add a recovery key before recording.",
            keyStatusMessage(KeyStatus.NoKeys),
        )
        assertNull(keyStatusMessage(KeyStatus.Ok))
    }

    /**
     * The brief's scenario, through the real store: EntryStore.list's unwrap fails with the
     * (fake, same-named) Keystore invalidation exception. Real JCA Ciphers won't throw an
     * arbitrary exception type to order, so this overrides EntryStore's internal [EntryStore.unwrapKey]
     * test seam instead - the production path (EntryKey.open catching a real
     * KeyPermanentlyInvalidatedException and wrapping it in KeyUnavailable) is exercised
     * separately by EntryCipherTest; this proves [Listed.cause] carries it all the way out of
     * list() so keyStatusOf can see it.
     */
    @Test
    fun unwrap_failure_reports_key_lost() {
        val store = EntryStore(tmp.root, { listOf(Recipient("device:diary-device-v1", device.public)) }, { 1_795_000_000_000L }, resumeKeys = InMemoryResumeKeys())
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        open.finish(0)

        store.unwrapKey = { _, _, _, _ -> throw KeyUnavailable(KeyPermanentlyInvalidatedException("screen lock removed")) }

        val listed = store.list(device.private)
        assertEquals(1, listed.size)
        assertEquals(KeyStatus.DeviceKeyLost, keyStatusOf(listed[0].cause, recoverySet = true))
        assertEquals(KeyStatus.DeviceKeyLost, keyStatusOf(listed[0].cause, recoverySet = false))
    }

    @Test
    fun no_failure_with_recovery_set_is_ok() {
        assertEquals(KeyStatus.Ok, keyStatusOf(null, recoverySet = true))
    }

    @Test
    fun no_failure_without_recovery_is_reported() {
        assertEquals(KeyStatus.NoRecoveryKey, keyStatusOf(null, recoverySet = false))
    }

    @Test
    fun unrelated_failure_without_recovery_is_still_no_recovery_key() {
        // An ordinary KeyUnavailable (wrong key, not invalidation) with no recovery key set:
        // still reported as NoRecoveryKey, not DeviceKeyLost.
        val t = KeyUnavailable(java.io.IOException("no recipient matches"))
        assertEquals(KeyStatus.NoRecoveryKey, keyStatusOf(t, recoverySet = false))
    }

    // --- keyProbeOutcome: the eager once-per-process device key health check (ruling R24) ---

    @Test
    fun probe_ok_when_alias_present_and_no_error() {
        assertEquals(ProbeOutcome.Ok, keyProbeOutcome(versionGenerated = true, aliasPresent = true, initError = null))
    }

    /** R24 fix round 2: a version recorded as current but never successfully generated (e.g. no secure lock screen yet) is pending, not lost - no rotation, no lostVersion flag. */
    @Test
    fun never_generated_is_not_lost() {
        assertEquals(ProbeOutcome.Ok, keyProbeOutcome(versionGenerated = false, aliasPresent = false, initError = null))
    }

    /** A version that *was* generated, and whose alias is now simply gone from the Keystore: lost. */
    @Test
    fun generated_then_missing_is_lost() {
        assertEquals(ProbeOutcome.Rotate, keyProbeOutcome(versionGenerated = true, aliasPresent = false, initError = null))
    }

    /** A version that was generated, whose alias is still present, but is now permanently invalidated: lost. */
    @Test
    fun kpie_on_generated_is_lost() {
        assertEquals(
            ProbeOutcome.Rotate,
            keyProbeOutcome(versionGenerated = true, aliasPresent = true, initError = KeyPermanentlyInvalidatedException("biometrics reset")),
        )
    }

    @Test
    fun probe_ok_on_user_not_authenticated() {
        // Just locked - not lost. The probe must not mistake "needs unlock" for "key is gone".
        assertEquals(
            ProbeOutcome.Ok,
            keyProbeOutcome(versionGenerated = true, aliasPresent = true, initError = UserNotAuthenticatedException("locked")),
        )
    }

    @Test
    fun probe_rotates_on_invalidated_buried_in_cause_chain() {
        val wrapped = RuntimeException("Cipher.init failed", KeyPermanentlyInvalidatedException("inner"))
        assertEquals(ProbeOutcome.Rotate, keyProbeOutcome(versionGenerated = true, aliasPresent = true, initError = wrapped))
    }

    // --- needsUnlock: "ask for unlock" vs. any other failure ---

    @Test
    fun needs_unlock_true_for_user_not_authenticated() {
        assertEquals(true, needsUnlock(KeyUnavailable(UserNotAuthenticatedException("locked"))))
    }

    @Test
    fun needs_unlock_false_for_key_permanently_invalidated() {
        assertEquals(false, needsUnlock(KeyUnavailable(KeyPermanentlyInvalidatedException("gone"))))
    }

    @Test
    fun needs_unlock_false_for_null() {
        assertEquals(false, needsUnlock(null))
    }

    // --- keyStatusFrom: the pure, side-effect-free decision behind status() (round 3 fix #1) ---

    /** Round 3 fix #3 (ordering): lost + no recovery key - NoKeys wins, not DeviceKeyLost. */
    @Test
    fun lost_and_no_recovery_is_no_keys() {
        assertEquals(
            KeyStatus.NoKeys,
            keyStatusFrom(lost = true, deviceKeyReady = false, deviceSecure = false, recoverySet = false),
        )
    }

    /** Round 3 fix #3 (ordering): lost + a recovery key on file - DeviceKeyLost, there's something to point at. */
    @Test
    fun lost_and_recovery_set_is_device_key_lost() {
        assertEquals(
            KeyStatus.DeviceKeyLost,
            keyStatusFrom(lost = true, deviceKeyReady = false, deviceSecure = true, recoverySet = true),
        )
    }

    @Test
    fun ready_and_recovery_set_is_ok() {
        assertEquals(
            KeyStatus.Ok,
            keyStatusFrom(lost = false, deviceKeyReady = true, deviceSecure = true, recoverySet = true),
        )
    }

    @Test
    fun ready_and_no_recovery_is_no_recovery_key() {
        assertEquals(
            KeyStatus.NoRecoveryKey,
            keyStatusFrom(lost = false, deviceKeyReady = true, deviceSecure = true, recoverySet = false),
        )
    }

    /** No secure lock screen, device key not ready, but a recovery key is set: new entries still seal (to the recovery key alone). */
    @Test
    fun insecure_and_not_ready_with_recovery_is_device_key_unavailable() {
        assertEquals(
            KeyStatus.DeviceKeyUnavailable,
            keyStatusFrom(lost = false, deviceKeyReady = false, deviceSecure = false, recoverySet = true),
        )
    }

    /** No secure lock screen, device key not ready, no recovery key: nothing to seal to at all. */
    @Test
    fun insecure_and_not_ready_without_recovery_is_no_keys() {
        assertEquals(
            KeyStatus.NoKeys,
            keyStatusFrom(lost = false, deviceKeyReady = false, deviceSecure = false, recoverySet = false),
        )
    }

    /** Device key not yet generated, but the screen lock is there to generate one on the next publicRecipients()/warmUp() call: reported optimistically, not as a problem. */
    @Test
    fun secure_but_not_yet_generated_is_ok_pending() {
        assertEquals(
            KeyStatus.Ok,
            keyStatusFrom(lost = false, deviceKeyReady = false, deviceSecure = true, recoverySet = true),
        )
    }

    @Test
    fun secure_but_not_yet_generated_without_recovery_is_no_recovery_key() {
        assertEquals(
            KeyStatus.NoRecoveryKey,
            keyStatusFrom(lost = false, deviceKeyReady = false, deviceSecure = true, recoverySet = false),
        )
    }

    // keyBanner (Task 8 review): DiaryActivity's single key-status banner.

    @Test
    fun banner_lost_from_status_offers_dismiss() {
        val banner = keyBanner(KeyStatus.DeviceKeyLost, causeStatus = null, dismissed = false)
        assertEquals(keyStatusMessage(KeyStatus.DeviceKeyLost), banner?.message)
        assertEquals(true, banner?.showDismiss)
    }

    @Test
    fun banner_lost_from_cause_alone_also_offers_dismiss() {
        // status() itself hasn't caught up yet (e.g. warmUp()'s probe hasn't run), but a
        // listing just surfaced a KeyPermanentlyInvalidatedException-shaped failure.
        val banner = keyBanner(KeyStatus.Ok, causeStatus = KeyStatus.DeviceKeyLost, dismissed = false)
        assertEquals(keyStatusMessage(KeyStatus.DeviceKeyLost), banner?.message)
        assertEquals(true, banner?.showDismiss)
    }

    @Test
    fun banner_dismissed_lost_is_silent_even_if_cause_still_says_lost() {
        // The exact bug this function fixes: "Got it" must actually make the banner disappear.
        assertNull(keyBanner(KeyStatus.DeviceKeyLost, causeStatus = KeyStatus.DeviceKeyLost, dismissed = true))
    }

    @Test
    fun banner_non_lost_status_never_offers_dismiss() {
        val banner = keyBanner(KeyStatus.NoRecoveryKey, causeStatus = null, dismissed = false)
        assertEquals(keyStatusMessage(KeyStatus.NoRecoveryKey), banner?.message)
        assertEquals(false, banner?.showDismiss)
    }

    @Test
    fun banner_ok_and_no_cause_is_null() {
        assertNull(keyBanner(KeyStatus.Ok, causeStatus = null, dismissed = false))
    }

    @Test
    fun banner_dismissed_does_not_suppress_an_unrelated_status() {
        // Dismissing a past DeviceKeyLost episode must not swallow a *different* banner later.
        val banner = keyBanner(KeyStatus.NoRecoveryKey, causeStatus = null, dismissed = true)
        assertEquals(keyStatusMessage(KeyStatus.NoRecoveryKey), banner?.message)
    }

    // --- keyGate: run, ask for the unlock, or say it failed (the paused entry's Resume/Stop) ---

    @Test
    fun key_gate_runs_prompts_or_fails() {
        // Not needed (paused here): run at once.
        assertEquals(KeyGate.Run, keyGate(needsKey = false, probe = UserNotAuthenticatedException("locked")))
        // The probe's Cipher.init worked: the unlock window is open.
        assertEquals(KeyGate.Run, keyGate(needsKey = true, probe = null))
        // Locked (getKey alone never says so; Cipher.init does): ask for the unlock.
        assertEquals(KeyGate.Prompt, keyGate(needsKey = true, probe = UserNotAuthenticatedException("locked")))
        assertEquals(KeyGate.Prompt, keyGate(needsKey = true, probe = KeyUnavailable(UserNotAuthenticatedException("locked"))))
        // Anything else (key gone, invalidated): an unlock can't help, say it failed.
        assertEquals(KeyGate.Fail, keyGate(needsKey = true, probe = KeyPermanentlyInvalidatedException("gone")))
        assertEquals(KeyGate.Fail, keyGate(needsKey = true, probe = IllegalStateException("no key")))
    }
}
