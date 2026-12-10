package nixconf.kbgate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportTest {
    // The shape kbGate.bench returns (desktop qjs numbers, packages/web/gate/fold.ts in kb).
    private val bench = """{"events":25003,"decoded":25003,"objects":4168,"links":4166,"shareableObjects":4167,"jsonChars":5580573,
        "ms":{"split":8.1,"parse":76.4,"addAll":766.5,"project":223.7,"reprojectWarm":193.0,"shareableView":13.8,"toJson":74.7,"decodeBodies":262.1}}"""
    private val vectors = """{"total":3,"passed":2,"results":[{"name":"a","pass":true,"failures":[]},
        {"name":"b","pass":false,"failures":["forward view","reversed shareable"]},{"name":"c","pass":true,"failures":[]}]}"""

    private fun run(peakMb: Double?, vectors: Vectors = parseVectors(this.vectors)): EngineRun {
        val b = parseBench(bench)
        return EngineRun("QuickJS", 40.0, b.events, b.objects, b.links, b.ms, vectors.passed, vectors.total, vectors.failures, peakMb, listOf("PSS"))
    }

    @Test
    fun `a full decode is split, parse and addAll`() {
        assertEquals(8.1 + 76.4 + 766.5, run(100.0).decodeMs, 1e-9)
    }

    @Test
    fun `failed vectors are named with what failed`() {
        assertEquals(listOf("b: forward view, reversed shareable"), parseVectors(vectors).failures)
    }

    @Test
    fun `thresholds judge decode, project, memory and vectors`() {
        val verdicts = rows(run(149.0)).associate { it.label to it.verdict }
        assertEquals(Verdict.PASS, verdicts["full decode (split + parse + addAll)"])
        assertEquals(Verdict.PASS, verdicts["project, cold"])
        assertEquals(Verdict.PASS, verdicts["peak memory"])
        assertEquals(Verdict.FAIL, verdicts["fold vectors (both orders)"])
        assertEquals(Verdict.PASS, verdicts["events folded"])
        assertEquals(Verdict.FAIL, rows(run(151.0)).first { it.label == "peak memory" }.verdict)
    }

    @Test
    fun `memory the app cannot read is not measured, never passed`() {
        assertEquals(Verdict.UNMEASURED, rows(run(null)).first { it.label == "peak memory" }.verdict)
    }

    @Test
    fun `slow phases fail`() {
        val slow = run(100.0).let { it.copy(ms = it.ms + ("addAll" to 3_000.0) + ("project" to 1_000.1)) }
        val verdicts = rows(slow).associate { it.label to it.verdict }
        assertEquals(Verdict.FAIL, verdicts["full decode (split + parse + addAll)"])
        assertEquals(Verdict.FAIL, verdicts["project, cold"])
    }

    @Test
    fun `the report has a table per engine and the notes`() {
        val text = report(listOf("kb gate"), listOf(run(120.0)))
        assertTrue(text.contains("### QuickJS"))
        assertTrue(text.contains("| full decode (split + parse + addAll) | ≤ 3,000 ms | 851 ms | pass |"))
        assertTrue(text.contains("- vector failed: b: forward view, reversed shareable"))
        assertTrue(text.contains("- PSS"))
    }
}
