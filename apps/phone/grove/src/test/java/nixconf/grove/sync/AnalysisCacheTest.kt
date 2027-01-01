package nixconf.grove.sync

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.security.KeyPairGenerator
import nixconf.grove.EntryKey
import nixconf.grove.FrameReader
import nixconf.grove.OAEP_SHA256
import nixconf.grove.ROLE_ANALYSIS
import nixconf.grove.ROLE_TRANSCRIPT
import nixconf.grove.Recipient
import nixconf.grove.readHeader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** analysis.pdy (protocol §6.3): sealed to the phone's own recipients, role 5, read back with the device key. */
class AnalysisCacheTest {
    private lateinit var root: File
    private val device = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()
    private val recovery = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()
    private val id = "01M7Q5CQG00VKP61JMHXG1PGJ8"
    private val json = """{"run_id":"01KC","model_id":"diary:9b@x.gguf:1","source_etag":"\"01KB.42\"",
        "mood_guess":{"scale":2,"words":["tired"]},
        "mentions":[{"kind":"place","name":"وادي دجلة","sentence_idx":0,"want_to_return":null},
                    {"kind":"person","name":"Omar","sentence_idx":1}]}""".toByteArray()

    @Before
    fun setUp() {
        root = Files.createTempDirectory("analyses").toFile()
        File(root, id).mkdirs()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun cache() = AnalysisCache(
        root,
        { listOf(Recipient("device:diary-device-v1", device.public, OAEP_SHA256), Recipient("recovery:x", recovery.public, OAEP_SHA256)) },
        OAEP_SHA256,
    )

    @Test
    fun round_trip_sealed_role_5() {
        val c = cache()
        assertNull(c.read(id, device.private))
        assertFalse(c.has(id))
        c.write(id, json)
        assertTrue(c.has(id))
        val a = c.read(id, device.private)!!
        assertEquals("01KC", a.runId)
        assertEquals("diary:9b@x.gguf:1", a.modelId)
        assertEquals("\"01KB.42\"", a.sourceEtag)
        assertEquals(MoodGuess(2, listOf("tired")), a.moodGuess)
        assertEquals(listOf("وادي دجلة", "Omar"), a.mentions.map { it.name })
        assertEquals(listOf("place", "person"), a.mentions.map { it.kind })
        assertEquals(listOf(0, 1), a.mentions.map { it.sentenceIdx })

        val file = File(root, "$id/analysis.pdy")
        assertFalse(String(file.readBytes(), Charsets.UTF_8).contains("Omar"))
        FileInputStream(file).use { input ->
            val header = readHeader(input)
            assertEquals(setOf("device:diary-device-v1", "recovery:x"), header.recipients.keys)
            val reader = FrameReader(input, EntryKey.open(header, recovery.private, "recovery:"), ROLE_ANALYSIS)
            assertTrue(reader.hasNext())
            assertEquals(String(json), String(reader.next()))
            assertFalse("exactly one frame", reader.hasNext())
        }
        // The role is bound in: the same bytes don't open as a transcript.
        FileInputStream(file).use { input ->
            val header = readHeader(input)
            assertFalse(FrameReader(input, EntryKey.open(header, recovery.private, "recovery:"), ROLE_TRANSCRIPT).hasNext())
        }
        c.delete(id)
        assertFalse(c.has(id))
    }

    @Test
    fun null_mood_guess_and_no_mentions() {
        cache().write(id, """{"run_id":"R","model_id":"m","source_etag":"\"R.1\"","mood_guess":null,"mentions":[]}""".toByteArray())
        val a = cache().read(id, device.private)!!
        assertNull(a.moodGuess)
        assertTrue(a.mentions.isEmpty())
    }

    @Test(expected = IOException::class)
    fun no_entry_dir_throws() {
        cache().write("01M7Q5CQG00VKP61JMHXG1PGJ9", json)
    }

    @Test
    fun malformed_json_is_not_written() {
        assertThrows(IllegalArgumentException::class.java) { cache().write(id, "{".toByteArray()) }
        assertFalse(cache().has(id))
        assertEquals(emptyList<String>(), File(root, id).list()!!.toList())
    }
}
