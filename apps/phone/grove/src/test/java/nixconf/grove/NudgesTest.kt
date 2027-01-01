package nixconf.grove

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import nixconf.grove.ui.HomeMenu
import nixconf.grove.ui.ReviewBanner
import nixconf.grove.ui.homeMenu
import nixconf.grove.ui.reviewBanner

class NudgesTest {
    private val cairo = ZoneId.of("Africa/Cairo")
    private val berlin = ZoneId.of("Europe/Berlin")

    @Test
    fun daily_later_today() {
        val now = ZonedDateTime.of(2026, 11, 28, 10, 0, 0, 0, cairo)
        val next = nextDaily(now, LocalTime.of(21, 30))
        assertEquals(ZonedDateTime.of(2026, 11, 28, 21, 30, 0, 0, cairo), next)
    }

    @Test
    fun daily_tomorrow_when_passed() {
        val now = ZonedDateTime.of(2026, 11, 28, 22, 0, 0, 0, cairo)
        val next = nextDaily(now, LocalTime.of(21, 30))
        assertEquals(ZonedDateTime.of(2026, 11, 29, 21, 30, 0, 0, cairo), next)
    }

    @Test
    fun daily_exactly_now_goes_to_tomorrow() {
        val now = ZonedDateTime.of(2026, 11, 28, 21, 30, 0, 0, cairo)
        val next = nextDaily(now, LocalTime.of(21, 30))
        assertEquals(ZonedDateTime.of(2026, 11, 29, 21, 30, 0, 0, cairo), next)
    }

    @Test
    fun weekly_next_sunday() {
        // 2026-11-28 is a Saturday.
        val now = ZonedDateTime.of(2026, 11, 28, 10, 0, 0, 0, cairo)
        val next = nextWeekly(now, DayOfWeek.SUNDAY, LocalTime.of(20, 0))
        assertEquals(ZonedDateTime.of(2026, 11, 29, 20, 0, 0, 0, cairo), next)
    }

    @Test
    fun daily_across_dst_fires_once() {
        // Europe/Berlin falls back on 2026-10-25 (02:00-03:00 occurs twice): chaining
        // nextDaily must still land on exactly one 02:30 per local day, never skipping or
        // doubling up around the transition.
        val at = LocalTime.of(2, 30)
        val now = ZonedDateTime.of(2026, 10, 24, 22, 0, 0, 0, berlin)

        val first = nextDaily(now, at)
        assertEquals(ZonedDateTime.of(2026, 10, 25, 2, 30, 0, 0, berlin), first)

        val second = nextDaily(first, at)
        assertEquals(ZonedDateTime.of(2026, 10, 26, 2, 30, 0, 0, berlin), second)

        val third = nextDaily(second, at)
        assertEquals(ZonedDateTime.of(2026, 10, 27, 2, 30, 0, 0, berlin), third)
    }

    @Test
    fun daily_in_spring_gap() {
        // Europe/Berlin springs forward on 2027-03-28 (02:00 jumps straight to 03:00): 02:30
        // doesn't exist that day, so it resolves to 03:30 - shifted forward by the gap.
        val now = ZonedDateTime.of(2027, 3, 28, 0, 0, 0, 0, berlin)
        val next = nextDaily(now, LocalTime.of(2, 30))
        assertEquals(ZonedDateTime.of(2027, 3, 28, 3, 30, 0, 0, berlin), next)
    }

    @Test
    fun daily_repeated_hour_at_later_offset() {
        // Same fall-back day as above, but "now" is the *second* (later-offset, +01:00)
        // occurrence of 02:40 - review #6: at=02:30 already passed even within the repeated
        // hour, so this must still land on the next day, not re-fire within the same hour.
        val now = ZonedDateTime.ofInstant(Instant.parse("2026-10-25T01:40:00Z"), berlin)
        assertEquals(1, now.offset.totalSeconds / 3600)
        val next = nextDaily(now, LocalTime.of(2, 30))
        assertEquals(ZonedDateTime.of(2026, 10, 26, 2, 30, 0, 0, berlin), next)
    }

