package nixconf.moss.model

import nixconf.core.fleet.Fleet
import nixconf.core.fleet.FleetHost
import nixconf.core.fleet.FleetService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommandsTest {
    private val d = "tail1a9f7c.ts.net"
    private fun fleet(grafana: Boolean = true) = Fleet(
        domain = d, sshPort = 7654,
        hosts = listOf(
            FleetHost("butternut", "butternut", alwaysOn = true),
            FleetHost("maple", "maple", alwaysOn = true),
            FleetHost(
                "peacelily", "peacelily",
                services = listOfNotNull(
                    FleetService("t3", "https://peacelily.$d/"),
                    FleetService("immich", "https://peacelily.$d:8444/"),
                    FleetService("librechat", "http://peacelily.$d:3080/"),
                    FleetService("grafana", "http://peacelily.$d:3000/").takeIf { grafana },
                ),
            ),
        ),
    )

    private fun byAlias(f: Fleet = fleet()) = commands(f).associateBy { it.alias }

    @Test
    fun sshUsesTheFleetPortAndHost() {
        val c = byAlias()["ssh b"]!!
        assertEquals(CommandSpec.Termux(listOf("ssh", "-p", "7654", "butternut"), "ssh butternut"), c.spec)
        assertEquals("ssh butternut", c.label)
        assertEquals(listOf("ssh b", "ssh m", "ssh p"), commands(fleet()).map { it.alias }.filter { it.startsWith("ssh") })
    }

    @Test
    fun linksComeFromTheFleet() {
        val c = byAlias()
        assertEquals(CommandSpec.Url("https://peacelily.$d/"), c["t3"]!!.spec)
        assertEquals(CommandSpec.Url("https://peacelily.$d:8444/"), c["photos"]!!.spec)
        assertEquals(CommandSpec.Url("http://peacelily.$d:3080/"), c["chat"]!!.spec)
    }

    @Test
    fun missingServiceGivesNoCommand() {
        assertNull(byAlias(fleet(grafana = false))["graf"])
    }

    @Test
    fun fixedCommands() {
        val c = byAlias()
        assertEquals(CommandSpec.Shortcut("nixconf.grove", "record"), c["d"]!!.spec)
        assertEquals(CommandSpec.App("com.kunzisoft.keepass.free"), c["kp"]!!.spec)
        assertEquals(CommandSpec.ShareText("org.kde.kdeconnect_tp"), c["ph"]!!.spec)
        assertEquals(CommandSpec.App("org.kde.kdeconnect_tp"), c["play"]!!.spec)
    }

    @Test
    fun aliasesUnique() {
        val aliases = commands(fleet()).map { it.alias }
        assertEquals(aliases.distinct(), aliases)
    }
}
