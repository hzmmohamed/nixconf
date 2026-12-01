package nixconf.grove

import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fields of [Entry] as a build before marks knew them (enough to decode). */
@Serializable
private data class EntryBeforeMarks(val id: String, val recordedAt: Long, val zone: String, val kind: Kind, val codec: Codec?)

class EntryTest {
    @Test
    fun json_roundtrip_with_about_range() {
        val entry = Entry(
            id = "01ARZ3NDEKTSV4RRFFQ69G5FAV",
            recordedAt = 1_700_000_000_000L,
            zone = "Africa/Cairo",
            about = About.Range("2024-01-01", "2024-03-31"),
            kind = Kind.spoken,
            codec = Codec.opus,
            mood = Mood(4, listOf("calm")),
        )
        val json = DiaryJson.encodeToString(Entry.serializer(), entry)
        assertTrue(json.contains("\"type\":\"range\""))
        val decoded = DiaryJson.decodeFromString(Entry.serializer(), json)
        assertEquals(entry, decoded)
    }

    @Test
    fun utf8_arabic_roundtrip() {
        val entry = Entry(
            id = "01ARZ3NDEKTSV4RRFFQ69G5FAV",
            recordedAt = 1_700_000_000_000L,
            zone = "Africa/Cairo",
            kind = Kind.typed,
            codec = null,
            mood = Mood(null, listOf("هادي", "light")),
            text = "ابني flake جديد",
        )
        val bytes = DiaryJson.encodeToString(Entry.serializer(), entry).toByteArray(Charsets.UTF_8)
        val decoded = DiaryJson.decodeFromString(Entry.serializer(), String(bytes, Charsets.UTF_8))
        assertEquals(entry, decoded)
    }

    @Test
    fun unknown_fields_ignored() {
        val raw = """
            {"id":"01ARZ3NDEKTSV4RRFFQ69G5FAV","recordedAt":1700000000000,"zone":"Africa/Cairo",
             "kind":"spoken","codec":"opus","future":1}
        """.trimIndent()
        val decoded = DiaryJson.decodeFromString(Entry.serializer(), raw)
        assertEquals("01ARZ3NDEKTSV4RRFFQ69G5FAV", decoded.id)
    }

    @Test
    fun sort_by_about_then_recorded() {
        val entry2024 = Entry(
            id = "A",
            recordedAt = epochMs(2026, 11, 28, 9, 0, "UTC"),
            zone = "UTC",
            about = About.Day("2024-05-01"),
            kind = Kind.spoken,
            codec = Codec.opus,
        )
        val entry27th = Entry(
            id = "B",
            recordedAt = epochMs(2026, 11, 27, 9, 0, "UTC"),
            zone = "UTC",
            kind = Kind.spoken,
            codec = Codec.opus,
        )
        val entry28thCairo = Entry(
            id = "C",
            recordedAt = epochMs(2026, 11, 28, 10, 0, "Africa/Cairo"),
            zone = "Africa/Cairo",
            kind = Kind.spoken,
            codec = Codec.opus,
        )
        val sorted = listOf(entry2024, entry27th, entry28thCairo).sortedByDescending { it.sortKey() }
        assertEquals(listOf("C", "B", "A"), sorted.map { it.id })
    }

    private fun epochMs(year: Int, month: Int, day: Int, hour: Int, minute: Int, zone: String): Long =
        java.time.ZonedDateTime.of(year, month, day, hour, minute, 0, 0, java.time.ZoneId.of(zone))
            .toInstant().toEpochMilli()

    @Test
    fun no_total_without_a_duration() {
        val base = Entry(id = "01ARZ3NDEKTSV4RRFFQ69G5FAV", recordedAt = 1_700_000_000_000L, zone = "Africa/Cairo", kind = Kind.spoken, codec = Codec.opus)
        // An interrupted entry was never finished, so it has no duration: no "0:00" total.
        assertEquals(null, base.copy(state = State.Interrupted).totalDurationMs())
        assertEquals(null, base.copy(kind = Kind.typed, codec = null, state = State.Done).totalDurationMs())
        assertEquals(61_000L, base.copy(state = State.Done, durationMs = 61_000L).totalDurationMs())
    }

    @Test
    fun marks_roundtrip() {
        val entry = Entry(
            id = "01ARZ3NDEKTSV4RRFFQ69G5FAV",
            recordedAt = 1_700_000_000_000L,
            zone = "Africa/Cairo",
            kind = Kind.spoken,
            codec = Codec.opus,
            marks = listOf(1_000L, 64_250L),
        )
        val decoded = DiaryJson.decodeFromString(Entry.serializer(), DiaryJson.encodeToString(Entry.serializer(), entry))
        assertEquals(listOf(1_000L, 64_250L), decoded.marks)
    }

    @Test
    fun meta_without_marks_reads_as_none() {
        // Written before marks existed.
        val raw = """
            {"id":"01ARZ3NDEKTSV4RRFFQ69G5FAV","recordedAt":1700000000000,"zone":"Africa/Cairo",
             "kind":"spoken","codec":"opus","durationMs":4000,"state":"Done"}
        """.trimIndent()
        assertEquals(emptyList<Long>(), DiaryJson.decodeFromString(Entry.serializer(), raw).marks)
    }

    @Test
    fun reader_without_marks_skips_them() {
        // A build that predates marks reads meta written by one that has them.
        val json = DiaryJson.encodeToString(
            Entry.serializer(),
            Entry(id = "X", recordedAt = 1L, zone = "UTC", kind = Kind.spoken, codec = Codec.opus, marks = listOf(500L)),
        )
        val old = DiaryJson.decodeFromString(EntryBeforeMarks.serializer(), json)
        assertEquals("X", old.id)
    }

    @Test
    fun paper_entry_round_trips() {
        val entry = Entry(
            id = "P",
            recordedAt = 1_700_000_000_000L,
            zone = "UTC",
            kind = Kind.paper,
            codec = null,
            writtenOn = WrittenOns.season(2019, Season.winter, guess = true),
            photos = listOf(
                Photo("a", PhotoRole.page, 1_600_000_000_000L, 3000, 4000, PhotoSource.camera),
                Photo("b", PhotoRole.photo, null, 800, 600, PhotoSource.gallery),
            ),
        )
        val decoded = DiaryJson.decodeFromString(Entry.serializer(), DiaryJson.encodeToString(Entry.serializer(), entry))
        assertEquals(entry, decoded)
    }

    @Test
    fun old_meta_without_new_fields_decodes() {
        val raw = """
            {"id":"X","recordedAt":1700000000000,"zone":"UTC","kind":"spoken","codec":"opus"}
        """.trimIndent()
        val decoded = DiaryJson.decodeFromString(Entry.serializer(), raw)
        assertEquals(null, decoded.writtenOn)
        assertEquals(emptyList<Photo>(), decoded.photos)
    }

    @Test
    fun pause_marks_drop_offsets_at_or_past_the_end() {
        // Pause then Stop leaves a trailing offset equal to the length: no gap to draw there.
        assertEquals(listOf(4000L), pauseMarks(listOf(4000L, 6000L), 6000L))
        assertEquals(listOf(1000L, 4000L), pauseMarks(listOf(4000L, 1000L, 4000L, 0L, 9000L), 6000L))
        assertEquals(emptyList<Long>(), pauseMarks(listOf(4000L), 0L))
    }
}
