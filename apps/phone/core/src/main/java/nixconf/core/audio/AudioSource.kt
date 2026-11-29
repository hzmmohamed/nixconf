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
}
