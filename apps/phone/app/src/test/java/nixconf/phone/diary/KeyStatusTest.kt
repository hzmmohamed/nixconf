package nixconf.phone.diary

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
        val store = EntryStore(tmp.root, { listOf(Recipient("device:diary-device-v1", device.public)) }, { 1_795_000_000_000L })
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
        assertEquals(ProbeOutcome.Ok, keyProbeOutcome(aliasPresent = true, initError = null))
    }

    @Test
    fun probe_rotates_when_alias_missing() {
        // The alias was recorded as current but is simply gone from the Keystore.
        assertEquals(ProbeOutcome.Rotate, keyProbeOutcome(aliasPresent = false, initError = null))
    }

    @Test
    fun probe_rotates_on_permanently_invalidated() {
        assertEquals(
            ProbeOutcome.Rotate,
            keyProbeOutcome(aliasPresent = true, initError = KeyPermanentlyInvalidatedException("biometrics reset")),
        )
    }

    @Test
    fun probe_ok_on_user_not_authenticated() {
        // Just locked - not lost. The probe must not mistake "needs unlock" for "key is gone".
        assertEquals(
            ProbeOutcome.Ok,
            keyProbeOutcome(aliasPresent = true, initError = UserNotAuthenticatedException("locked")),
        )
    }

    @Test
    fun probe_rotates_on_invalidated_buried_in_cause_chain() {
        val wrapped = RuntimeException("Cipher.init failed", KeyPermanentlyInvalidatedException("inner"))
        assertEquals(ProbeOutcome.Rotate, keyProbeOutcome(aliasPresent = true, initError = wrapped))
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
}
