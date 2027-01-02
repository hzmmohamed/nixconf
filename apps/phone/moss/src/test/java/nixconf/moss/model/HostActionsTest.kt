package nixconf.moss.model

import nixconf.core.fleet.Fleet
import nixconf.core.fleet.FleetHost
import nixconf.core.fleet.FleetService
import org.junit.Assert.assertEquals
import org.junit.Test

class HostActionsTest {
    private val d = "tail1a9f7c.ts.net"
    private val fleet = Fleet(
        d, 7654,
        listOf(
            FleetHost("butternut", "butternut", services = listOf(FleetService("routes", "http://butternut.$d:8193/routes"))),
            FleetHost("peacelily", "peacelily", wakeable = true, services = listOf(FleetService("t3", "https://peacelily.$d/"), FleetService("immich", "https://peacelily.$d:8444/"))),
            FleetHost("phone", "wildflower", roles = listOf("phone")),
        ),
    )

    @Test
    fun sshThenItsPages() {
        val a = hostActions(fleet, "peacelily")
        assertEquals(listOf("ssh peacelily", "T3 Code", "Photos (Immich)"), a.map { it.label })
        assertEquals(CommandSpec.Termux(listOf("ssh", "-p", "7654", "peacelily"), "ssh peacelily"), a.first().spec)
    }

    @Test
    fun machineEndpointsAreNotPages() {
        assertEquals(
            listOf("ssh butternut", "Caffeine on butternut, 1 h", "Caffeine off on butternut", "Server mode on butternut: toggle", "Play/pause on butternut"),
            hostActions(fleet, "butternut").map { it.label },
        )
    }

    @Test
    fun wakeFirstOnlyWhenAsleepAndWakeable() {
        val a = hostActions(fleet, "peacelily", asleep = true)
        assertEquals(listOf("wake peacelily", "ssh peacelily", "T3 Code", "Photos (Immich)"), a.map { it.label })
        assertEquals(CommandSpec.Wake("peacelily", "http://butternut.$d:8193/wake/peacelily"), a.first().spec)
        assertEquals("ssh butternut", hostActions(fleet, "butternut", asleep = true).first().label) // no mac
    }

    @Test
    fun thePhoneHasNone() {
        assertEquals(emptyList<CommandEntry>(), hostActions(fleet, "phone"))
    }
}
