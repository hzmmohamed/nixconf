package nixconf.grove

import java.util.Locale

// The arithmetic behind OpusPlayer's seek, skip, speed and position, kept apart from
// MediaCodec/AudioTrack so it runs in JVM tests.

/**
 * How long one Opus packet plays, read from its TOC byte (RFC 6716 §3.1) instead of assumed:
 * the platform encoder picks its own frame size (MediaCodecOpusEncoder's `frameMs` is not
 * passed to it), so a packet is not known to be 20 ms.
 */
object OpusToc {
    const val RATE = 48_000

    // Frame sizes in 48 kHz samples: SILK-only configs 0-11, hybrid 12-15, CELT-only 16-31.
    private val SILK = intArrayOf(480, 960, 1920, 2880)
    private val HYBRID = intArrayOf(480, 960)
    private val CELT = intArrayOf(120, 240, 480, 960)

    /** The packet's length in 48 kHz samples; 0 for an empty or malformed one. */
    fun samples(packet: ByteArray): Int {
        if (packet.isEmpty()) return 0
        val toc = packet[0].toInt() and 0xFF
        val config = toc ushr 3
        val frame = when {
            config < 12 -> SILK[config and 3]
            config < 16 -> HYBRID[config and 1]
            else -> CELT[config and 3]
        }
        val frames = when (toc and 3) {
            0 -> 1
            1, 2 -> 2
            else -> if (packet.size < 2) return 0 else packet[1].toInt() and 0x3F
        }
        return frame * frames
    }

    /** [samples] in µs. */
    fun durationUs(packet: ByteArray): Long = samples(packet) * 1_000_000L / RATE
}

/** Where playback restarts after a seek, and what is heard from there. */
object Seek {
    /** Opus decodes cleanly this long after a restart (RFC 7845 §4.6): decode it, play nothing. */
    const val PREROLL_US = 80_000L

    /** The player's −10 s / +10 s. */
    const val SKIP_MS = 10_000L

    /** PCM16 mono at 16 kHz. */
    const val PCM_BYTES_PER_MS = 32L

    /** What to do with one packet when playback restarts at a position. */
    enum class Phase { Skip, Preroll, Play }

    /**
     * [targetMs] within the recording; [durationMs] 0 means the length isn't known (an
     * interrupted entry), so only the start bounds it.
     */
    fun clamp(targetMs: Long, durationMs: Long): Long =
        if (durationMs > 0) targetMs.coerceIn(0, durationMs) else targetMs.coerceAtLeast(0)

    /** [positionMs] moved by [deltaMs] (±[SKIP_MS]), within the recording. */
    fun skip(positionMs: Long, deltaMs: Long, durationMs: Long): Long = clamp(positionMs + deltaMs, durationMs)

    /**
     * For a packet ending at [endUs] when playback restarts at [targetUs]: skipped before the
     * pre-roll, decoded but silent within it, played from the one holding the target on.
     */
    fun phase(endUs: Long, targetUs: Long): Phase = when {
        endUs <= targetUs - PREROLL_US -> Phase.Skip
        endUs <= targetUs -> Phase.Preroll
        else -> Phase.Play
    }

    /**
     * For a PCM frame of [size] bytes starting at byte [frameStart] when playback restarts at
     * byte [targetByte]: the offset in the frame to play from, or null when the whole frame
     * comes before it. Always on a sample boundary.
     */
    fun pcmFrom(frameStart: Long, size: Int, targetByte: Long): Int? {
        val from = (targetByte - frameStart).coerceAtLeast(0)
        if (from >= size) return null
        return (from - from % 2).toInt()
    }

    /** The byte a restart at [ms] begins at. */
    fun pcmByte(ms: Long): Long = ms * PCM_BYTES_PER_MS

    /** What is being heard: [startMs] (where this run began) plus what the track has played. */
    fun positionMs(startMs: Long, framesPlayed: Long, sampleRate: Int): Long = startMs + framesPlayed * 1000 / sampleRate
}

/** The player's speed button: 1× → 1.5× → 2× → 1×. */
object Speed {
    val STEPS = listOf(1f, 1.5f, 2f)

    fun next(current: Float): Float = STEPS[(STEPS.indexOf(current) + 1).mod(STEPS.size)]

    /** "1×", "1.5×". */
    fun label(speed: Float): String =
        if (speed % 1f == 0f) "%d×".format(Locale.ROOT, speed.toInt()) else "%s×".format(Locale.ROOT, speed.toString())
}
