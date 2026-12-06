package nixconf.moss.model

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Made-up days only: no diary, photo or calendar data enters tests.
class AmbientTest {
    private val day = LocalDate.of(2026, 12, 6)
    private fun at(h: Int, m: Int = 0) = day.atTime(h, m)

    private val severe = Notable(WeatherKind.DUST, "dust from noon · windows", true, false)
    private val rain = Notable(WeatherKind.RAIN, "rain by 15:00", false, false)
    private val rainTomorrow = Notable(WeatherKind.RAIN, "rain tomorrow morning", false, true)
    private val unwritten = DiaryState(writtenToday = false, nudgeAt = LocalTime.of(21, 30))
    private val memories = listOf(Memory(2023, 14))

    @Test
    fun silenceWhenNothing() {
        assertNull(humanLine(at(10), WeatherOnHome.NOTABLE, emptyList(), null, emptyList()))
    }

    @Test
    fun severeWeatherWinsAndIsTheOnlyColour() {
        assertEquals(HumanLine(HumanKind.WEATHER, "dust from noon · windows", warning = true), humanLine(at(22), WeatherOnHome.NOTABLE, listOf(severe), unwritten, memories))
        assertEquals(HumanLine(HumanKind.DIARY, "nothing written today"), humanLine(at(22), WeatherOnHome.NOTABLE, listOf(rain), unwritten, memories))
    }

    @Test
    fun diaryOnlyAfterTheNudgeAndUntilFour() {
        assertEquals(HumanKind.WEATHER, humanLine(at(21, 29), WeatherOnHome.NOTABLE, listOf(rain), unwritten, emptyList())?.kind)
        assertEquals(HumanKind.DIARY, humanLine(at(21, 30), WeatherOnHome.NOTABLE, emptyList(), unwritten, emptyList())?.kind)
        assertEquals(HumanKind.DIARY, humanLine(day.plusDays(1).atTime(1, 0), WeatherOnHome.NOTABLE, emptyList(), unwritten, emptyList())?.kind)
        assertNull(humanLine(at(22), WeatherOnHome.NOTABLE, emptyList(), unwritten.copy(writtenToday = true), emptyList()))
        assertNull(humanLine(at(22), WeatherOnHome.NOTABLE, emptyList(), unwritten.copy(nudgeAt = null), emptyList()))
    }

    @Test
    fun memoryInTheMorningOnly() {
        assertEquals(HumanLine(HumanKind.MEMORY, "on this day · 2023 · 14 photos"), humanLine(at(8), WeatherOnHome.NOTABLE, listOf(rain), null, memories))
        assertEquals(HumanKind.WEATHER, humanLine(at(12), WeatherOnHome.NOTABLE, listOf(rain), null, memories)?.kind)
        assertNull(humanLine(at(7, 59), WeatherOnHome.NOTABLE, emptyList(), null, memories))
        assertNull(humanLine(at(9), WeatherOnHome.NOTABLE, emptyList(), null, memories, memoryDone = day))
    }

    @Test
    fun memoryTextCountsOnly() {
        assertEquals("on this day · 3 years · 41 photos", memoryText(listOf(Memory(2019, 10), Memory(2021, 1), Memory(2023, 30))))
        assertEquals("on this day · 2023 · 1 photo", memoryText(listOf(Memory(2023, 1))))
        assertNull(memoryText(listOf(Memory(2023, 0))))
    }

    @Test
    fun tomorrowFromSixInTheEvening() {
        assertNull(humanLine(at(17, 59), WeatherOnHome.NOTABLE, listOf(rainTomorrow), null, emptyList()))
        assertEquals("rain tomorrow morning", humanLine(at(18), WeatherOnHome.CLOCK, listOf(rainTomorrow), null, emptyList())?.text)
    }

    @Test
    fun onlyWhenAskedSaysNoWeather() {
        assertNull(humanLine(at(10), WeatherOnHome.ASKED, listOf(severe, rain), null, emptyList()))
        assertEquals(HumanKind.DIARY, humanLine(at(22), WeatherOnHome.ASKED, listOf(severe), unwritten, emptyList())?.kind)
    }

    @Test
    fun swipedAwayRests() {
        val restWeather = mapOf(HumanKind.WEATHER to restUntil(HumanKind.WEATHER, at(10)))
        assertNull(humanLine(at(11), WeatherOnHome.NOTABLE, listOf(rain), null, emptyList(), restWeather))
        assertEquals(HumanKind.WEATHER, humanLine(day.plusDays(1).atTime(11, 0), WeatherOnHome.NOTABLE, listOf(rain), null, emptyList(), restWeather)?.kind)
        val restMemory = mapOf(HumanKind.MEMORY to restUntil(HumanKind.MEMORY, at(9)))
        assertNull(humanLine(day.plusDays(6).atTime(9, 0), WeatherOnHome.NOTABLE, emptyList(), null, memories, restMemory))
        assertEquals(HumanKind.MEMORY, humanLine(day.plusDays(7).atTime(9, 0), WeatherOnHome.NOTABLE, emptyList(), null, memories, restMemory)?.kind)
    }

    private val sun = SunTimes(at(6, 30), at(16, 54))

