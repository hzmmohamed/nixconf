package nixconf.moss.model

import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Places here are well-known cities, never the user's own (the city stays off the public repo).
class SunTest {
    private val london = ZoneId.of("Europe/London")

    private fun near(expected: String, actual: LocalDateTime) {
        val (h, m) = expected.split(':').map { it.toInt() }
        val diff = abs(actual.hour * 60 + actual.minute - (h * 60 + m))
        assertTrue("expected ~$expected, got ${hm(actual)}", diff <= 3)
    }

    @Test
    fun londonMidsummerAndMidwinter() {
        val june = sunTimes(LocalDate.of(2026, 6, 21), 51.5, -0.1, london)!!
        near("04:43", june.rise)
        near("21:21", june.set)
        val dec = sunTimes(LocalDate.of(2026, 12, 21), 51.5, -0.1, london)!!
        near("08:04", dec.rise)
        near("15:53", dec.set)
    }

    @Test
    fun polarNightHasNoSunrise() {
        assertNull(sunTimes(LocalDate.of(2026, 12, 21), 69.6, 18.9, ZoneId.of("Europe/Oslo")))
    }

    @Test
    fun coordinatesRoundToATenth() {
        assertEquals(51.5 to -0.1, parseCoordinates("51.5074, -0.1278"))
        assertEquals(51.5 to -0.1, parseCoordinates("51.51 -0.12"))
        assertNull(parseCoordinates("London"))
        assertNull(parseCoordinates("91, 0"))
    }

    private val sun = SunTimes(LocalDateTime.of(2026, 12, 6, 6, 30), LocalDateTime.of(2026, 12, 6, 16, 54))
    private fun at(h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, 6, h, m)

    @Test
    fun toneFollowsTheSun() {
        assertEquals(SunTone.NIGHT, sunTone(at(5), sun))
        assertEquals(SunTone.MORNING, sunTone(at(7), sun))
        assertEquals(SunTone.DAY, sunTone(at(12), sun))
        assertEquals(SunTone.LOW, sunTone(at(16), sun))
        assertEquals(SunTone.LOW, sunTone(at(17, 20), sun))
        assertEquals(SunTone.NIGHT, sunTone(at(17, 30), sun))
        assertEquals(SunTone.DAY, sunTone(at(23), null))
    }

    @Test
    fun darkPaperStaysAtNight() {
        assertNull(sunTint(SunTone.NIGHT, dark = true))
        assertNull(sunTint(SunTone.DAY, dark = false))
    }

    @Test
    fun sunLineSaysTheDay() {
        assertEquals("sunrise 06:30 · sunset 16:54 · 10h24 of day", sunLine(sun))
    }

    private fun palette(path: String): Map<String, Int> = Regex("""<color name="paper_(\w+)">#([0-9a-fA-F]{6})</color>""")
        .findAll(File(path).readText()).associate { it.groupValues[1] to it.groupValues[2].toInt(16) }

    private fun lum(x: Int): Double {
        fun lin(c: Int) = (c / 255.0).let { if (it <= 0.04045) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        return 0.2126 * lin((x shr 16) and 0xff) + 0.7152 * lin((x shr 8) and 0xff) + 0.0722 * lin(x and 0xff)
    }

    /**
     * Decision 21A: the tinted papers stay inside the paper system's contrast contract
     * (extra/theme-palette.py CONTRACT, the surfaceContainerLow tier: text 4.5:1, faint and ink
     * 3:1). Light paper also stays inside the legibility band, between surfaceContainerLow and
     * surface, as Backdrop's backgrounds do; dark paper keeps fg at 7:1.
     */
    @Test
    fun tintedPaperKeepsTheContrastContract() {
        for (dark in listOf(false, true)) {
            val dir = if (dark) "values-night" else "values"
            val p = palette("../core/src/main/res/$dir/palette.xml") + palette("src/main/res/$dir/palette.xml")
            for (tone in SunTone.entries) {
                val (tint, t) = sunTint(tone, dark) ?: continue
                val with = when (tint) {
                    Tint.INFO -> p.getValue("info")
                    Tint.WARNING -> p.getValue("warning")
                    Tint.INVERSE -> p.getValue("inverse_surface")
                }
                val paper = mixRgb(p.getValue("surface"), with, t)
                val fgMin = if (dark) 7.0 else 4.5
                for ((role, min) in listOf("fg" to fgMin, "fg_muted" to 4.5, "warning" to 4.5, "error" to 4.5, "fg_faint" to 3.0, "accent" to 3.0)) {
                    val c = contrast(p.getValue(role), paper)
                    assertTrue("$role on $tone paper (dark=$dark): ${"%.2f".format(c)} < $min", c >= min)
                }
                if (!dark) {
                    val l = lum(paper)
                    assertTrue("$tone paper leaves the band", l >= lum(p.getValue("surface_container_low")) && l <= lum(p.getValue("surface")))
                }
            }
        }
    }
}
