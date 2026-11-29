package nixconf.phone.lab

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HubStatsTest {
    private val server = MockWebServer().apply { start() }
    private val lab = server.url("/").toString().trimEnd('/')
    private val client = HubStatsClient(OkHttpClient())

    @After
    fun shutdown() = server.shutdown()

    @Test
    fun parses_the_contract() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"drafts": {"total": 120, "by_origin": {"phone": 80, "deskhost": 40}, "by_tier": {"personal": 90, "work": 30}},
                   "last_received_ms": {"phone": 1795000000000, "deskhost": null},
                   "suspects": 17, "cards": 5, "fixed_week": 3, "streak_days": 2, "game_path": "/play", "new_key": [1]}""",
            ),
        )
        assertEquals(HubStats(fromPhone = 80, total = 120, suspects = 17, cards = 5, gameUrl = "$lab/play"), client.fetch("$lab/"))
        assertEquals("/api/stats", server.takeRequest().path)
    }

    @Test
    fun missing_keys_are_absent() {
        assertEquals(HubStats(null, null, null, null, "http://hub/"), HubStats.parse("http://hub", "{}"))
        assertEquals(
            HubStats(null, 4, 1, null, "http://hub/"),
            HubStats.parse("http://hub", """{"drafts": {"total": 4}, "suspects": 1, "cards": "many", "game_path": "elsewhere"}"""),
        )
    }

    @Test
    fun not_json_is_null() {
        assertNull(HubStats.parse("http://hub", "<html>not found</html>"))
        assertNull(HubStats.parse("http://hub", "[1, 2]"))
    }

    @Test
    fun a_404_is_null() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(client.fetch(lab))
    }

    @Test
    fun an_unreachable_hub_is_null() = runBlocking {
        server.shutdown()
        assertNull(client.fetch(lab))
    }
}
