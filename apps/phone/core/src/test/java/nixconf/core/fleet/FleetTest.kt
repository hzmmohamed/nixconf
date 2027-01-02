package nixconf.core.fleet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetTest {
    private val fixture = """
        {"domain": "tail1a9f7c.ts.net", "sshPort": 7654, "hosts": [
          {"name": "butternut", "tailnetName": "butternut", "roles": ["desktop"], "alwaysOn": true,
           "services": [{"name": "routes", "url": "http://butternut.tail1a9f7c.ts.net:8193/routes"}]},
          {"name": "peacelily", "tailnetName": "peacelily", "roles": ["server"], "alwaysOn": false, "wakeable": true,
           "services": [{"name": "immich", "url": "https://peacelily.tail1a9f7c.ts.net:8444/"}]}
        ]}
    """.trimIndent()

    @Test
    fun parsesGeneratedShape() {
        val fleet = parseFleet(fixture)
        assertTrue(fleet.host("butternut")!!.alwaysOn)
        assertTrue(fleet.host("peacelily")!!.wakeable)
        assertEquals(false, fleet.host("butternut")!!.wakeable)
        assertEquals("https://peacelily.tail1a9f7c.ts.net:8444/", fleet.host("peacelily")!!.service("immich")!!.url)
        assertEquals(7654, fleet.sshPort)
        assertNull(fleet.host("hazel"))
        assertNull(fleet.host("peacelily")!!.service("grafana"))
    }

    @Test
    fun wakeUrlSitsNextToRoutes() {
        assertEquals("http://butternut.tail1a9f7c.ts.net:8193/wake/peacelily", wakeUrl("http://butternut.tail1a9f7c.ts.net:8193/routes", "peacelily"))
        assertNull(wakeUrl("http://butternut.tail1a9f7c.ts.net:7655/battery", "peacelily"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyObject() {
        parseFleet("{}")
    }
}
