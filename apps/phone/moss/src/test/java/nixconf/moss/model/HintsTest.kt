package nixconf.moss.model

import nixconf.core.fleet.BatteryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HintsTest {
    private fun keys(s: Snapshot) = hints(s, Fx.fleet).map { it.key }

    @Test
    fun allFineShowsOnlyTodaysData() {
        val h = hints(Fx.snap(), Fx.fleet)
        assertEquals(listOf(Hint(HintKey.DATA, null, "2.4G today", Tone.MUTED)), h)
    }

    @Test
    fun busyFixtureInDisplayOrder() {
        val s = Fx.snap(routes = Fx.routes(route = "relay", waiting = 2), battery = BatteryState(false, 64))
        val h = hints(s, Fx.fleet)
        assertEquals(listOf(HintKey.DATA, HintKey.ROUTE, HintKey.BATTERY, HintKey.AGENTS), h.map { it.key })
        assertEquals(listOf(Tone.MUTED, Tone.WARNING, Tone.ERROR, Tone.WARNING), h.map { it.tone })
        assertEquals(Hint(HintKey.ROUTE, "butternut", " relay", Tone.WARNING), h[1])
        assertEquals(Hint(HintKey.BATTERY, "butternut", " on battery 64%", Tone.ERROR), h[2])
        assertEquals(Hint(HintKey.AGENTS, "T3", " 2 waiting", Tone.WARNING), h[3])
    }

    @Test
    fun internetRouteSaysNet() {
        val h = hints(Fx.snap(routes = Fx.routes(route = "internet")), Fx.fleet)
        assertEquals(" net", h.single { it.key == HintKey.ROUTE }.text)
    }

    @Test
    fun lanAndIdleShowNoRoute() {
        assertTrue(HintKey.ROUTE !in keys(Fx.snap(routes = Fx.routes(route = "lan"))))
        assertTrue(HintKey.ROUTE !in keys(Fx.snap(routes = Fx.routes(route = "idle"))))
    }

    @Test
    fun tailnetOffIsAnError() {
        val h = hints(Fx.snap(vpnUp = false), Fx.fleet)
        assertEquals(Hint(HintKey.TAILNET, null, "tailnet off", Tone.ERROR), h.single { it.key == HintKey.TAILNET })
    }

    @Test
    fun staleRoutesDropTheirHintsButNotTailnet() {
        val s = Fx.snap(routes = Fx.routes(route = "relay", waiting = 3, server = true), routesAge = 11 * 60_000L, vpnUp = false)
        assertEquals(listOf(HintKey.TAILNET), keys(s))
    }

    @Test
    fun tenMinutesIsStillFresh() {
        assertTrue(HintKey.DATA in keys(Fx.snap(routesAge = 600_000L)))
    }

    @Test
    fun unreachableButternutRaisesNothing() {
        assertEquals(emptyList<HintKey>(), keys(Fx.snap(routes = null, battery = null)))
    }

    @Test
    fun alwaysOnHostMissingIsDown() {
        val h = hints(Fx.snap(routes = Fx.routes(peers = listOf("peacelily"))), Fx.fleet)
        assertEquals(Hint(HintKey.DOWN, "maple", " down", Tone.WARNING), h.single { it.key == HintKey.DOWN })
    }

    @Test
    fun hostsOffByDesignRaiseNothing() {
        assertTrue(HintKey.DOWN !in keys(Fx.snap(routes = Fx.routes(peers = listOf("maple")))))
    }

    @Test
    fun overPaceWarnsOnData() {
        assertEquals(Tone.WARNING, hints(Fx.snap(routes = Fx.routes(verdict = "over_pace")), Fx.fleet).first().tone)
        assertEquals(Tone.WARNING, hints(Fx.snap(routes = Fx.routes(verdict = "used_up")), Fx.fleet).first().tone)
    }

    @Test
    fun noFigureNoDataHint() {
        assertTrue(HintKey.DATA !in keys(Fx.snap(routes = Fx.routes(gb = null))))
    }

    @Test
    fun syncAndServerMode() {
        val h = hints(Fx.snap(routes = Fx.routes(server = true), sync = true), Fx.fleet)
        assertEquals(Hint(HintKey.SYNC, null, "sync behind", Tone.WARNING), h.single { it.key == HintKey.SYNC })
        assertEquals(Hint(HintKey.SERVER, null, "server mode", Tone.MUTED), h.single { it.key == HintKey.SERVER })
    }

    @Test
    fun dataFormatsOneDecimal() {
        assertEquals("12.0G today", hints(Fx.snap(routes = Fx.routes(gb = 12.0)), Fx.fleet).first().text)
    }

    @Test
    fun t3SummaryLine() {
        val h = { w: Int, k: Int -> hints(Fx.snap(routes = Fx.routes(waiting = w, working = k)), Fx.fleet).singleOrNull { it.key == HintKey.AGENTS } }
        assertEquals(Hint(HintKey.AGENTS, "T3", " 3 working", Tone.MUTED), h(0, 3))
        assertEquals(Hint(HintKey.AGENTS, "T3", " 3 working · 1 waiting", Tone.WARNING), h(1, 3))
        assertEquals(null, h(0, 0))
    }
}
