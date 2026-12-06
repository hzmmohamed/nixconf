package nixconf.moss.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeTest {
    private val density = 2.75f

    private fun trace(vararg corners: Pair<Float, Float>, steps: Int = 20): List<Pt> =
        corners.toList().zipWithNext().flatMap { (a, b) ->
            (0 until steps).map { i ->
                val t = i / steps.toFloat()
                Pt(a.first + (b.first - a.first) * t, a.second + (b.second - a.second) * t)
            }
        } + Pt(corners.last().first, corners.last().second)

    @Test fun `a straight stroke up is a swipe up, down a swipe down`() {
        assertEquals(Swipe.UP, swipeOf(trace(200f to 1500f, 210f to 900f), density))
        assertEquals(Swipe.DOWN, swipeOf(trace(200f to 600f, 190f to 1200f), density))
    }

    @Test fun `a slightly slanted swipe still counts`() {
        assertEquals(Swipe.UP, swipeOf(trace(300f to 1500f, 450f to 900f), density))
    }

    @Test fun `letters that start vertically are shapes`() {
        // L: down then right. N: up, diagonal down, up.
        assertNull(swipeOf(trace(200f to 600f, 200f to 1000f, 450f to 1000f), density))
        assertNull(swipeOf(trace(200f to 1000f, 200f to 600f, 450f to 1000f, 450f to 600f), density))
        // V: down-right, up-right.
        assertNull(swipeOf(trace(200f to 600f, 300f to 1000f, 400f to 600f), density))
    }

    @Test fun `short or sideways strokes are not swipes`() {
        assertNull(swipeOf(trace(200f to 1000f, 200f to 900f), density)) // 100 px < 56 dp
        assertNull(swipeOf(trace(100f to 1000f, 600f to 900f), density))
    }

    @Test fun `the drawer peeks while a stroke goes straight up and drops when it turns`() {
        val up = trace(200f to 1500f, 200f to 1200f)
        assertEquals(0.5f, drawerPeek(up, 600f), 0.01f)
        val turned = trace(200f to 1500f, 200f to 1200f, 500f to 1400f)
        assertEquals(0f, drawerPeek(turned, 600f), 0f)
        assertEquals(0f, drawerPeek(trace(200f to 600f, 200f to 900f), 600f), 0f)
        assertEquals(1f, drawerPeek(trace(200f to 1500f, 200f to 300f), 600f), 0f)
    }

    @Test fun `brightness follows two fingers over 60 percent of the screen`() {
        assertEquals(0.8f, brightnessAfter(0.5f, -0.18f * 2400f, 2400f), 0.001f)
        assertEquals(1f, brightnessAfter(0.5f, -2400f, 2400f), 0f)
        assertEquals(0f, brightnessAfter(0.5f, 2400f, 2400f), 0f)
    }

    @Test fun `level and raw setting round-trip on a quadratic curve`() {
        assertEquals(255, levelToRaw(1f, 255))
        assertEquals(1, levelToRaw(0f, 255))
        assertEquals(64, levelToRaw(0.5f, 255))
        for (max in listOf(255, 2047, 4095)) {
            for (raw in listOf(1, max / 7, max / 2, max)) {
                assertTrue(kotlin.math.abs(levelToRaw(rawToLevel(raw, max), max) - raw) <= 1)
            }
        }
    }

    @Test fun `the plate says max at the top`() {
        assertEquals("Brightness max", brightnessLabel(1f))
        assertEquals("Brightness 70%", brightnessLabel(0.7f))
    }
}
