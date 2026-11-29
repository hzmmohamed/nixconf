package nixconf.grove

// The record screen's rolling waveform (Record B Tape): one bar per [LevelHistory.BUCKET_MS],
// the loudest level the recorder reported in that time, the newest at the end. Plain code so
// the window is a JVM test.
object LevelHistory {
    /** Bars across the 328 dp waveform. */
    const val BARS = 44

    /** The newest bars, drawn in ink; older ones fade to hairline. */
    const val INK_BARS = 14

    /** One bar per this many ms: 44 bars hold the last 6.6 s. */
    const val BUCKET_MS = 150L

    /** A silent window: flat 3 dp bars, the "listening" line before any sound. */
    val empty: List<Float> = List(BARS) { 0f }

    /** [history] with [level] (0..1) added at the end and the oldest bar dropped. */
    fun push(history: List<Float>, level: Float): List<Float> = (history + level.coerceIn(0f, 1f)).takeLast(BARS)
}