    @Test
    fun clockSuffixOneFactUnderAnHour() {
        val ev = CalEvent("standup", at(10, 30))
        assertEquals("standup 10:30", clockSuffix(at(9, 31), ev, null, sun))
        assertNull(clockSuffix(at(9, 30), ev, null, sun))
        assertNull(clockSuffix(at(10, 30), ev, null, sun))
        assertEquals("sunset 16:54", clockSuffix(at(16), null, null, sun))
        assertNull(clockSuffix(at(15, 53), null, null, sun))
        assertNull(clockSuffix(at(16, 54), null, null, sun))
        val alarm = day.plusDays(1).atTime(7, 0)
        assertNull(clockSuffix(at(21, 59), null, alarm, sun))
        assertEquals("alarm 07:00", clockSuffix(at(22), null, alarm, sun))
        assertEquals("alarm 07:00", clockSuffix(day.plusDays(1).atTime(1, 0), null, alarm, sun))
    }

    @Test
    fun eventBeatsSunset() {
        assertEquals("call 16:40", clockSuffix(at(16, 10), CalEvent("call", at(16, 40)), null, sun))
    }

    @Test
    fun daySheetIsTextOnly() {
        val events = listOf(CalEvent("standup", at(10, 30)), CalEvent("Holiday", day.atStartOfDay(), allDay = true))
        val lines = daySheet(at(10), null, placeSet = false, sun, todaysEvents(events.map { CalRow("a/1", it.title, it.begin, it.allDay) }, at(10), emptySet()), day.plusDays(1).atTime(7, 0), unwritten, memories, Locale.UK)
        assertEquals(
            listOf(
                DayLine("Sunday", "6 Dec"),
                DayLine("Weather", "set a city in Moss settings"),
                DayLine("Sun", "sunrise 06:30 · sunset 16:54"),
                DayLine("all day", "Holiday"),
                DayLine("10:30", "standup"),
                DayLine("Alarm", "07:00"),
                DayLine("Diary", "nothing written yet"),
                DayLine("Photos", "on this day · 2023 · 14 photos"),
            ),
            lines,
        )
    }

    private fun row(cal: String, title: String?, begin: LocalDateTime, allDay: Boolean = false, declined: Boolean = false, cancelled: Boolean = false) =
        CalRow(cal, title, begin, allDay, declined, cancelled)

    @Test
    fun todaysEventsSkipDeclinedCancelledAndCalendarsOff() {
        val rows = listOf(
            row("g/1", "standup", at(10, 30)),
            row("g/1", "lunch", at(13), declined = true),
            row("g/1", "review", at(14), cancelled = true),
            row("g/2", "Birthday: Sam", day.atStartOfDay(), allDay = true),
            row("work:me@work/7", "1:1", at(15)),
        )
        assertEquals(
            listOf(CalEvent("Birthday: Sam", day.atStartOfDay(), true), CalEvent("standup", at(10, 30)), CalEvent("1:1", at(15))),
            todaysEvents(rows, at(10), emptySet()),
        )
        assertEquals(listOf("standup", "1:1"), todaysEvents(rows, at(10), setOf("g/2")).map { it.title })
    }

    @Test
    fun todaysEventsTodayOnlyAndNotBegun() {
        val rows = listOf(
            row("g/1", "earlier", at(9)),
            row("g/1", "now", at(10)),
            row("g/1", "tomorrow", day.plusDays(1).atTime(9, 0)),
            row("g/2", "yesterday's holiday", day.minusDays(1).atStartOfDay(), allDay = true),
            row("g/1", "  ", at(11)),
        )
        assertEquals(listOf(CalEvent("now", at(10)), CalEvent("event", at(11))), todaysEvents(rows, at(10), emptySet()))
    }

    @Test
    fun bothProfilesSameMeetingOnce() {
        val rows = listOf(row("g/1", "Planning", at(11)), row("work:me@work/3", "Planning ", at(11)), row("g/1", "Planning", at(12)))
        assertEquals(listOf(at(11), at(12)), todaysEvents(rows, at(10), emptySet()).map { it.begin })
    }

    @Test
    fun nextEventIsTimedAndAhead() {
        val evs = listOf(CalEvent("Holiday", day.atStartOfDay(), true), CalEvent("standup", at(10)), CalEvent("call", at(11)))
        assertEquals("standup", nextEvent(evs, at(9))?.title)
        assertEquals("call", nextEvent(evs, at(10))?.title)
        assertNull(nextEvent(evs, at(11)))
    }

    @Test
    fun eventLinesAtMostFive() {
        val evs = listOf(CalEvent("Holiday", day.atStartOfDay(), true), CalEvent("Birthday", day.atStartOfDay(), true)) +
            (11..16).map { CalEvent("m$it", at(it)) }
        assertEquals(
            listOf(DayLine("all day", "Holiday · Birthday"), DayLine("11:00", "m11"), DayLine("12:00", "m12"), DayLine("13:00", "m13"), DayLine("later", "3 more")),
            eventLines(evs, at(10)),
        )
        assertEquals(4, eventLines(evs.drop(2).take(4), at(10)).size)
        assertEquals(listOf(DayLine("16:00", "m16")), eventLines(evs, at(15, 30)).drop(1))
    }

    @Test
    fun calendarKeysKeepProfilesApart() {
        assertEquals("me@gmail/4", calendarKey(4, "me@gmail", work = false))
        assertEquals("work:/4", calendarKey(4, null, work = true))
    }

    @Test
    fun dayBoundaryAtFour() {
        assertEquals(day, dayOf(day.plusDays(1).atTime(3, 59)))
        assertEquals(day.plusDays(1), dayOf(day.plusDays(1).atTime(4, 0)))
    }

    @Test
    fun weatherOnHomeParsesWithNotableDefault() {
        assertEquals(WeatherOnHome.NOTABLE, WeatherOnHome.parse(null))
        assertEquals(WeatherOnHome.ASKED, WeatherOnHome.parse("ASKED"))
    }
}
