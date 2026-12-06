package nixconf.moss.model

import nixconf.core.fleet.BatteryState
import org.junit.Assert.assertEquals
import org.junit.Test

class DevicesTest {
    private fun row(s: Snapshot, name: String) = devices(s, Fx.fleet).single { it.name == name }

    @Test
    fun registryOrderEveryHost() {
        assertEquals(listOf("butternut", "fern", "hazel", "maple", "peacelily", "phone"), devices(Fx.snap(), Fx.fleet).map { it.name })
    }

    @Test
    fun offByDesignSleepsInGardenWords() {
        assertEquals(listOf("dormant" to null), row(Fx.snap(), "fern").states)
        assertEquals(listOf("asleep" to null), row(Fx.snap(routes = Fx.routes(peers = listOf("maple"))), "peacelily").states)
    }

    @Test
    fun upIsEvergreenOrAwakeButFaultsStayLiteral() {
        assertEquals(listOf("evergreen" to Tone.MUTED), row(Fx.snap(), "maple").states)
        assertEquals(listOf("down" to Tone.WARNING), row(Fx.snap(routes = Fx.routes(peers = listOf("peacelily"))), "maple").states)
    }

    @Test
    fun waitingAgeInTheSheet() {
        val since = Fx.NOW / 1000 - 40 * 60
        val s = Fx.snap(routes = Fx.routes(waiting = 1).copy(waitingSince = since))
        assertEquals("1 waiting 40m" to Tone.WARNING, row(s, "butternut").states.last())
    }

    @Test
    fun peacelilyModelsCold() {
        assertEquals(listOf("awake" to Tone.MUTED, "models cold" to null), row(Fx.snap(models = false), "peacelily").states)
    }

    @Test
    fun butternutStates() {
        val s = Fx.snap(routes = Fx.routes(route = "relay", waiting = 2, working = 1), battery = BatteryState(false, 64))
        assertEquals(
            listOf("relay" to Tone.WARNING, "on battery 64%" to Tone.ERROR, "1 working" to Tone.MUTED, "2 waiting" to Tone.WARNING),
            row(s, "butternut").states,
        )
        assertEquals(listOf("LAN" to Tone.MUTED, "on AC" to Tone.MUTED), row(Fx.snap(), "butternut").states)
    }

    @Test
    fun alwaysOnMissingIsDown() {
        assertEquals(listOf("down" to Tone.WARNING), row(Fx.snap(routes = Fx.routes(peers = listOf())), "maple").states)
    }

    @Test
    fun unknownWhenButternutUnreachable() {
        assertEquals(listOf("unknown" to null), row(Fx.snap(routes = null), "maple").states)
        assertEquals(listOf("unknown" to null), row(Fx.snap(routes = null, battery = null), "butternut").states)
    }

    @Test
    fun thisPhone() {
        assertEquals(listOf("tailnet on" to Tone.MUTED, "2.4G today" to Tone.MUTED), row(Fx.snap(), "phone").states)
        assertEquals(listOf("tailnet off" to Tone.ERROR), row(Fx.snap(vpnUp = false, routes = null), "phone").states)
    }
}
