package nixconf.grove

import java.io.File
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class DiaryStateTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(day: Int, h: Int, m: Int = 0) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, zone)
    private fun id(t: ZonedDateTime) = Ulid.next(t.toInstant().toEpochMilli())

    @Test
    fun entry_this_evening_counts() {
        assertTrue(writtenToday(listOf(id(at(6, 9))), at(6, 22)))
    }

    @Test
    fun yesterday_does_not() {
        assertFalse(writtenToday(listOf(id(at(5, 21))), at(6, 22)))
        assertFalse(writtenToday(emptyList(), at(6, 22)))
    }

    @Test
    fun the_day_turns_at_four() {
        // 01:00 still belongs to the evening before; 04:00 starts a new day.
        assertTrue(writtenToday(listOf(id(at(6, 23))), at(7, 1)))
        assertFalse(writtenToday(listOf(id(at(6, 23))), at(7, 4)))
        assertTrue(writtenToday(listOf(id(at(7, 2))), at(6, 23).plusHours(3)))
    }

    @Test
    fun non_ulid_dirs_are_ignored() {
        assertFalse(writtenToday(listOf("not-an-entry", "tmp"), at(6, 22)))
    }

    @Test
    fun row_says_nothing_but_the_two_facts() {
        assertArrayEquals(arrayOf<Any?>(1, "21:30"), diaryStateRow(true, true, LocalTime.of(21, 30)))
        assertArrayEquals(arrayOf<Any?>(0, null), diaryStateRow(false, false, LocalTime.of(21, 30)))
        assertArrayEquals(arrayOf("written_today", "nudge_at"), DIARY_STATE_COLUMNS)
    }

    @Test
    fun provider_is_signature_protected() {
        val ns = "http://schemas.android.com/apk/res/android"
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        fun all(tag: String) = doc.getElementsByTagName(tag).let { n -> (0 until n.length).map { n.item(it) as Element } }
        val perm = all("permission").single { it.getAttributeNS(ns, "name") == "\${applicationId}.permission.DIARY_STATE" }
        assertEquals("signature", perm.getAttributeNS(ns, "protectionLevel"))
        val p = all("provider").single { it.getAttributeNS(ns, "name") == ".DiaryStateProvider" }
        assertEquals("\${applicationId}.permission.DIARY_STATE", p.getAttributeNS(ns, "readPermission"))
        assertEquals("\${applicationId}.permission.DIARY_STATE", p.getAttributeNS(ns, "writePermission"))
    }
}
