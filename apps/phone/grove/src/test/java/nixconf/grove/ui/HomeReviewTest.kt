package nixconf.grove.ui

import android.content.Intent
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import nixconf.grove.About
import nixconf.grove.Codec
import nixconf.grove.Entry
import nixconf.grove.Kind
import nixconf.grove.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

// Home's ways into the weekly Review: the banner inside the nudge window, the overflow's
// "Weekly review" whenever the banner isn't drawn. The Review opens at any time.
class HomeReviewTest {
    private val cairo = ZoneId.of("Africa/Cairo")
    private val sunday = LocalDate.of(2026, 12, 27)

    private fun entry(id: String, at: ZonedDateTime, about: About? = null) = Entry(
        id = id,
        recordedAt = at.toInstant().toEpochMilli(),
        zone = "Africa/Cairo",
        kind = Kind.spoken,
        codec = Codec.pcm_s16le,
        state = State.Done,
        about = about,
    )

    @Test
    fun the_banner_says_start_until_the_week_is_told() {
        val plain = entry("01A", ZonedDateTime.of(2026, 12, 24, 20, 0, 0, 0, cairo))
        assertEquals(ReviewBanner(told = false), reviewBanner(listOf(plain), sunday, DayOfWeek.SUNDAY))
        val telling = entry("01B", ZonedDateTime.of(2026, 12, 27, 19, 20, 0, 0, cairo), about = About.Range("2026-12-21", "2026-12-27"))
        assertEquals(ReviewBanner(told = true), reviewBanner(listOf(plain, telling), sunday, DayOfWeek.SUNDAY))
        // A hidden telling doesn't count.
        assertEquals(ReviewBanner(told = false), reviewBanner(listOf(plain, telling.copy(hidden = true)), sunday, DayOfWeek.SUNDAY))
    }

    @Test
    fun review_opens_outside_the_window() {
        val banner = reviewBanner(emptyList(), LocalDate.of(2026, 12, 30), DayOfWeek.SUNDAY)
        assertNull(banner)
        assertEquals(listOf(HomeMenu.WeeklyReview), homeMenu(shownReviewBanner(banner, HomeLoadState.Loaded(emptyList()), hasDays = true)))
        // Inside the window, with the journal showing, the banner is the way in and the overflow doesn't repeat it.
        val inside = reviewBanner(emptyList(), sunday, DayOfWeek.SUNDAY)
        assertNotNull(inside)
        assertEquals(emptyList<HomeMenu>(), homeMenu(shownReviewBanner(inside, HomeLoadState.Loaded(emptyList()), hasDays = true)))
    }

    @Test
    fun review_opens_from_the_overflow_when_the_banner_cannot_show() {
        val inside = ReviewBanner(told = false)
        val states = listOf(
            HomeLoadState.Loading,
            HomeLoadState.Locked(null),
            HomeLoadState.Failed(RuntimeException("test")),
        )
        for (state in states) {
            assertNull(state.toString(), shownReviewBanner(inside, state, hasDays = true))
            assertEquals(state.toString(), listOf(HomeMenu.WeeklyReview), homeMenu(shownReviewBanner(inside, state, hasDays = true)))
        }
        // Loaded but nothing to list (first run): no journal, so no banner either.
        assertEquals(listOf(HomeMenu.WeeklyReview), homeMenu(shownReviewBanner(inside, HomeLoadState.Loaded(emptyList()), hasDays = false)))
    }

    @Test
    fun reopening_from_recents_does_not_replay_the_review() {
        assertEquals(DiaryActivity.OPEN_REVIEW, openRequestOf(DiaryActivity.OPEN_REVIEW, Intent.FLAG_ACTIVITY_NEW_TASK))
        assertNull(openRequestOf(DiaryActivity.OPEN_REVIEW, Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        assertNull(openRequestOf(null, 0))
    }
}
