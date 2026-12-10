package nixconf.kbgate

import android.os.Debug
import kotlin.concurrent.thread

/**
 * This process's proportional set size (Debug.getPss, /proc/self/smaps_rollup), sampled every
 * [periodMs] on a thread of its own and on every [sample] call (the fold's phase boundaries),
 * keeping the peak. It counts everything the process maps: Java heap, native heap (QuickJS's),
 * code. A WebView's renderer is another (sandboxed) process and is not in it.
 */
class PssSampler(private val periodMs: Long = 50) {
    @Volatile private var running = false
    private var worker: Thread? = null
    var baselineKb = 0L
        private set
    var peakKb = 0L
        private set

    @Synchronized
    fun sample(): Long {
        val pss = Debug.getPss()
        if (pss > peakKb) peakKb = pss
        return pss
    }

    fun start() {
        baselineKb = Debug.getPss()
        peakKb = baselineKb
        running = true
        worker = thread(name = "pss-sampler", isDaemon = true) {
            while (running) {
                sample()
                Thread.sleep(periodMs)
            }
        }
    }

    fun stop() {
        running = false
        worker?.join(1_000)
        sample()
    }
}

fun kbToMb(kb: Long): Double = kb / 1024.0
