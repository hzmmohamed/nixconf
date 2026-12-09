package nixconf.moss.data

import java.io.IOException
import nixconf.moss.model.NtfyEvent
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NtfyStreamTest {
    private val server = MockWebServer().apply { start() }

    @After
    fun stop() = server.shutdown()

    @Test
    fun readsEveryEventAndAsksSince() {
        server.enqueue(
            MockResponse().setBody(
                """{"id":"o","time":10,"event":"open","topic":"agents"}
                  |{"id":"k","time":55,"event":"keepalive","topic":"agents"}
                  |junk
                  |{"id":"m","time":60,"event":"message","topic":"agents","title":"Claude done - kb","tags":["robot","maple"],"message":"Finished on maple"}
                  |""".trimMargin(),
            ),
        )
        val got = mutableListOf<NtfyEvent>()
        readNtfy(ntfyClient(), server.url("/agents").toString(), "1234") { got += it }
        assertEquals("/agents/json?since=1234", server.takeRequest().path)
        assertEquals(listOf(NtfyEvent.Open(10), NtfyEvent.Keepalive(55)), got.take(2))
        assertEquals("m", (got[2] as NtfyEvent.Message).id)
        assertEquals(3, got.size)
    }

    @Test
    fun serverErrorThrows() {
        server.enqueue(MockResponse().setResponseCode(502))
        val failed = runCatching { readNtfy(ntfyClient(), server.url("/agents/").toString(), "10m") {} }.exceptionOrNull()
        assertTrue(failed is IOException)
        assertEquals("/agents/json?since=10m", server.takeRequest().path)
    }
}
