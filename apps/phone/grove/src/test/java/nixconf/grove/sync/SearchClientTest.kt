package nixconf.grove.sync

import java.io.IOException
import nixconf.grove.DiaryLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** `GET /v1/search` (protocol §6.4): the signed, percent-encoded call and the outcomes the screen sees. */
class SearchClientTest {
    private val brain = FakeBrain()
    private val signer = testSigner()
    private val client = BrainClient(brain, signer, { brain.now })

    private val logged = ArrayList<String>()
    private val sink = DiaryLog.sink

    @Before
    fun pair() {
        DiaryLog.sink = { _, msg -> logged += msg }
        brain.devices[DiarySig.deviceId(signer.publicKeyDer)] = signer.publicKeyDer
    }

    @After
    fun restoreLog() {
        DiaryLog.sink = sink
        assertFalse("the query is never logged", logged.any { "الشقة" in it })
    }

    private fun param(name: String): String? = brain.calls.last().substringAfter('?').split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

    @Test
    fun sends_filters_and_reads_semantic_false() {
        brain.searchAnswer = """{"hits":[],"semantic":false}"""
        val r = client.search("الشقة ", ServerFilters(person = "تيتا"))
        assertFalse(r.semantic)
        assertTrue(brain.calls.last().startsWith("GET /v1/search?q=%D8%A7%D9%84%D8%B4%D9%82%D8%A9%20&limit=50&mode=both&person=%D8%AA"))
    }

    @Test
    fun every_filter_is_encoded_and_empty_ones_left_out() {
        client.search("a+b &c", ServerFilters(from = "2026-12-20", to = "2026-12-28", kind = "spoken", person = "", place = "the Corniche"), "fts", 5)
        assertEquals(
            "GET /v1/search?q=a%2Bb%20%26c&limit=5&mode=fts&from=2026-12-20&to=2026-12-28&kind=spoken&place=the%20Corniche",
            brain.calls.last(),
        )
    }

    @Test
    fun a_long_query_is_cut_at_512_characters() {
        // The brain counts code points and answers 400 past 512; a pair is never split.
        client.search("a".repeat(511) + "🌿" + "tail", ServerFilters())
        assertEquals("a".repeat(511) + "%F0%9F%8C%BF", param("q"))
    }

    @Test
    fun hits_are_read_and_semantic_defaults_to_true() {
        brain.searchAnswer = """{"hits":[{"entry_id":"E","sentence_idx":2,"start_ms":10,"end_ms":20,"text":"نور","score":0.03,"via":"both"}]}"""
        val r = client.search("نور", ServerFilters())
        assertTrue(r.semantic)
        assertEquals(listOf(SearchHit("E", 2, 10, 20, "نور", 0.03, "both")), r.hits)
    }

    private fun outcome() = searchOutcome { client.search("الشقة", ServerFilters()) }

    @Test
    fun an_answer_is_an_outcome() {
        assertEquals(SearchOutcome.Answered(SearchResponse(emptyList())), outcome())
    }

    @Test
    fun unreachable_is_an_outcome_not_a_crash() {
        val down = BrainClient({ throw IOException("unreachable") }, signer, { brain.now })
        assertEquals(SearchOutcome.Unreachable, searchOutcome { down.search("الشقة", ServerFilters()) })
        brain.fail5xx = 1
        assertEquals(SearchOutcome.Unreachable, outcome())
        brain.searchAnswer = "not json"
        assertEquals(SearchOutcome.Unreachable, outcome())
    }

    @Test
    fun a_dropped_device_is_not_paired() {
        brain.devices.clear()
        assertEquals(SearchOutcome.NotPaired, outcome())
        assertEquals(SearchOutcome.NotPaired, searchOutcome { throw BrainError(401, "revoked") })
        assertEquals(SearchOutcome.Unreachable, searchOutcome { throw BrainError(401, "bad_signature") })
    }
}
