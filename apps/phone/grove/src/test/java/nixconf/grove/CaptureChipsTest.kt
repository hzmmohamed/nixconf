package nixconf.grove

import nixconf.grove.ui.CaptureChipsLogic
import nixconf.grove.ui.QuietChip
import nixconf.grove.ui.QuietTap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The capture chips (decision.md "Chips", A): Quiet, Airplane, Wi-Fi under the top line of the
// record, Write and paper screens. What each reads and what a tap on it does, pure.
class CaptureChipsTest {
    private fun chip(
        enabled: Boolean = true,
        granted: Boolean = true,
        userDnd: Boolean = false,
        paused: Boolean = false,
        ruleOn: Boolean = true,
    ) = CaptureChipsLogic.quiet(enabled = enabled, granted = granted, userDnd = userDnd, paused = paused, ruleOn = ruleOn)

    @Test
    fun quiet_on() {
        assertEquals(QuietChip.On, chip())
    }

    @Test
    fun quiet_off_by_the_user() {
        // The chip's own tap, or the rule ended from the DND tile (QuietSessions.observe).
        assertEquals(QuietChip.Off, chip(paused = true))
        assertEquals(QuietChip.Off, chip(paused = true, ruleOn = false))
    }

    @Test
    fun quiet_off_when_the_rule_is_not_on() {
        // Android refused to switch it on, or it isn't reported on yet: off, tap to try.
        assertEquals(QuietChip.Off, chip(ruleOn = false))
    }

    @Test
    fun not_granted_is_not_silenced() {
        assertEquals(QuietChip.NotSilenced, chip(granted = false, ruleOn = false))
    }

    @Test
    fun the_users_own_dnd() {
        assertEquals(QuietChip.YourDnd, chip(userDnd = true, ruleOn = false))
        // The phone is silenced either way: their DND wins over "not silenced".
        assertEquals(QuietChip.YourDnd, chip(userDnd = true, granted = false, ruleOn = false))
    }

    @Test
    fun no_quiet_chip_when_quiet_mode_is_switched_off_in_settings() {
        assertNull(chip(enabled = false))
        assertNull(chip(enabled = false, granted = false))
    }

    @Test
    fun taps() {
        assertEquals(QuietTap.SwitchOff, CaptureChipsLogic.tap(QuietChip.On))
        assertEquals(QuietTap.SwitchOn, CaptureChipsLogic.tap(QuietChip.Off))
        assertEquals(QuietTap.AskAccess, CaptureChipsLogic.tap(QuietChip.NotSilenced))
        // Grove leaves the user's DND alone: nothing to switch.
        assertEquals(QuietTap.None, CaptureChipsLogic.tap(QuietChip.YourDnd))
    }

    @Test
    fun wifi_state_from_settings_without_a_permission() {
        // Settings.Global.WIFI_ON: 0 off, 1 on, 2 on with airplane mode, 3 off for airplane mode.
        assertFalse(CaptureChipsLogic.wifiOn(globalWifiOn = 0, wifiConnected = false))
        assertTrue(CaptureChipsLogic.wifiOn(globalWifiOn = 1, wifiConnected = false))
        assertTrue(CaptureChipsLogic.wifiOn(globalWifiOn = 2, wifiConnected = false))
        assertFalse(CaptureChipsLogic.wifiOn(globalWifiOn = 3, wifiConnected = false))
        // A Wi-Fi network in use is proof enough, whatever the setting reads.
        assertTrue(CaptureChipsLogic.wifiOn(globalWifiOn = null, wifiConnected = true))
        assertFalse(CaptureChipsLogic.wifiOn(globalWifiOn = null, wifiConnected = false))
    }

    @Test
    fun airplane_state() {
        assertTrue(CaptureChipsLogic.airplaneOn(1))
        assertFalse(CaptureChipsLogic.airplaneOn(0))
        assertFalse(CaptureChipsLogic.airplaneOn(null))
    }

    @Test
    fun dnd_access_is_asked_once_before_the_first_capture() {
        assertTrue(CaptureChipsLogic.askAccess(enabled = true, granted = false, asked = false, locked = false))
        // Asked already (either answer): never again; the chip and Settings can still ask.
        assertFalse(CaptureChipsLogic.askAccess(enabled = true, granted = false, asked = true, locked = false))
        assertFalse(CaptureChipsLogic.askAccess(enabled = true, granted = true, asked = false, locked = false))
        assertFalse(CaptureChipsLogic.askAccess(enabled = false, granted = false, asked = false, locked = false))
        // Over the lock screen Android's access page can't open: not this time, and not used up.
        assertFalse(CaptureChipsLogic.askAccess(enabled = true, granted = false, asked = false, locked = true))
    }

    @Test
    fun the_quiet_chip_is_read_only_while_nothing_captures() {
        // The paused record screen: the chip still says "Quiet off", but a tap would do nothing
        // (QuietSessions.setPaused only acts mid-session), so it isn't a button there.
        assertEquals(QuietTap.None, CaptureChipsLogic.tap(QuietChip.Off, capturing = false))
        assertEquals(QuietTap.None, CaptureChipsLogic.tap(QuietChip.On, capturing = false))
        // Asking for access needs no session.
        assertEquals(QuietTap.AskAccess, CaptureChipsLogic.tap(QuietChip.NotSilenced, capturing = false))
        assertEquals(QuietTap.SwitchOn, CaptureChipsLogic.tap(QuietChip.Off, capturing = true))
    }

    @Test
    fun a_read_only_chip_says_what_is_not_what_to_tap() {
        assertFalse(CaptureChipsLogic.actionable(QuietChip.Off, capturing = false))
        assertFalse(CaptureChipsLogic.actionable(QuietChip.YourDnd, capturing = true))
        assertTrue(CaptureChipsLogic.actionable(QuietChip.On, capturing = true))
        assertTrue(CaptureChipsLogic.actionable(QuietChip.NotSilenced, capturing = false))
    }
}
