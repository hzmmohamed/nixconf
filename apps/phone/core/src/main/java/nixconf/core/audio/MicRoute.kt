package nixconf.core.audio

import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Prefers an earbud mic over the phone's own, when one is connected: the first Bluetooth SCO
 * or BLE headset device in [AudioManager.getAvailableCommunicationDevices]. [setCommunicationDevice]
 * may need [AudioManager.MODE_IN_COMMUNICATION] to actually route audio there on some devices -
 * not changed here, that's a bigger behaviour change than this task takes on; [preferEarbuds]
 * only logs (through [log]) which device it picked (type and id, never content - constraints.md) so a device
 * check can tell us whether the pick itself works. Not JVM-testable (real AudioManager only);
 * kept a thin wrapper around the platform call so it is reviewable by inspection.
 */
object MicRoute {
    /** True if an earbud device was found and picked. False (no log) when there is none to prefer - the phone mic is used as normal. */
    fun preferEarbuds(am: AudioManager, log: (String) -> Unit = {}): Boolean {
        val device = am.availableCommunicationDevices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        } ?: return false
        val picked = am.setCommunicationDevice(device)
        log("mic route: ${if (picked) "picked" else "failed to pick"} device type ${device.type} id ${device.id}")
        return picked
    }

    /** Clears whatever [preferEarbuds] set, back to the default route. Always safe to call. */
    fun release(am: AudioManager) {
        am.clearCommunicationDevice()
    }
}
