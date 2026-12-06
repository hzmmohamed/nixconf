package nixconf.moss.model

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureTest {
    private val density = 2.75f

    /** A polyline through [corners], densely sampled, like a finger's trace. */
    private fun trace(vararg corners: Pair<Float, Float>, steps: Int = 20): List<Pt> =
        corners.toList().zipWithNext().flatMap { (a, b) ->
            (0 until steps).map { i ->
                val t = i / steps.toFloat()
                Pt(a.first + (b.first - a.first) * t, a.second + (b.second - a.second) * t)
            }
        } + Pt(corners.last().first, corners.last().second)

    private fun jitter(s: List<Pt>, seed: Int, amount: Float = 0.04f): List<Pt> {
        val r = Random(seed)
        val w = s.maxOf { it.x } - s.minOf { it.x }
        val h = s.maxOf { it.y } - s.minOf { it.y }
        val k = amount * maxOf(w, h)
        return s.map { Pt(it.x + (r.nextFloat() - 0.5f) * 2 * k, it.y + (r.nextFloat() - 0.5f) * 2 * k) }
    }

    // One-stroke letters, screen coordinates (y down), ~300 px tall.
    private val y = trace(0f to 0f, 100f to 150f, 200f to 0f, 100f to 150f, 100f to 300f)
    private val s = trace(200f to 0f, 0f to 0f, 0f to 150f, 200f to 150f, 200f to 300f, 0f to 300f)
    private val g = trace(200f to 0f, 0f to 0f, 0f to 300f, 200f to 300f, 200f to 150f, 100f to 150f)
    private val m = trace(0f to 300f, 0f to 0f, 100f to 150f, 200f to 0f, 200f to 300f)
    private val n = trace(0f to 300f, 0f to 0f, 200f to 300f, 200f to 0f)
    private val z = trace(0f to 0f, 200f to 0f, 0f to 300f, 200f to 300f)

    private fun templates(vararg named: Pair<String, List<Pt>>) =
        named.flatMap { (name, pts) -> listOf(Template(name, jitter(pts, 1)), Template(name, jitter(pts, 2))) }

    @Test
    fun recognisesY() {
        val r = Recognizer(templates("Y" to y, "S" to s, "G" to g, "M" to m))
        assertEquals("Y", r.recognise(jitter(y, 7), density)?.name)
        assertEquals("S", r.recognise(jitter(s, 8), density)?.name)
        assertEquals("M", r.recognise(jitter(m, 9), density)?.name)
    }

    @Test
    fun noRotationInvarianceNversusZ() {
        val r = Recognizer(templates("N" to n, "Z" to z))
        assertEquals("N", r.recognise(jitter(n, 3), density)?.name)
        assertEquals("Z", r.recognise(jitter(z, 4), density)?.name)
    }

    @Test
    fun scaleDoesNotMatter() {
        val r = Recognizer(templates("Y" to y, "S" to s))
        assertEquals("Y", r.recognise(y.map { Pt(it.x * 0.5f + 40, it.y * 0.5f + 90) }, density)?.name)
    }

    @Test
    fun shortStrokeIsATap() {
        assertFalse(isStroke(trace(0f to 0f, 30f to 0f), density))
        assertTrue(isStroke(trace(0f to 0f, 200f to 0f), density))
        assertNull(Recognizer(templates("Y" to y)).recognise(trace(0f to 0f, 30f to 0f), density))
    }

    @Test
    fun scribbleMatchesNothing() {
        val r = Random(42)
        val scribble = (0 until 80).map { Pt(r.nextFloat() * 300, r.nextFloat() * 300) }
        assertNull(Recognizer(templates("Y" to y, "S" to s, "M" to m)).recognise(scribble, density))
    }

    @Test
    fun normaliseGives64Points() {
        assertEquals(64, normalise(y).size)
    }
}
