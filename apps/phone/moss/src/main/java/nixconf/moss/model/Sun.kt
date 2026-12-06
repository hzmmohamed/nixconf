package nixconf.moss.model

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

/** A place for weather and sun times: typed once in settings, rounded to 0.1° (decision 20B). */
data class Place(val name: String, val lat: Double, val lon: Double)

/** About 10 km: what Moss stores and sends, never more. */
fun round01(v: Double): Double = Math.round(v * 10.0) / 10.0

/** "52.5, 13.4" typed instead of a name; null when it isn't a pair of coordinates. */
fun parseCoordinates(s: String): Pair<Double, Double>? {
    val parts = s.split(',', ' ').filter { it.isNotBlank() }
    if (parts.size != 2) return null
    val lat = parts[0].toDoubleOrNull() ?: return null
    val lon = parts[1].toDoubleOrNull() ?: return null
    if (abs(lat) > 90 || abs(lon) > 180) return null
    return round01(lat) to round01(lon)
}

/** Sunrise and sunset of one day, local times; null fields where the sun doesn't rise or set. */
data class SunTimes(val rise: LocalDateTime, val set: LocalDateTime) {
    val dayMinutes get() = java.time.Duration.between(rise, set).toMinutes()
}

/**
 * Sunrise and sunset for [date] at a place (the sunrise equation, ±2 min away from the poles),
 * computed on the phone: no network (decision 21A, idea W3). Null in polar day or night.
 */
fun sunTimes(date: LocalDate, lat: Double, lon: Double, zone: ZoneId): SunTimes? {
    val rad = Math.PI / 180
    val n = (date.toEpochDay() - 10957).toDouble() + 0.0008
    val jStar = n - lon / 360.0
    val m = ((357.5291 + 0.98560028 * jStar) % 360 + 360) % 360
    val c = 1.9148 * sin(m * rad) + 0.02 * sin(2 * m * rad) + 0.0003 * sin(3 * m * rad)
    val lambda = ((m + c + 180 + 102.9372) % 360 + 360) % 360
    val transit = 2451545.0 + jStar + 0.0053 * sin(m * rad) - 0.0069 * sin(2 * lambda * rad)
    val decl = asin(sin(lambda * rad) * sin(23.4397 * rad))
    val cosW = (sin(-0.833 * rad) - sin(lat * rad) * sin(decl)) / (cos(lat * rad) * cos(decl))
    if (cosW < -1 || cosW > 1) return null
    val w = acos(cosW) / rad
    fun local(j: Double) = LocalDateTime.ofInstant(Instant.ofEpochMilli(((j - 2440587.5) * 86_400_000.0).toLong()), zone)
    return SunTimes(local(transit - w / 360.0), local(transit + w / 360.0))
}

/** The paper's tone by the sun (decision 21A): a touch cooler after sunrise, warmer before sunset, darker at night. */
enum class SunTone { DAY, MORNING, LOW, NIGHT }

fun sunTone(now: LocalDateTime, sun: SunTimes?): SunTone {
    sun ?: return SunTone.DAY
    return when {
        now.isBefore(sun.rise) -> SunTone.NIGHT
        now.isBefore(sun.rise.plusHours(2)) -> SunTone.MORNING
        now.isBefore(sun.set.minusHours(1)) -> SunTone.DAY
        now.isBefore(sun.set.plusMinutes(30)) -> SunTone.LOW
        else -> SunTone.NIGHT
    }
}

/**
 * How much of which palette role the surface takes in each tone (design/_kit/paper.css
 * `.sun-*`): mixes of existing roles only, no new colour. Lighter than the kit's mockup mixes
 * so light paper stays inside the legibility band (surfaceContainerLow to surface) that
 * Backdrop's backgrounds keep to (SunTest checks it against the generated palettes). Night
 * darkens only light paper; dark paper is dark already (the inverse surface would lighten it).
 */
enum class Tint { INFO, WARNING, INVERSE }

fun sunTint(tone: SunTone, dark: Boolean): Pair<Tint, Float>? = when (tone) {
    SunTone.DAY -> null
    SunTone.MORNING -> Tint.INFO to 0.03f
    SunTone.LOW -> Tint.WARNING to 0.05f
    SunTone.NIGHT -> if (dark) null else Tint.INVERSE to 0.05f
}

/** sRGB channel mix, as CSS color-mix(in srgb): [t] of [b] into [a]. */
fun mixRgb(a: Int, b: Int, t: Float): Int {
    fun ch(c: Int, s: Int) = (c shr s) and 0xff
    fun m(s: Int) = Math.round(ch(a, s) * (1 - t) + ch(b, s) * t)
    return (0xff shl 24) or (m(16) shl 16) or (m(8) shl 8) or m(0)
}

/** WCAG 2.2 contrast of two opaque colours. */
fun contrast(a: Int, b: Int): Double {
    fun lin(c: Int): Double {
        val s = c / 255.0
        return if (s <= 0.04045) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
    }
    fun lum(x: Int) = 0.2126 * lin((x shr 16) and 0xff) + 0.7152 * lin((x shr 8) and 0xff) + 0.0722 * lin(x and 0xff)
    val (hi, lo) = listOf(lum(a), lum(b)).sortedDescending()
    return (hi + 0.05) / (lo + 0.05)
}

/** "sunrise 06:31 · sunset 16:54 · 10h23 of day", the typed `sun` (idea I3). */
fun sunLine(sun: SunTimes?): String {
    sun ?: return "no sunrise or sunset today"
    val d = sun.dayMinutes
    return "sunrise ${hm(sun.rise)} · sunset ${hm(sun.set)} · ${d / 60}h${"%02d".format(d % 60)} of day"
}

internal fun hm(t: LocalDateTime) = "%02d:%02d".format(t.hour, t.minute)
