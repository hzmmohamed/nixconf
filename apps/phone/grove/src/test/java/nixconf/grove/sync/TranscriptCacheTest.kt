package nixconf.grove.sync

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.security.KeyPairGenerator
import nixconf.grove.EntryKey
import nixconf.grove.FrameReader
import nixconf.grove.OAEP_SHA256
import nixconf.grove.ROLE_META
import nixconf.grove.ROLE_TRANSCRIPT
import nixconf.grove.Recipient
import nixconf.grove.readHeader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** transcript.pdy (protocol §6.2): sealed to the phone's own recipients, role 3, read back with the device key. */
class TranscriptCacheTest {
    private lateinit var root: File
    private val device = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()
    private val recovery = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()
    private val id = "01M7Q5CQG00VKP61JMHXG1PGJ8"
    private val json = """{"entry_id":"$id","run_id":"R","model_id":"m","created_at":1,"duration_ms":4000,"language":"ar","sentences":[
        {"index":0,"start_ms":0,"end_ms":1500,"text":"Synthetic one.","words":[{"start_ms":0,"end_ms":400,"text":"Synthetic","prob":0.9}]},
        {"index":1,"start_ms":2500,"end_ms":4000,"text":"نغمة تجريبية","language":"ar","language_prob":0.93,"confidence":0.81}]}""".toByteArray()

    @Before
    fun setUp() {
        root = Files.createTempDirectory("transcripts").toFile()
        File(root, id).mkdirs()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun cache() = TranscriptCache(
        root,
        { listOf(Recipient("device:diary-device-v1", device.public, OAEP_SHA256), Recipient("recovery:x", recovery.public, OAEP_SHA256)) },
        OAEP_SHA256,
    )

    @Test
    fun round_trip_sealed_to_device_and_recovery() {
        val c = cache()
        assertNull(c.read(id, device.private))
        c.write(id, json)
        assertTrue(c.has(id))
        val t = c.read(id, device.private)!!
        assertEquals(listOf(0L, 2500L), t.sentences.map { it.startMs })
        assertEquals("نغمة تجريبية", t.sentences[1].text)
        assertEquals("ar", t.language)

        val file = File(root, "$id/transcript.pdy")
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("Synthetic"))
        FileInputStream(file).use { input ->
            val header = readHeader(input)
            assertEquals(setOf("device:diary-device-v1", "recovery:x"), header.recipients.keys)
            val reader = FrameReader(input, EntryKey.open(header, recovery.private, "recovery:"), ROLE_TRANSCRIPT)
            assertTrue(reader.hasNext())
            assertEquals(String(json), String(reader.next()))
            assertFalse("exactly one frame", reader.hasNext())
        }
        // The role is bound in: the same bytes don't open as meta.
        FileInputStream(file).use { input ->
            val header = readHeader(input)
            assertFalse(FrameReader(input, EntryKey.open(header, recovery.private, "recovery:"), ROLE_META).hasNext())
        }
        c.delete(id)
        assertFalse(c.has(id))
    }

    @Test(expected = IOException::class)
    fun another_entrys_transcript_is_refused() {
        cache().write("01M7Q5CQG00VKP61JMHXG1PGJ9".also { File(root, it).mkdirs() }, json)
    }

    @Test
    fun the_playing_sentence_follows_the_position() {
        val s = parseTranscript(json).sentences
        assertEquals(-1, playingSentence(emptyList(), 100))
        assertEquals(0, playingSentence(s, 0))
        assertEquals(0, playingSentence(s, 1499))
        assertEquals(0, playingSentence(s, 2000)) // held through the pause
        assertEquals(1, playingSentence(s, 2500))
        assertEquals(1, playingSentence(s, 99_000))
        val late = s.map { it.copy(startMs = it.startMs + 300) }
        assertEquals(-1, playingSentence(late, 100))
    }
}
