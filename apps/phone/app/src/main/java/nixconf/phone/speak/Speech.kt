package nixconf.phone.speak

import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** One Speak, measured: the acceptance numbers (first audio ≤ 2 s, RTF < 1). */
@Serializable
data class SpeechStats(
    /** From the request to the first sample handed to the player (model load included). */
    val firstAudioMs: Long,
    /** Model load within that (0 when it was already loaded). */
    val loadMs: Long,
    /** Synthesis time over audio length, for the whole text: below 1, playback never waits. */
    val rtf: Double,
    val audioSec: Double,
    val chunks: Int,
)

/**
 * Speaks [chunks]: [synth] makes each chunk's samples one ahead of [play],
 * so the next chunk is ready while the current one plays (no gaps while RTF
 * < 1). [play] returns once its samples are queued (AudioTrack's blocking
 * write) and should check for cancellation as it goes; synthesis stops at
 * the next chunk boundary.
 * [startedMs] is when the user asked, for the first-audio latency.
 */
suspend fun speakChunks(
    chunks: List<String>,
    sampleRate: Int,
    startedMs: Long,
    loadMs: Long,
    synth: (String) -> FloatArray,
    play: suspend (FloatArray) -> Unit,
    clock: () -> Long = System::currentTimeMillis,
    synthDispatcher: CoroutineDispatcher = Dispatchers.Default,
    playDispatcher: CoroutineDispatcher = Dispatchers.IO,
): SpeechStats = coroutineScope {
    // Capacity 1: one chunk waits ready while the current one plays.
    val ready = Channel<FloatArray>(capacity = 1)
    var synthMs = 0L
    launch(synthDispatcher) {
        try {
            for (chunk in chunks) {
                val t0 = clock()
                val samples = synth(chunk)
                synthMs += clock() - t0
                ready.send(samples)
            }
        } finally {
            ready.close()
        }
    }
    var first = -1L
    var samples = 0L
    var played = 0
    withContext(playDispatcher) {
        for (s in ready) {
            // A ready chunk is received without suspending, so without a cancellation check.
            ensureActive()
            if (first < 0) first = clock() - startedMs
            play(s)
            samples += s.size
            played++
        }
    }
    val audioSec = samples.toDouble() / sampleRate
    SpeechStats(
        firstAudioMs = first.coerceAtLeast(0),
        loadMs = loadMs,
        rtf = if (audioSec > 0) synthMs / 1000.0 / audioSec else 0.0,
        audioSec = audioSec,
        chunks = played,
    )
}

/** Float samples in [-1, 1] as 16-bit little-endian PCM (the system engine's format). */
fun toPcm16(samples: FloatArray): ByteArray {
    val out = ByteArray(samples.size * 2)
    for (i in samples.indices) {
        val v = (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt()
        out[2 * i] = (v and 0xff).toByte()
        out[2 * i + 1] = (v shr 8 and 0xff).toByte()
    }
    return out
}
