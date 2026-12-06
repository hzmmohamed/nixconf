package nixconf.moss.model

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Made-up weather only.
class WeatherTest {
    private val today = LocalDate.of(2026, 12, 6)
    private fun at(h: Int, day: Long = 0) = today.plusDays(day).atTime(h, 0)

    /** A mild week (20/12) and two plain days unless the test changes hours. */
    private fun weather(
        hours: (LocalDateTime) -> HourWeather = { HourWeather(it, temp = 16.0) },
        air: (LocalDateTime) -> AirHour? = { null },
        pastDays: Int = 7,
    ): Weather {
        val times = (0L until 48L).map { today.atStartOfDay().plusHours(it) }
        val hs = times.map(hours)
        val days = (1..pastDays).map { DayWeather(today.minusDays(it.toLong()), 20.0, 12.0) } +
            listOf(0L, 1L).map { d ->
                val t = hs.filter { it.at.toLocalDate() == today.plusDays(d) }.mapNotNull { it.temp }
                DayWeather(today.plusDays(d), t.maxOrNull(), t.minOrNull())
            }
        return Weather(0, 17.0, 0, hs, days, times.mapNotNull(air))
    }

    @Test
    fun ordinaryDayIsSilent() {
        assertEquals(emptyList<Notable>(), notables(weather(), at(9)))
    }

    @Test
    fun rainBy() {
        val w = weather({ HourWeather(it, temp = 16.0, rainMm = if (it == at(15)) 1.0 else 0.0) })
        assertEquals(listOf("rain by 15:00"), notables(w, at(9)).map { it.text })
    }

    @Test
    fun rainNowUntil() {
        val w = weather({ HourWeather(it, temp = 16.0, rainProb = if (it.toLocalDate() == today && it.hour in 8..10) 80 else 10) })
        assertEquals("rain until 11:00", notables(w, at(9, 0).plusMinutes(20)).single().text)
    }

    @Test
    fun rainTomorrowByPartOfDay() {
        val w = weather({ HourWeather(it, temp = 16.0, rainMm = if (it == at(9, 1)) 2.0 else 0.0) })
        assertEquals(Notable(WeatherKind.RAIN, "rain tomorrow morning", false, true), notables(w, at(19)).single())
    }

    @Test
    fun passedRainIsGone() {
        val w = weather({ HourWeather(it, temp = 16.0, rainMm = if (it == at(7)) 2.0 else 0.0) })
        assertEquals(emptyList<Notable>(), notables(w, at(9)))
    }

    @Test
    fun hotAgainstTheWeek() {
        val w = weather({ HourWeather(it, temp = if (it == at(14)) 27.0 else 16.0) })
        assertEquals(Notable(WeatherKind.HEAT, "27° this afternoon", false, false), notables(w, at(9)).single())
    }

    @Test
    fun fortyIsSevereEvenWithoutAWeek() {
        val w = weather({ HourWeather(it, temp = if (it == at(15)) 41.0 else 30.0) }, pastDays = 0)
        assertEquals(Notable(WeatherKind.HEAT, "41° this afternoon", true, false), notables(w, at(9)).first())
    }

    @Test
    fun noNormalNoJumpRule() {
        val w = weather({ HourWeather(it, temp = if (it == at(14)) 27.0 else 16.0) }, pastDays = 2)
        assertEquals(emptyList<Notable>(), notables(w, at(9)))
    }

    @Test
    fun coldNight() {
        val w = weather({ HourWeather(it, temp = if (it == at(3, 1)) 5.0 else 16.0) })
        assertEquals("cold night, 5°", notables(w, at(19)).single().text)
    }

    @Test
    fun windyFrom() {
        val w = weather({ HourWeather(it, temp = 16.0, wind = if (it.toLocalDate() == today && it.hour >= 14) 45.0 else 10.0) })
        assertEquals("windy from 14:00", notables(w, at(9)).single().text)
    }

    @Test
    fun dustFromNoonAndSevereFirst() {
        val w = weather(
            { HourWeather(it, temp = 16.0, rainMm = if (it == at(10)) 1.0 else 0.0) },
            { t -> AirHour(t, dust = if (t.toLocalDate() == today && t.hour >= 12) 700.0 else 20.0, pm10 = 40.0) },
        )
        val n = notables(w, at(9))
        assertEquals(Notable(WeatherKind.DUST, "dust from noon · windows", true, false), n.first())
        assertEquals("rain by 10:00", n[1].text)
    }

    @Test
    fun moderateDustTomorrow() {
        val w = weather(air = { t -> AirHour(t, dust = 20.0, pm10 = if (t == at(13, 1)) 300.0 else 40.0) })
        assertEquals(Notable(WeatherKind.DUST, "dust tomorrow from 13:00", false, true), notables(w, at(9)).single())
    }

    @Test
    fun typedW() {
        val w = weather({ HourWeather(it, temp = if (it.hour == 14) 22.0 else 14.0, rainMm = if (it.hour == 15) 1.0 else 0.0) })
        val now = at(9)
        val ms = now.toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals("now 17° clear · rain by 15:00 · tomorrow 14–22° · rain tomorrow afternoon",
            weatherLine(w.copy(fetchedAt = ms), now, ms, placeSet = true, zone = ZoneOffset.UTC))
        assertEquals("weather: set a city in Moss settings", weatherLine(null, now, ms, placeSet = false))
        assertTrue(weatherLine(w.copy(fetchedAt = ms - 2 * 3_600_000L), now, ms, true, ZoneOffset.UTC).endsWith("as of 07:00"))
    }

    @Test
    fun codesInWords() {
        assertEquals("clear", weatherWord(0))
        assertEquals("rain", weatherWord(63))
        assertEquals("storm", weatherWord(95))
        assertEquals("19° partly cloudy", nowWords(Weather(0, 19.4, 2, emptyList(), emptyList())))
    }
}
