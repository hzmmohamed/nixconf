package nixconf.kbgate

import android.content.Context
import android.os.SystemClock
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

// QuickJS's interpreter recurses on the native stack (Effect Schema's decoders nest): one
// thread of its own with a large stack, rather than a pool thread's default.
private val quickJsDispatcher =
    Executors.newSingleThreadExecutor { r -> Thread(null, r, "quickjs", 64L shl 20) }.asCoroutineDispatcher()

private fun since(start: Long) = (SystemClock.elapsedRealtimeNanos() - start) / 1e6

/**
 * kb's fold in QuickJS (quickjs-kt), in this process: fold.js from the APK's assets, the bench
 * over log.ndjson, then the vectors. Memory: this process's PSS, peak over the run (sampled
 * every 50 ms and at each phase), with what the bench built still held when it is read last.
 */
suspend fun runQuickJs(context: Context, progress: (String) -> Unit): EngineRun = withContext(quickJsDispatcher) {
    val assets = context.assets
    progress("QuickJS: reading the bundle")
    val foldJs = assets.open("fold.js").bufferedReader().use { it.readText() }
    val vectorsText = assets.open("vectors.json").bufferedReader().use { it.readText() }
    // Handed over once and dropped here, so the shell's copy does not sit next to the engine's.
    val log = AtomicReference(assets.open("log.ndjson").bufferedReader().use { it.readText() })
    System.gc()

    val sampler = PssSampler()
    sampler.start()
    val start = SystemClock.elapsedRealtimeNanos()
    val js = QuickJs.create(quickJsDispatcher)
    try {
        js.maxStackSize = 32L shl 20
        js.function("gateLog") { log.getAndSet(null) ?: "" }
        js.function("gateVectors") { vectorsText }
        js.function<Any?>("gateMark") {
            sampler.sample()
            null
        }
        progress("QuickJS ${js.version}: loading fold.js")
        js.evaluate<Any?>(foldJs, "fold.js", false)
        val coldStart = since(start)
        progress("QuickJS: folding the log")
        val bench = parseBench(js.evaluate<String>("kbGate.bench(gateLog())", "bench.js", false))
        progress("QuickJS: running the vectors")
        val vectors = parseVectors(js.evaluate<String>("kbGate.vectors(gateVectors())", "vectors.js", false))
        sampler.sample()
        val heldBytes = js.memoryUsage.memoryUsedSize
        js.evaluate<Any?>("kbGate.release()", "release.js", false)
        sampler.stop()
        EngineRun(
            engine = "QuickJS ${js.version} (quickjs-kt 1.1.3, interpreter, in-process)",
            coldStartMs = coldStart,
            events = bench.events,
            objects = bench.objects,
            links = bench.links,
            ms = bench.ms,
            vectorsPassed = vectors.passed,
            vectorsTotal = vectors.total,
            vectorFailures = vectors.failures,
            peakMb = kbToMb(sampler.peakKb),
            memoryNotes = listOf(
                "peak memory = this app process's peak PSS over the run (Debug.getPss every 50 ms and at each fold phase), " +
                    "shell UI included: %.0f MB before the run, %.0f MB peak (+%.0f MB)".format(
                        kbToMb(sampler.baselineKb), kbToMb(sampler.peakKb), kbToMb(sampler.peakKb - sampler.baselineKb),
                    ),
                "QuickJS's own count with the bench's data held: %.0f MB (JS_ComputeMemoryUsage, memory_used_size)".format(heldBytes / 1048576.0),
            ),
        )
    } finally {
        sampler.stop()
        js.close()
    }
}
