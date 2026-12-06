package nixconf.moss.model

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** One forecast hour (Open-Meteo hourly, local time of the place). Null = not in the answer. */
data class HourWeather(
    val at: LocalDateTime,
    val temp: Double? = null,
    val rainMm: Double? = null,
    val rainProb: Int? = null,
    val code: Int? = null,
    val wind: Double? = null,
)

/** One day: the trailing week (past_days) gives "normal", today and tomorrow the ranges. */
data class DayWeather(val date: LocalDate, val max: Double?, val min: Double?, val code: Int? = null)

/** One air-quality hour (Open-Meteo air quality, CAMS): dust and PM10 in µg/m³. */
data class AirHour(val at: LocalDateTime, val dust: Double?, val pm10: Double?)

/** The cached weather of the place (decision 20B): fetched on home show when older than an hour. */
data class Weather(
    val fetchedAt: Long,
    val nowTemp: Double?,
    val nowCode: Int?,
    val hours: List<HourWeather>,
    val days: List<DayWeather>,
    val air: List<AirHour> = emptyList(),
)

/** Older than this, the cache is refetched when home shows (never in the background). */
const val WEATHER_TTL_MS = 3_600_000L

/** Older than this, the cache says nothing on home (a day-old "rain by 15:00" misleads). */
const val WEATHER_STALE_MS = 6 * 3_600_000L

enum class WeatherKind { DUST, RAIN, HEAT, COLD, WIND }

/** Something worth a line: [text] says what and when, [severe] colours it (warning). */
data class Notable(val kind: WeatherKind, val text: String, val severe: Boolean, val tomorrow: Boolean)

/**
 * Thresholds (decision 22, "open: tune against real days"): any rain, ±6° on the trailing
 * week, wind above 40 km/h, dust/PM10 levels. Severe: 40° and over, heavy dust.
 */
object Thresholds {
    const val RAIN_MM = 0.3
    const val RAIN_PROB = 60
    const val JUMP = 6.0
    const val HOT = 40.0
    const val WIND = 40.0
    const val DUST = 150.0
    const val PM10 = 250.0
    const val DUST_SEVERE = 500.0
    const val PM10_SEVERE = 600.0
    /** Fewer past days than this: no "normal" yet, so no ±6° rule (40° still counts). */
    const val MIN_PAST_DAYS = 3
}

private fun HourWeather.wet() = (rainMm ?: 0.0) >= Thresholds.RAIN_MM || (rainProb ?: 0) >= Thresholds.RAIN_PROB
private fun AirHour.dusty() = (dust ?: 0.0) >= Thresholds.DUST || (pm10 ?: 0.0) >= Thresholds.PM10
private fun AirHour.heavy() = (dust ?: 0.0) >= Thresholds.DUST_SEVERE || (pm10 ?: 0.0) >= Thresholds.PM10_SEVERE

/** "noon" or "15:00". */
internal fun hourWord(t: LocalDateTime) = if (t.hour == 12) "noon" else "%02d:00".format(t.hour)

internal fun partOfDay(t: LocalDateTime) = when (t.hour) {
    in 5..11 -> "morning"
    in 12..16 -> "afternoon"
    in 17..21 -> "evening"
    else -> "night"
}

/** The trailing week's mean high and low (days before [today]); null until enough days are known. */
fun normal(days: List<DayWeather>, today: LocalDate): Pair<Double, Double>? {
    val past = days.filter { it.date.isBefore(today) && !it.date.isBefore(today.minusDays(7)) && it.max != null && it.min != null }
    if (past.size < Thresholds.MIN_PAST_DAYS) return null
    return past.map { it.max!! }.average() to past.map { it.min!! }.average()
}

/**
 * Today's notable weather in the hours left, then tomorrow's (idea W1, W2): silent on an
 * ordinary day. Severe ones first, then dust, rain, heat, cold, wind.
 */
