package nixconf.kbgate

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// The gate's thresholds (K2 revision §7, K2d step 1), at 25,000 events: a re-projection
// within 1 s, a full decode within 3 s, 150 MB peak. Pure: unit-tested on the JVM.
object Thresholds {
    const val EVENTS = 25_000
    const val DECODE_MS = 3_000.0
    const val PROJECT_MS = 1_000.0
    const val PEAK_MB = 150.0
}

enum class Verdict(val mark: String) { PASS("pass"), FAIL("FAIL"), UNMEASURED("not measured") }

/** One engine's run of kb's fold over the log, as `kbGate.bench` and `kbGate.vectors` returned it. */
data class EngineRun(
    val engine: String,
    /** From creating the engine (the first WebView of the process, or QuickJs.create) to fold.js loaded. */
    val coldStartMs: Double,
    val events: Int,
    val objects: Int,
    val links: Int,
    /** Phase → milliseconds: split, parse, addAll, project, reprojectWarm, shareableView, toJson, decodeBodies. */
    val ms: Map<String, Double>,
    val vectorsPassed: Int,
    val vectorsTotal: Int,
    val vectorFailures: List<String>,
    /** The memory the gate is judged on, in MB; null when the app cannot read it (the WebView's renderer). */
    val peakMb: Double?,
    /** How memory was measured, and anything else read, in words. */
    val memoryNotes: List<String>,
) {
    /** A full decode: the text split into lines, each parsed, every body decoded and indexed (State.addAll). */
    val decodeMs: Double get() = (ms["split"] ?: 0.0) + (ms["parse"] ?: 0.0) + (ms["addAll"] ?: 0.0)
    val projectMs: Double get() = ms["project"] ?: Double.NaN
}

data class Row(val label: String, val threshold: String, val value: String, val verdict: Verdict?)

private fun at(value: Double, limit: Double) = if (value <= limit) Verdict.PASS else Verdict.FAIL

private fun ms(value: Double?) = if (value == null || value.isNaN()) "–" else "%,.0f ms".format(value)

/** The rows the screen and the copied report show, judged where a threshold applies. */
fun rows(run: EngineRun): List<Row> = listOf(
    Row("full decode (split + parse + addAll)", "≤ 3,000 ms", ms(run.decodeMs), at(run.decodeMs, Thresholds.DECODE_MS)),
    Row("project, cold", "≤ 1,000 ms", ms(run.projectMs), at(run.projectMs, Thresholds.PROJECT_MS)),
    Row("re-project, warm (best of 3)", "", ms(run.ms["reprojectWarm"]), null),
    Row(
        "peak memory",
        "≤ 150 MB",
        run.peakMb?.let { "%,.0f MB".format(it) } ?: "–",
        run.peakMb?.let { at(it, Thresholds.PEAK_MB) } ?: Verdict.UNMEASURED,
    ),
    Row(
        "fold vectors (both orders)",
        "all",
        "${run.vectorsPassed}/${run.vectorsTotal}",
        if (run.vectorsTotal > 0 && run.vectorsPassed == run.vectorsTotal) Verdict.PASS else Verdict.FAIL,
    ),
    Row("events folded", "≥ 25,000", "%,d".format(run.events), if (run.events >= Thresholds.EVENTS) Verdict.PASS else Verdict.FAIL),
    Row("cold start to fold.js loaded", "", ms(run.coldStartMs), null),
    Row("  parse", "", ms(run.ms["parse"]), null),
    Row("  addAll (decode + index)", "", ms(run.ms["addAll"]), null),
    Row("  shareableView", "", ms(run.ms["shareableView"]), null),
    Row("  view to JSON text", "", ms(run.ms["toJson"]), null),
    Row("  decode bodies alone, warm", "", ms(run.ms["decodeBodies"]), null),
)

private val json = Json { ignoreUnknownKeys = true }

/** What `kbGate.bench` returned. */
data class Bench(val events: Int, val objects: Int, val links: Int, val ms: Map<String, Double>)

fun parseBench(text: String): Bench {
    val o = json.parseToJsonElement(text).jsonObject
    return Bench(
        events = o.getValue("events").jsonPrimitive.int,
        objects = o.getValue("objects").jsonPrimitive.int,
        links = o.getValue("links").jsonPrimitive.int,
        ms = o.getValue("ms").jsonObject.mapValues { it.value.jsonPrimitive.double },
    )
}

/** What `kbGate.vectors` returned: passed, total, and each failure as "name: what". */
data class Vectors(val passed: Int, val total: Int, val failures: List<String>)

fun parseVectors(text: String): Vectors {
    val o = json.parseToJsonElement(text).jsonObject
    val failures = o.getValue("results").jsonArray.map { it.jsonObject }
        .filterNot { it.getValue("pass").jsonPrimitive.boolean }
        .map { r -> "${r.getValue("name").jsonPrimitive.content}: ${r.getValue("failures").jsonArray.joinToString { it.jsonPrimitive.content }}" }
    return Vectors(o.getValue("passed").jsonPrimitive.int, o.getValue("total").jsonPrimitive.int, failures)
}

fun parseObject(text: String): JsonObject = json.parseToJsonElement(text).jsonObject

/** The text the Copy button puts on the clipboard: a Markdown table per engine, then the notes. */
fun report(header: List<String>, runs: List<EngineRun>): String = buildString {
    header.forEach { appendLine(it) }
    for (run in runs) {
        appendLine()
        appendLine("### ${run.engine}")
        appendLine("| | threshold | value | verdict |")
        appendLine("|---|---|---|---|")
        for (r in rows(run)) appendLine("| ${r.label.trim()} | ${r.threshold} | ${r.value} | ${r.verdict?.mark ?: ""} |")
        run.vectorFailures.forEach { appendLine("- vector failed: $it") }
        run.memoryNotes.forEach { appendLine("- $it") }
    }
}
