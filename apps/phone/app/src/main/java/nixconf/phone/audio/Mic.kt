package nixconf.phone.audio

/**
 * The keyboard's microphone chip. [AUTO]: whatever Android routes to (a
 * connected headset's mic wins). [PHONE]: the phone's own mic, even with a
 * headset connected (it is in another room, or out of reach).
 */
enum class MicMode {
    AUTO,
    PHONE,
    ;

    fun next(): MicMode = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(name: String?): MicMode = entries.firstOrNull { it.name == name } ?: AUTO
    }
}

enum class MicKind { PHONE, BLUETOOTH, WIRED, USB }

/** An input device: [id] is AudioDeviceInfo.id, [name] its product name (a headset's "Galaxy Buds"). */
data class MicInput(val id: Int, val kind: MicKind, val name: String)

/**
 * What Auto is expected to record from, before a recording says what Android
 * picked (AudioRecord.routedDevice): a headset (Bluetooth, then wired, then
 * USB), else the phone; null with no input at all.
 */
fun autoPick(inputs: List<MicInput>): MicInput? =
    listOf(MicKind.BLUETOOTH, MicKind.WIRED, MicKind.USB, MicKind.PHONE)
        .firstNotNullOfOrNull { kind -> inputs.firstOrNull { it.kind == kind } }