    @Test
    fun rearm_keeps_future_snooze() {
        val now = 1_000_000L
        val plan = rearmPlan(now, nextAt = now + 999_999L, snoozeUntil = now + 5_000L, on = true) { now + 10_000_000L }
        assertEquals(now + 5_000L, plan.armSnoozeAt)
        assertNull(plan.armAt)
        assertEquals(now + 999_999L, plan.nextAt)
        assertEquals(now + 5_000L, plan.snoozeUntil)
    }

    @Test
    fun rearm_keeps_future_next() {
        val now = 1_000_000L
        val plan = rearmPlan(now, nextAt = now + 500_000L, snoozeUntil = null, on = true) { now + 10_000_000L }
        assertEquals(now + 500_000L, plan.armAt)
        assertNull(plan.armSnoozeAt)
        assertEquals(now + 500_000L, plan.nextAt)
        assertNull(plan.snoozeUntil)
    }

    @Test
    fun rearm_missed_next_fires_soon() {
        val now = 10_000_000L
        val past = now - 3_600_000L // an hour ago, well within the 12h grace
        val plan = rearmPlan(now, nextAt = past, snoozeUntil = null, on = true) { now + 2_000_000L }
        assertEquals(now + 60_000L, plan.armAt)
        assertEquals(now + 60_000L, plan.nextAt)
        assertNull(plan.armSnoozeAt)
        assertNull(plan.snoozeUntil)
    }

    @Test
    fun rearm_stale_next_beyond_grace_recomputes() {
        val now = 100_000_000L
        val past = now - 13 * 3_600_000L // past the 12h grace: treated as stale, not caught up
        val plan = rearmPlan(now, nextAt = past, snoozeUntil = null, on = true) { now + 2_000_000L }
        assertEquals(now + 2_000_000L, plan.armAt)
        assertEquals(now + 2_000_000L, plan.nextAt)
    }

    @Test
    fun rearm_clock_set_back_clamps_next() {
        // nextAt was armed before the clock was set backwards: against the new, earlier "now"
        // it looks days away, but a fresh computeNext() (from that same new "now") gives a
        // much nearer value - the stale, too-far-out nextAt must never win.
        val now = 1_000_000L
        val staleNextAt = now + 5 * 86_400_000L
        val freshNext = now + 3_600_000L
        val plan = rearmPlan(now, nextAt = staleNextAt, snoozeUntil = null, on = true) { freshNext }
        assertEquals(freshNext, plan.armAt)
        assertEquals(freshNext, plan.nextAt)
    }

    @Test
    fun rearm_zone_change_recomputes() {
        // recompute=true (BootReceiver's timezone/clock-change path) always takes computeNext()
        // fresh - even here, where the stored nextAt is both future *and* numerically smaller
        // than computeNext()'s answer, so the plain clamp above wouldn't have touched it: a
        // zone change can make that same absolute instant fire at the wrong local time, which
        // only ignoring the stale value entirely can fix.
        val now = 1_000_000L
        val nextAt = now + 1_000L
        val freshNext = now + 50_000L
        val plan = rearmPlan(now, nextAt = nextAt, snoozeUntil = null, on = true, recompute = true) { freshNext }
        assertEquals(freshNext, plan.armAt)
        assertEquals(freshNext, plan.nextAt)
    }

    @Test
    fun rearm_snooze_beyond_bound_is_clamped() {
        // A stored snoozeUntil far beyond what a snooze can actually run (clock skew, or any
        // other drift) is clamped to now + NUDGE_SNOOZE_MINUTES, never armed as-is.
        val now = 1_000_000L
        val farSnoozeUntil = now + 10 * 3_600_000L
        val plan = rearmPlan(now, nextAt = null, snoozeUntil = farSnoozeUntil, on = true) { now + 2_000_000L }
        val bound = now + NUDGE_SNOOZE_MINUTES * 60_000L
        assertEquals(bound, plan.armSnoozeAt)
        assertEquals(bound, plan.snoozeUntil)
    }

    @Test
    fun rearm_off_cancels() {
        val now = 10_000_000L
        val plan = rearmPlan(now, nextAt = now + 500_000L, snoozeUntil = now + 5_000L, on = false) { now + 2_000_000L }
        assertNull(plan.armAt)
        assertNull(plan.armSnoozeAt)
        assertNull(plan.nextAt)
        assertNull(plan.snoozeUntil)
    }

