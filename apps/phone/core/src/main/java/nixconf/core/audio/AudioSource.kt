package nixconf.core.audio

import kotlinx.coroutines.flow.StateFlow

/**
 * The microphone. Every read goes to [start]'s writer, then to tap (if any);
 * stop() returns once the last samples went to both.
 */
interface AudioSource {
    fun start(out: PcmSink, tap: ((ShortArray, Int) -> Unit)? = null)
    fun stop()
    val level: StateFlow<Float>

    /**
     * Called (at most once per [start], from any thread, never from inside [stop]) when the
     * source lost the microphone to another app, while recording: the input was silenced, or
     * a read failed. The caller releases it with [stop]. Optional: sources that can't tell,
     * and callers that don't care (Pollen's dictation), leave it.
     */
    var onLost: (() -> Unit)?
        get() = null
        set(_) {}
}
