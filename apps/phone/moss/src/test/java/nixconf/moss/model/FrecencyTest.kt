package nixconf.moss.model

import org.junit.Assert.assertEquals
import org.junit.Test

class FrecencyTest {
    private val day = 86_400_000L

    @Test
    fun halvesEverySevenDays() {
        var now = 0L
        val f = Frecency { now }
        f.record("app:a")
        assertEquals(1.0, f.scores()["app:a"]!!, 1e-9)
        now = 7 * day
        assertEquals(0.5, f.scores()["app:a"]!!, 1e-9)
        f.record("app:a")
        assertEquals(1.5, f.scores()["app:a"]!!, 1e-9)
    }

    @Test
    fun roundTripsThroughJson() {
        var now = 3 * day
        val f = Frecency { now }
        f.record("app:a")
        f.record("cmd:ssh b")
        val g = Frecency { now }.apply { fromJson(f.toJson()) }
        assertEquals(f.scores(), g.scores())
        g.fromJson("garbage")
        assertEquals(emptyMap<String, Double>(), g.scores())
    }
}