fun notables(w: Weather, now: LocalDateTime): List<Notable> {
    val hour = now.truncatedTo(ChronoUnit.HOURS)
    val today = now.toLocalDate()
    val tomorrow = today.plusDays(1)
    val norm = normal(w.days, today)
    val left = w.hours.filter { !it.at.isBefore(hour) && it.at.toLocalDate() == today }
    val tonight = left + w.hours.filter { it.at.toLocalDate() == tomorrow && it.at.hour < 7 }
    val next = w.hours.filter { it.at.toLocalDate() == tomorrow }
    val airLeft = w.air.filter { !it.at.isBefore(hour) && it.at.toLocalDate() == today }
    val airNext = w.air.filter { it.at.toLocalDate() == tomorrow }
    val out = ArrayList<Notable>()

    fun dust(hours: List<AirHour>, tmr: Boolean) {
        val first = hours.firstOrNull { it.dusty() } ?: return
        val severe = hours.any { it.heavy() }
        val whenText = when {
            tmr -> "dust tomorrow from ${hourWord(first.at)}"
            !first.at.isAfter(hour) -> "dust now"
            else -> "dust from ${hourWord(first.at)}"
        }
        out += Notable(WeatherKind.DUST, if (severe) "$whenText · windows" else whenText, severe, tmr)
    }
    dust(airLeft, false)
    dust(airNext, true)

    left.firstOrNull { it.wet() }?.let { first ->
        val text = if (!first.at.isAfter(hour)) {
            left.firstOrNull { it.at.isAfter(first.at) && !it.wet() }?.let { "rain until ${hourWord(it.at)}" } ?: "rain all day"
        } else {
            "rain by ${hourWord(first.at)}"
        }
        out += Notable(WeatherKind.RAIN, text, false, false)
    }
    next.firstOrNull { it.wet() }?.let { out += Notable(WeatherKind.RAIN, "rain tomorrow ${partOfDay(it.at)}", false, true) }

    fun hot(t: Double) = t >= Thresholds.HOT || (norm != null && t >= norm.first + Thresholds.JUMP)
    left.filter { it.temp != null }.maxByOrNull { it.temp!! }?.takeIf { hot(it.temp!!) }?.let { h ->
        val t = h.temp!!
        val part = when (partOfDay(h.at)) {
            "night" -> "tonight"
            else -> "this ${partOfDay(h.at)}"
        }
        out += Notable(WeatherKind.HEAT, "${Math.round(t)}° $part", t >= Thresholds.HOT, false)
    }
    next.mapNotNull { it.temp }.maxOrNull()?.takeIf { hot(it) }?.let { t ->
        out += Notable(WeatherKind.HEAT, "${Math.round(t)}° tomorrow", t >= Thresholds.HOT, true)
    }

    if (norm != null) {
        tonight.mapNotNull { it.temp }.minOrNull()?.takeIf { it <= norm.second - Thresholds.JUMP }?.let { t ->
            out += Notable(WeatherKind.COLD, "cold night, ${Math.round(t)}°", false, false)
        }
        next.filter { it.at.hour >= 7 }.mapNotNull { it.temp }.minOrNull()?.takeIf { it <= norm.second - Thresholds.JUMP }?.let { t ->
            out += Notable(WeatherKind.COLD, "cold tomorrow, ${Math.round(t)}°", false, true)
        }
    }

    left.firstOrNull { (it.wind ?: 0.0) >= Thresholds.WIND }?.let { h ->
        out += Notable(WeatherKind.WIND, if (!h.at.isAfter(hour)) "windy now" else "windy from ${hourWord(h.at)}", false, false)
    }
    if (next.any { (it.wind ?: 0.0) >= Thresholds.WIND }) out += Notable(WeatherKind.WIND, "windy tomorrow", false, true)

    return out.sortedWith(compareBy({ !it.severe }, { it.tomorrow }, { it.kind.ordinal }))
}

/** WMO weather code in a word or two. */
fun weatherWord(code: Int?): String = when (code) {
    null -> ""
    0 -> "clear"
    1 -> "mostly clear"
    2 -> "partly cloudy"
    3 -> "cloudy"
    45, 48 -> "fog"
    in 51..57 -> "drizzle"
    in 61..67 -> "rain"
    in 71..77 -> "snow"
    in 80..82 -> "showers"
    85, 86 -> "snow showers"
    in 95..99 -> "storm"
    else -> ""
}

/** "19° clear": the current weather (19B's clock suffix, `w`, the day sheet). */
fun nowWords(w: Weather): String? {
    val t = w.nowTemp ?: return null
    return listOf("${Math.round(t)}°", weatherWord(w.nowCode)).filter { it.isNotEmpty() }.joinToString(" ")
}

/** "14–22°" for a day, if known. */
fun rangeWords(w: Weather, date: LocalDate): String? {
    val d = w.days.firstOrNull { it.date == date } ?: return null
    if (d.max == null || d.min == null) return null
    return "${Math.round(d.min)}–${Math.round(d.max)}°"
}

/** The typed `w` (idea I2): "now 19° clear · rain by 15:00 · tomorrow 14–22°". */
fun weatherLine(w: Weather?, now: LocalDateTime, nowMs: Long, placeSet: Boolean, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    if (!placeSet) return "weather: set a city in Moss settings"
    w ?: return "no weather yet: it comes when home shows"
    val today = now.toLocalDate()
    val notes = notables(w, now)
    val parts = ArrayList<String>()
    nowWords(w)?.let { parts += "now $it" }
    notes.firstOrNull { !it.tomorrow }?.let { parts += it.text } ?: rangeWords(w, today)?.let { parts += "today $it" }
    rangeWords(w, today.plusDays(1))?.let { parts += "tomorrow $it" }
    notes.firstOrNull { it.tomorrow }?.let { parts += it.text }
    if (nowMs - w.fetchedAt > WEATHER_TTL_MS) parts += "as of " + hm(LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(w.fetchedAt), zone))
    return parts.joinToString(" · ").ifEmpty { "no weather yet" }
}
