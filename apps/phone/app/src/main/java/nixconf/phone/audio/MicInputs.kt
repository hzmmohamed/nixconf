package nixconf.phone.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The microphones connected now, kept current as headsets come and go (one
 * per kind and name: phones list their builtin mics twice, front and back).
 */
class MicInputs(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val mutableInputs = MutableStateFlow(read())
    val inputs: StateFlow<List<MicInput>> = mutableInputs.asStateFlow()

    init {
        audio.registerAudioDeviceCallback(
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
                    mutableInputs.value = read()
                }

                override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
                    mutableInputs.value = read()
                }
            },
            Handler(Looper.getMainLooper()),
        )
    }

    /** The phone's own mic, to pin a recording to ([MicMode.PHONE]). */
    fun builtin(): AudioDeviceInfo? =
        audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

    private fun read(): List<MicInput> =
        audio.getDevices(AudioManager.GET_DEVICES_INPUTS).mapNotNull(::micInput).distinctBy { it.kind to it.name }

    companion object {
        /** A device as the chip shows it; null for inputs that are not a mic (telephony, FM, echo reference…). */
        fun micInput(device: AudioDeviceInfo): MicInput? {
            val kind = when (device.type) {
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> MicKind.PHONE
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> MicKind.BLUETOOTH
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> MicKind.WIRED
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> MicKind.USB
                else -> return null
            }
            return MicInput(device.id, kind, device.productName?.toString()?.trim().orEmpty())
        }
    }
}
