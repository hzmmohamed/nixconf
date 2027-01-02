package nixconf.grove

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.security.KeyPairGenerator
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Name folding (the brain's textfold.fold) and names.pdy, the sealed keep/drop book (role 6). */
class NamesTest {
    private lateinit var root: File
    private val device = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()

    @Before
    fun setUp() {
        root = Files.createTempDirectory("names").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private val file get() = File(root, "names.pdy")

    private fun store() = NameStore(file, { listOf(Recipient("device:diary-device-v1", device.public, OAEP_SHA256)) }, OAEP_SHA256)

    @Test
    fun fold_matches_the_brain() {
        assertEquals(NameFold.fold("تيتا"), NameFold.fold("تيتَا"))
        assertEquals(NameFold.fold("تيتا"), NameFold.fold("تيتآ"))
        assertEquals("مدرسه", NameFold.fold("مدرسة"))
        assertEquals("the corniche", NameFold.fold("  The   Corniche "))
        assertNotEquals(NameFold.fold("Teta"), NameFold.fold("تيتا"))
    }

    /** The cases of diary-brain's tests/test_search.py, test_fold_arabic. */
    @Test
    fun fold_passes_the_brains_own_cases() {
        assertEquals("احمد", NameFold.fold("أَحْمَد"))
        assertEquals("الي اخر البيت", NameFold.fold("إلى آخر ٱلبيت"))
        assertEquals("مدرسه", NameFold.fold("مدرسة"))
        assertEquals("مستشفي", NameFold.fold("مستشفى"))
        assertEquals("يوم", NameFold.fold("يـــوم"))
        assertEquals("هذا", NameFold.fold("هٰذا"))
        assertEquals("cairo", NameFold.fold("Cairo"))
    }

    /** Where Python's casefold and a plain lowercase differ. */
    @Test
    fun fold_casefolds_like_python() {
        assertEquals("strasse", NameFold.fold("Straße"))
        assertEquals("strasse", NameFold.fold("STRAẞE"))
        assertEquals("οδοσ", NameFold.fold("ΟΔΟΣ"))
        assertEquals("ışık", NameFold.fold("ışık"))
        assertEquals("new cairo", NameFold.fold("New\u00A0Cairo"))
    }

    @Test
    fun keep_then_drop_then_undo() {
        val b = NameBook().keep("person", "تيتا", 1).drop("place", "وادي دجلة", 2)
        assertEquals(NameChoice.keep, b.get("person", "تيتَا")!!.choice)
        val before = b.get("place", "وادي دجلة")
        assertNull(b.set("place", "وادي دجلة", null).get("place", "وادي دجلة"))
        assertEquals(before, b.set("place", "وادي دجلة", before).get("place", "وادي دجلة"))
        assertNull(b.get("place", "تيتا")) // kind is part of the key
    }

    @Test
    fun one_decision_per_name_and_each_change_keeps_the_rest() {
        val b = NameBook().wantToReturn("place", "the Corniche", true, 1).keep("place", "The  Corniche", 2)
        val kept = b.get("place", "the corniche")!!
        assertEquals(1, b.decisions.size)
        assertEquals(NameDecision("place", "the corniche", "The  Corniche", NameChoice.keep, true, 2), kept)
        val dropped = b.drop("place", "the Corniche", 3)
        assertEquals(NameChoice.drop, dropped.get("place", "the Corniche")!!.choice)
        assertEquals(true, dropped.get("place", "the Corniche")!!.wantToReturn)
        val off = dropped.wantToReturn("place", "the Corniche", false, 4).get("place", "the Corniche")!!
        assertEquals(NameChoice.drop, off.choice)
        assertEquals(false, off.wantToReturn)
    }

    @Test
    fun round_trip_sealed_role_6_no_plaintext() {
        assertEquals(NameBook(), store().load(device.private))
        val book = NameBook().keep("person", "Omar", 1).drop("place", "وادي دجلة", 2)
        store().save(book)
        assertEquals(book, store().load(device.private))
        assertFalse(String(file.readBytes(), Charsets.UTF_8).contains("Omar"))
        assertEquals(listOf("names.pdy"), root.list()!!.toList())
        FileInputStream(file).use { input ->
            val header = readHeader(input)
            val reader = FrameReader(input, EntryKey.open(header, device.private, "device:"), ROLE_NAMES)
            assertTrue(reader.hasNext())
            reader.next()
            assertFalse("exactly one frame", reader.hasNext())
        }
    }

    @Test
    fun an_unreadable_book_is_never_overwritten() {
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertThrows(IOException::class.java) { store().load(device.private) }
        assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
    }

    @Test
    fun a_book_sealed_to_someone_else_does_not_load_as_empty() {
        store().save(NameBook().keep("person", "Omar", 1))
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()
        assertThrows(IOException::class.java) { store().load(other.private) }
    }
}
