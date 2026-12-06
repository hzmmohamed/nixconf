package nixconf.moss.model

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale

/** Weather on home (decision 19, a Moss setting): notable only (default), always in the clock, only when asked. */
enum class WeatherOnHome(val label: String) {
    NOTABLE("Only when notable"),
    CLOCK("Always in the clock"),
    ASKED("Only when asked");

    companion object {
        fun parse(s: String?) = entries.firstOrNull { it.name == s } ?: NOTABLE
    }
}

/** What fills the human line; the kind is what a swipe rests ("not today"). */
enum class HumanKind { WEATHER, DIARY, MEMORY }

/** The one muted line above the favourites (decision 18A); [warning] only on a severe dust or heat day. */
data class HumanLine(val kind: HumanKind, val text: String, val warning: Boolean = false)

/** Grove's own state, from its signature-protected provider: never its notification. */
data class DiaryState(val writtenToday: Boolean, val nudgeAt: LocalTime?)

/** One Immich "on this day" memory: the year and how many photos, nothing else. */
data class Memory(val year: Int, val photos: Int)

/** A calendar event as the clock line needs it (opt-in READ_CALENDAR). */
data class CalEvent(val title: String, val begin: LocalDateTime)

/** Moss's day ends at 04:00, as Grove's diary day does: a nudge at 23:50 still counts at 01:00. */
fun dayOf(now: LocalDateTime): LocalDate = now.minusHours(4).toLocalDate()

/** Memories rest a week when swiped away; everything else until tomorrow (idea I10). */
fun restUntil(kind: HumanKind, now: LocalDateTime): LocalDate = dayOf(now).plusDays(if (kind == HumanKind.MEMORY) 6 else 0)

fun memoryText(ms: List<Memory>): String? {
    val kept = ms.filter { it.photos > 0 }
    if (kept.isEmpty()) return null
    val n = kept.sumOf { it.photos }
    val photos = if (n == 1) "1 photo" else "$n photos"
    val years = kept.map { it.year }.distinct().sorted()
    return if (years.size == 1) "on this day · ${years[0]} · $photos" else "on this day · ${years.size} years · $photos"
}

/**
 * The human line now, or null (silence is the good state). One thing at a time, by priority:
 * severe dust or heat, the evening diary nudge, the morning memory, other weather news.
 * Tomorrow's weather shows from 18:00; nothing about weather when it is "only when asked".
 * [resting]: kinds swiped away, until (inclusive) that day. [memoryDone]: the day it was tapped.
 */
fun humanLine(
    now: LocalDateTime,
    mode: WeatherOnHome,
    notes: List<Notable>,
    diary: DiaryState?,
    memories: List<Memory>,
    resting: Map<HumanKind, LocalDate> = emptyMap(),
    memoryDone: LocalDate? = null,
): HumanLine? {
    val day = dayOf(now)
    fun rests(k: HumanKind) = resting[k]?.let { !day.isAfter(it) } == true
    val weather = if (mode == WeatherOnHome.ASKED || rests(HumanKind.WEATHER)) {
        emptyList()
    } else {
        notes.filter { !it.tomorrow || now.hour >= 18 }
    }
    weather.firstOrNull { it.severe }?.let { return HumanLine(HumanKind.WEATHER, it.text, warning = true) }
    if (diary != null && !diary.writtenToday && diary.nudgeAt != null && !rests(HumanKind.DIARY)) {
        val after = if (now.hour < 4) true else !now.toLocalTime().isBefore(diary.nudgeAt)
        if (after) return HumanLine(HumanKind.DIARY, "nothing written today")
    }
    if (now.hour in 8..11 && memoryDone != day && !rests(HumanKind.MEMORY)) {
        memoryText(memories)?.let { return HumanLine(HumanKind.MEMORY, it) }
    }
    return weather.firstOrNull()?.let { HumanLine(HumanKind.WEATHER, it.text) }
}

/**
 * The clock line's one suffix, each visible under an hour (idea P3, P4, W3): the next calendar
 * event within 60 min, sunset in the hour before, the next alarm after 22:00.
 */
fun clockSuffix(now: LocalDateTime, event: CalEvent?, alarm: LocalDateTime?, sun: SunTimes?): String? {
    if (event != null && event.begin.isAfter(now) && Duration.between(now, event.begin).toMinutes() < 60) {
        return "${event.title.trim().take(24)} ${hm(event.begin)}"
    }
    if (sun != null && now.isBefore(sun.set) && !now.isBefore(sun.set.minusHours(1))) return "sunset ${hm(sun.set)}"
    if (alarm != null && (now.hour >= 22 || now.hour < 4) && alarm.isAfter(now) && Duration.between(now, alarm).toHours() < 24) {
        return "alarm ${hm(alarm)}"
    }
    return null
}

/** One day-sheet line: what, then its value (muted). */
data class DayLine(val label: String, val value: String)

/**
 * The day sheet behind `day` (idea I1): the non-urgent whole, text only, one screen. Lines
 * without anything to say are left out; the weather credit is the caller's (Open-Meteo, CC BY 4.0).
 */
fun daySheet(
    now: LocalDateTime,
    weather: Weather?,
    placeSet: Boolean,
    sun: SunTimes?,
    event: CalEvent?,
    alarm: LocalDateTime?,
    diary: DiaryState?,
    memories: List<Memory>,
    locale: Locale = Locale.getDefault(),
): List<DayLine> {
    val out = ArrayList<DayLine>()
    val today = now.toLocalDate()
    out += DayLine(today.dayOfWeek.getDisplayName(TextStyle.FULL, locale), "${today.dayOfMonth} ${today.month.getDisplayName(TextStyle.SHORT, locale)}")
    if (!placeSet) {
        out += DayLine("Weather", "set a city in Moss settings")
    } else if (weather == null) {
        out += DayLine("Weather", "not fetched yet")
    } else {
        val notes = notables(weather, now)
        listOfNotNull(nowWords(weather)?.let { "now $it" }, rangeWords(weather, today)).joinToString(" · ").takeIf { it.isNotEmpty() }?.let { out += DayLine("Today", it) }
        notes.filter { !it.tomorrow && it.kind != WeatherKind.DUST }.takeIf { it.isNotEmpty() }?.let { n -> out += DayLine("Later", n.joinToString(" · ") { it.text }) }
        listOfNotNull(rangeWords(weather, today.plusDays(1)), notes.firstOrNull { it.tomorrow && it.kind != WeatherKind.DUST }?.text)
            .joinToString(" · ").takeIf { it.isNotEmpty() }?.let { out += DayLine("Tomorrow", it) }
        if (weather.air.isNotEmpty()) {
            out += DayLine("Air", notes.filter { it.kind == WeatherKind.DUST }.joinToString(" · ") { it.text }.ifEmpty { "no dust" })
        }
    }
    sun?.let { out += DayLine("Sun", "sunrise ${hm(it.rise)} · sunset ${hm(it.set)}") }
    val next = listOfNotNull(
        event?.takeIf { it.begin.isAfter(now) && it.begin.toLocalDate() == today }?.let { "${it.title.trim().take(24)} ${hm(it.begin)}" },
        alarm?.takeIf { it.isAfter(now) && Duration.between(now, alarm).toHours() < 24 }?.let { "alarm ${hm(it)}" },
    )
    if (next.isNotEmpty()) out += DayLine("Next", next.joinToString(" · "))
    diary?.let { out += DayLine("Diary", if (it.writtenToday) "written today" else "nothing written yet") }
    memoryText(memories)?.let { out += DayLine("Photos", it) }
    return out
}
