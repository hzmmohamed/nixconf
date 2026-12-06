package nixconf.moss.data

import java.time.LocalDate
import java.time.LocalDateTime
import nixconf.moss.model.Memory
import nixconf.moss.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Made-up answers in the services' shapes; the places are well-known cities, not the user's.
class AmbientSourcesTest {
    @Test
    fun forecastParses() {
        val body = """
            {"latitude":51.5,"longitude":-0.1,"current":{"time":"2026-12-06T09:00","temperature_2m":17.2,"weather_code":2},
             "hourly":{"time":["2026-12-06T09:00","2026-12-06T10:00"],"temperature_2m":[17.2,18.0],"precipitation":[0.0,1.2],
                       "precipitation_probability":[5,70],"weather_code":[2,61],"wind_speed_10m":[12.0,null]},
             "daily":{"time":["2026-12-05","2026-12-06"],"temperature_2m_max":[20.1,22.0],"temperature_2m_min":[12.0,13.5],"weather_code":[0,61]}}
        """
        val w = parseForecast(body, 42)!!
        assertEquals(42L, w.fetchedAt)
        assertEquals(17.2, w.nowTemp)
        assertEquals(2, w.nowCode)
        assertEquals(2, w.hours.size)
        assertEquals(LocalDateTime.of(2026, 12, 6, 10, 0), w.hours[1].at)
        assertEquals(1.2, w.hours[1].rainMm)
        assertEquals(70, w.hours[1].rainProb)
        assertNull(w.hours[1].wind)
        assertEquals(LocalDate.of(2026, 12, 5), w.days[0].date)
        assertEquals(13.5, w.days[1].min)
    }

    @Test
    fun nonsenseIsNull() {
        assertNull(parseForecast("<html>", 0))
        assertNull(parseForecast("""{"error":true,"reason":"bad"}""", 0))
        assertTrue(parseAir("[]").isEmpty())
    }

    @Test
    fun airParses() {
        val a = parseAir("""{"hourly":{"time":["2026-12-06T12:00"],"dust":[310.0],"pm10":[420.5]}}""")
        assertEquals(310.0, a.single().dust)
        assertEquals(420.5, a.single().pm10)
    }

    @Test
    fun geocodeRoundsToATenth() {
        val p = parseGeocode("""{"results":[{"name":"London","latitude":51.50853,"longitude":-0.12574,"country":"United Kingdom"}]}""")
        assertEquals(Place("London, United Kingdom", 51.5, -0.1), p)
        assertNull(parseGeocode("""{"generationtime_ms":0.2}"""))
    }

    @Test
    fun urlsCarryOnlyRoundedCoordinates() {
        val p = Place("x", 51.50853, -0.12574)
        assertTrue(forecastUrl(p).contains("latitude=51.5&longitude=-0.1&"))
        assertTrue(airUrl(p).startsWith("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=51.5&longitude=-0.1&hourly=dust,pm10"))
        assertTrue(forecastUrl(p).contains("past_days=7"))
        assertEquals("https://geocoding-api.open-meteo.com/v1/search?count=1&format=json&name=New+York", geocodeUrl(" New York "))
    }

    @Test
    fun memoriesCountOnly() {
        val body = """
            [{"id":"a","type":"on_this_day","data":{"year":2023},"assets":[{"id":"1"},{"id":"2"}],"isSaved":false},
             {"id":"b","type":"on_this_day","data":{"year":2021},"assets":[{"id":"3"}]},
             {"id":"c","type":"birthday","data":{"year":2020,"personName":"x"},"assets":[{"id":"4"}]}]
        """
        assertEquals(listOf(Memory(2023, 2), Memory(2021, 1)), parseMemories(body))
        assertNull(parseMemories("""{"message":"Unauthorized"}"""))
        assertEquals("https://photos.example/api/memories?type=on_this_day&for=2026-12-06", memoriesUrl("https://photos.example/", LocalDate.of(2026, 12, 6)))
    }
}
