package nixconf.core.fleet

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

// Fixtures only: made-up figures, never a real /routes answer.
class RoutesTest {
    private val body = """
        {"host": "butternut",
         "peers": [{"name": "hazel", "route": "lan", "addr": "192.168.100.8", "relay": "fra"},
                   {"name": "21081111RG", "route": "internet", "addr": "41.2.3.4", "relay": "fra"}],
         "you": {"name": "21081111RG", "route": "internet", "addr": "41.2.3.4", "relay": "fra", "gb_today": 0.9,
                 "verdict": "over_pace"},
         "waiting": 2, "working": 3, "server_mode": false}
    """.trimIndent()

    private lateinit var server: MockWebServer

    @Before
    fun start() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun stop() = server.shutdown()

    @Test
    fun parseRoutesPicksYou() {
        assertEquals(Route("internet", 0.9), parseRoutes(body))
    }

    @Test
    fun parseRoutesWithoutYouOrGarbage() {
        assertNull(parseRoutes("""{"host": "butternut", "peers": [], "you": null}"""))
        assertNull(parseRoutes("not json"))
        assertEquals(Route("lan", null), parseRoutes("""{"you": {"route": "lan"}}"""))
    }

    @Test
    fun parseRoutesAnswerReadsTheExtras() {
        val a = parseRoutesAnswer(body)!!
        assertEquals("butternut", a.host)
        assertEquals(listOf(Peer("hazel", "lan"), Peer("21081111RG", "internet")), a.peers)
        assertEquals(Route("internet", 0.9), a.you)
        assertEquals("over_pace", a.verdict)
        assertEquals(2, a.waiting)
        assertEquals(3, a.working)
        assertEquals(false, a.serverMode)
    }

    @Test
    fun parseRoutesAnswerMissingExtrasAreNull() {
        val a = parseRoutesAnswer("""{"host": "butternut", "peers": [], "you": null}""")!!
        assertNull(a.you)
        assertNull(a.verdict)
        assertNull(a.waiting)
        assertNull(a.working)
        assertNull(a.serverMode)
        assertNull(a.waitingSince)
        assertNull(parseRoutesAnswer("[]"))
    }

    @Test
    fun parseRoutesAnswerReadsTheOldestWait() {
        assertEquals(1700000000L, parseRoutesAnswer("""{"host": "b", "peers": [], "waiting": 1, "waiting_since": 1700000000}""")!!.waitingSince)
        assertNull(parseRoutesAnswer("""{"host": "b", "peers": [], "waiting_since": "soon"}""")!!.waitingSince)
        assertNull(parseRoutesAnswer("""{"host": "b", "peers": [], "waiting_since": 0}""")!!.waitingSince)
    }

    @Test
    fun parseBatteryShape() {
        // battery-alert.py serve(): snapshot() + host + shutdown
        val s = """{"pct": 64, "minutes": 95, "on_battery": true, "host": "butternut", "shutdown": 5}"""
        assertEquals(BatteryState(onAc = false, percent = 64), parseBattery(s))
        assertEquals(BatteryState(onAc = true, percent = 100), parseBattery("""{"pct": 100, "on_battery": false}"""))
        assertNull(parseBattery("{}"))
        assertNull(parseBattery("nope"))
    }

    @Test
    fun clientsGiveNullOnServerError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))
        val http = OkHttpClient()
        assertNull(RouteClient(http, server.url("/routes").toString(), timeoutSeconds = 3).fetchAnswer())
        assertNull(BatteryClient(http, server.url("/battery").toString(), timeoutSeconds = 3).fetch())
    }

    @Test
    fun clientsGiveNullWhenSlow() = runBlocking {
        server.enqueue(MockResponse().setBody(body).setHeadersDelay(4, TimeUnit.SECONDS))
        assertNull(RouteClient(OkHttpClient(), server.url("/routes").toString(), timeoutSeconds = 1).fetchAnswer())
    }

    @Test
    fun clientsParseGoodAnswers() = runBlocking {
        server.enqueue(MockResponse().setBody(body))
        server.enqueue(MockResponse().setBody("""{"pct": 64, "on_battery": true}"""))
        val http = OkHttpClient()
        assertEquals(2, RouteClient(http, server.url("/routes").toString()).fetchAnswer()!!.waiting)
        assertEquals(BatteryState(false, 64), BatteryClient(http, server.url("/battery").toString()).fetch())
    }
}