    @Test
    fun settings_roundtrip() {
        val settings = NudgeSettings(
            dailyOn = false,
            dailyAt = LocalTime.of(7, 15),
            weeklyOn = true,
            weeklyDay = DayOfWeek.WEDNESDAY,
            weeklyAt = LocalTime.of(18, 45),
        )
        val decoded = NudgeSettingsCodec.decode(
            dailyOn = settings.dailyOn,
            dailyAt = settings.dailyAt.toString(),
            weeklyOn = settings.weeklyOn,
            weeklyDay = settings.weeklyDay.name,
            weeklyAt = settings.weeklyAt.toString(),
        )
        assertEquals(settings, decoded)
    }

    @Test
    fun bad_values_fall_back_to_defaults() {
        val defaults = NudgeSettings()
        val decoded = NudgeSettingsCodec.decode(
            dailyOn = false,
            dailyAt = "not-a-time",
            weeklyOn = true,
            weeklyDay = "NOT_A_DAY",
            weeklyAt = null,
        )
        // Booleans came through as given - only the string-parsed fields can be "bad".
        assertEquals(false, decoded.dailyOn)
        assertEquals(true, decoded.weeklyOn)
        assertEquals(defaults.dailyAt, decoded.dailyAt)
        assertEquals(defaults.weeklyDay, decoded.weeklyDay)
        assertEquals(defaults.weeklyAt, decoded.weeklyAt)
    }

    @Test
    fun review_window_is_the_weekly_day_and_two_after() {
        assertTrue(reviewWindow(LocalDate.of(2026, 12, 27), DayOfWeek.SUNDAY))
        assertTrue(reviewWindow(LocalDate.of(2026, 12, 29), DayOfWeek.SUNDAY))
        assertFalse(reviewWindow(LocalDate.of(2026, 12, 30), DayOfWeek.SUNDAY))
        assertFalse(reviewWindow(LocalDate.of(2026, 12, 26), DayOfWeek.SUNDAY))
        // Across the week's turn: a Saturday review day runs Sat, Sun, Mon.
        assertTrue(reviewWindow(LocalDate.of(2026, 12, 28), DayOfWeek.SATURDAY))
        assertFalse(reviewWindow(LocalDate.of(2026, 12, 29), DayOfWeek.SATURDAY))
    }

    private fun entry(id: String, at: ZonedDateTime, kind: Kind = Kind.spoken, about: About? = null) = Entry(
        id = id,
        recordedAt = at.toInstant().toEpochMilli(),
        zone = "Africa/Cairo",
        kind = kind,
        codec = Codec.pcm_s16le,
        state = State.Done,
        about = about,
    )

    @Test
    fun the_banner_says_start_until_the_week_is_told() {
        val sunday = LocalDate.of(2026, 12, 27)
        val plain = entry("01A", ZonedDateTime.of(2026, 12, 24, 20, 0, 0, 0, cairo))
        assertEquals(ReviewBanner(told = false), reviewBanner(listOf(plain), sunday, DayOfWeek.SUNDAY))
        val telling = entry("01B", ZonedDateTime.of(2026, 12, 27, 19, 20, 0, 0, cairo), about = About.Range("2026-12-21", "2026-12-27"))
        assertEquals(ReviewBanner(told = true), reviewBanner(listOf(plain, telling), sunday, DayOfWeek.SUNDAY))
        // A hidden telling doesn't count.
        assertEquals(ReviewBanner(told = false), reviewBanner(listOf(plain, telling.copy(hidden = true)), sunday, DayOfWeek.SUNDAY))
    }

    @Test
    fun review_opens_outside_the_window() {
        val wednesday = LocalDate.of(2026, 12, 30)
        val banner = reviewBanner(emptyList(), wednesday, DayOfWeek.SUNDAY)
        assertNull(banner)
        assertEquals(listOf(HomeMenu.WeeklyReview), homeMenu(banner))
        // Inside the window the banner is the way in, and the overflow doesn't repeat it.
        val sundayBanner = reviewBanner(emptyList(), LocalDate.of(2026, 12, 27), DayOfWeek.SUNDAY)
        assertNotNull(sundayBanner)
        assertEquals(emptyList<HomeMenu>(), homeMenu(sundayBanner))
    }
}
