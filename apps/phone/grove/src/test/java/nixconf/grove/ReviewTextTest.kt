package nixconf.grove

import java.time.LocalDate
import java.util.Locale
import nixconf.grove.ui.ReviewText
import org.junit.Assert.assertEquals
import org.junit.Test

class ReviewTextTest {
    private val tue = LocalDate.of(2026, 12, 22)
    private val thu = LocalDate.of(2026, 12, 24)
    private val sat = LocalDate.of(2026, 12, 26)

    @Test fun range_label() {
        assertEquals("21–27 Dec", ReviewText.rangeLabel(About.Range("2026-12-21", "2026-12-27"), Locale.UK))
        assertEquals("28 Dec – 3 Jan", ReviewText.rangeLabel(About.Range("2026-12-28", "2027-01-03"), Locale.UK))
    }

    @Test fun days_label() = assertEquals("Tue, Thu, Sat", ReviewText.daysLabel(listOf(tue, thu, sat), Locale.UK))

    @Test fun names_are_isolated() = assertEquals("\u2068وادي دجلة\u2069", ReviewText.isolate("وادي دجلة"))

    @Test fun chip_label_truncates_after_24() = assertEquals(24 + 1, ReviewText.chipLabel("a".repeat(30)).length)

    @Test fun chip_label_keeps_a_short_name_whole() = assertEquals("الكوربة", ReviewText.chipLabel("الكوربة"))

    @Test fun chip_label_never_splits_a_surrogate_pair() {
        val name = "a".repeat(23) + "\uD83C\uDF33" + "bb"
        assertEquals("a".repeat(23) + "\uD83C\uDF33…", ReviewText.chipLabel(name))
    }
}
