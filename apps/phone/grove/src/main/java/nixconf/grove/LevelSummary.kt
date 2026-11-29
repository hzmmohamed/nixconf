package nixconf.grove

import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A whole recording's loudness, gathered while it is recorded, for the Entry screen's
 * waveform ([Entry.levels]). One bucket holds the loudest level [add] saw in it; there are at
 * most [MAX_BUCKETS], and when they fill up neighbours merge and each bucket covers twice the
 * time, so an hour costs as little as a minute. [bars] spreads the buckets over a fixed count.
 * Plain code: JVM tests.
 */
class LevelSummary(private var bucketSamples: Int = START_BUCKET_SAMPLES) {
    private val buckets = ArrayList<Float>()

    // Samples already in the last bucket.
    private var filled = 0

    /** [level] (0..1) for the next [samples] samples. */
    fun add(level: Float, samples: Int) {
        val v = level.coerceIn(0f, 1f)
        var left = samples
        while (left > 0) {
            if (buckets.isEmpty() || filled >= bucketSamples) {
                buckets += v
                filled = 0
            } else {
                buckets[buckets.lastIndex] = maxOf(buckets.last(), v)
            }
            val take = minOf(left, bucketSamples - filled)
            filled += take
            left -= take
        }
        if (buckets.size > MAX_BUCKETS) merge()
    }

    // Pairs become one bucket of twice the length; an odd last bucket stays as it is (and
    // so is now half full at most).
    private fun merge() {
        val wasEven = buckets.size % 2 == 0
        val merged = ArrayList<Float>(buckets.size / 2 + 1)
        for (i in buckets.indices step 2) merged += if (i + 1 < buckets.size) maxOf(buckets[i], buckets[i + 1]) else buckets[i]
        if (wasEven) filled += bucketSamples
        bucketSamples *= 2
        buckets.clear()
        buckets.addAll(merged)
    }

    /** At most [count] bars, 0..100, evenly over the whole recording; fewer for a short one. */
    fun bars(count: Int = ENTRY_BARS): List<Int> = fit(buckets, count).map { (it * 100).roundToInt() }

    companion object {
        /** 100 ms at 16 kHz. */
        const val START_BUCKET_SAMPLES = 1600
        const val MAX_BUCKETS = 512

        /** Bars stored in an entry: twice what the Entry screen draws, so it can pick. */
        const val ENTRY_BARS = 96

        /**
         * [levels] squeezed to at most [count] bars, each the loudest of the ones it covers;
         * as they are when there are no more than [count].
         */
        fun fit(levels: List<Float>, count: Int): List<Float> {
            if (count <= 0) return emptyList()
            if (levels.size <= count) return levels.toList()
            return List(count) { i ->
                val from = i * levels.size / count
                val to = maxOf(from + 1, (i + 1) * levels.size / count)
                (from until to).maxOf { levels[it] }
            }
        }

        /** RMS of [n] samples as 0..1, scaled so normal speech fills most of a bar (as the recorder's own level). */
        fun rms(samples: ShortArray, n: Int): Float {
            if (n <= 0) return 0f
            var sum = 0.0
            for (i in 0 until n) sum += samples[i].toDouble() * samples[i]
            return (sqrt(sum / n) / 32768 * 6).toFloat().coerceIn(0f, 1f)
        }
    }
}
