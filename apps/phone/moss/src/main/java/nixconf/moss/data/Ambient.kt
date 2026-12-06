package nixconf.moss.data

import android.Manifest
import android.app.AlarmManager
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import nixconf.moss.model.AirHour
import nixconf.moss.model.CalRow
import nixconf.moss.model.CalendarInfo
import nixconf.moss.model.DayWeather
import nixconf.moss.model.DiaryState
import nixconf.moss.model.HourWeather
import nixconf.moss.model.Memory
import nixconf.moss.model.Place
import nixconf.moss.model.Weather
import nixconf.moss.model.calendarKey
import nixconf.moss.model.round01

// Weather (decision 20B): the phone asks Open-Meteo directly, no key, with coordinates rounded
// to 0.1°, only when home shows and the cache is older than an hour. Data CC BY 4.0, credited
// in the day sheet and Settings. Nothing here runs in the background.

/** The credit Open-Meteo's licence asks for, shown in the day sheet and Settings. */
const val WEATHER_CREDIT = "Weather: Open-Meteo, CC BY 4.0"

private fun coords(p: Place) = String.format(Locale.ROOT, "latitude=%.1f&longitude=%.1f", round01(p.lat), round01(p.lon))

/** Forecast: now, 2 days of hours and days, and the past week for "normal". */
fun forecastUrl(p: Place) = "https://api.open-meteo.com/v1/forecast?${coords(p)}" +
    "&current=temperature_2m,weather_code" +
    "&hourly=temperature_2m,precipitation,precipitation_probability,weather_code,wind_speed_10m" +
    "&daily=temperature_2m_max,temperature_2m_min,weather_code" +
    "&timezone=auto&past_days=7&forecast_days=2"

/** Air quality (CAMS): dust and PM10, today and tomorrow. */
fun airUrl(p: Place) = "https://air-quality-api.open-meteo.com/v1/air-quality?${coords(p)}&hourly=dust,pm10&timezone=auto&forecast_days=2"

/** Typed city → coordinates, once, when the city is saved in Settings. */
fun geocodeUrl(name: String) = "https://geocoding-api.open-meteo.com/v1/search?count=1&format=json&name=" + java.net.URLEncoder.encode(name.trim(), "UTF-8")

private fun obj(body: String): JsonObject? = try {
    Json.parseToJsonElement(body) as? JsonObject
} catch (e: Exception) {
    null
}

private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
private fun JsonElement?.arr(): List<JsonElement> = (this as? JsonArray).orEmpty()
private fun time(e: JsonElement?): LocalDateTime? = (e as? JsonPrimitive)?.content?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
private fun date(e: JsonElement?): LocalDate? = (e as? JsonPrimitive)?.content?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

/** An Open-Meteo forecast answer; null when it isn't one. */
fun parseForecast(body: String, fetchedAt: Long): Weather? {
    val root = obj(body) ?: return null
    val cur = root["current"] as? JsonObject
    val h = root["hourly"] as? JsonObject ?: return null
    val times = h["time"].arr()
    fun col(k: String) = h[k].arr()
    val hours = times.mapIndexedNotNull { i, t ->
        val at = time(t) ?: return@mapIndexedNotNull null
        HourWeather(
            at,
            temp = col("temperature_2m").getOrNull(i).num(),
            rainMm = col("precipitation").getOrNull(i).num(),
            rainProb = col("precipitation_probability").getOrNull(i).num()?.toInt(),
            code = col("weather_code").getOrNull(i).num()?.toInt(),
            wind = col("wind_speed_10m").getOrNull(i).num(),
        )
    }
    val d = root["daily"] as? JsonObject
    val days = d?.get("time").arr().mapIndexedNotNull { i, t ->
        val day = date(t) ?: return@mapIndexedNotNull null
        DayWeather(day, d!!["temperature_2m_max"].arr().getOrNull(i).num(), d["temperature_2m_min"].arr().getOrNull(i).num(), d["weather_code"].arr().getOrNull(i).num()?.toInt())
    }
    return Weather(fetchedAt, cur?.get("temperature_2m").num(), cur?.get("weather_code").num()?.toInt(), hours, days)
}

/** An Open-Meteo air-quality answer: dust and PM10 by hour. */
fun parseAir(body: String): List<AirHour> {
    val h = obj(body)?.get("hourly") as? JsonObject ?: return emptyList()
    return h["time"].arr().mapIndexedNotNull { i, t ->
        val at = time(t) ?: return@mapIndexedNotNull null
        AirHour(at, h["dust"].arr().getOrNull(i).num(), h["pm10"].arr().getOrNull(i).num())
    }
}

/** The first geocoding result, rounded to 0.1° ("Name, Country"). */
fun parseGeocode(body: String): Place? {
    val r = obj(body)?.get("results").arr().firstOrNull() as? JsonObject ?: return null
    val lat = r["latitude"].num() ?: return null
    val lon = r["longitude"].num() ?: return null
    val name = listOfNotNull((r["name"] as? JsonPrimitive)?.content, (r["country"] as? JsonPrimitive)?.content).joinToString(", ")
    return Place(name, round01(lat), round01(lon))
}

// Immich "on this day" (decision 22): GET /api/memories?for=<date>&type=on_this_day with a
// read-only API key (permission memory.read), checked against Immich 3.4.2 (features/immich.nix).
// Moss keeps the year and how many assets, nothing else.

fun memoriesUrl(base: String, day: LocalDate) = base.trimEnd('/') + "/api/memories?type=on_this_day&for=$day"

fun parseMemories(body: String): List<Memory>? {
    val list = try {
        Json.parseToJsonElement(body) as? JsonArray
    } catch (e: Exception) {
        null
    } ?: return null
    return list.mapNotNull { m ->
        val o = m as? JsonObject ?: return@mapNotNull null
        if ((o["type"] as? JsonPrimitive)?.content != "on_this_day") return@mapNotNull null
        val year = ((o["data"] as? JsonObject)?.get("year") as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
        Memory(year, o["assets"].arr().size)
    }
}

// Grove's own state (decision 22): its signature-protected provider, never its notification.

/** Grove, then Grove α: the first that answers. */
val GROVE_PACKAGES = listOf("nixconf.grove", "nixconf.grove.alpha")

/** Whether today has an entry and when the daily nudge is set; null when Grove isn't there or won't say. */
fun readDiary(resolver: ContentResolver): DiaryState? {
    for (uri in GROVE_PACKAGES.map { Uri.parse("content://$it.state/today") }) {
        try {
            resolver.query(uri, null, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use
                val written = c.getInt(c.getColumnIndexOrThrow("written_today")) == 1
                val at = c.getColumnIndex("nudge_at").takeIf { it >= 0 && !c.isNull(it) }?.let { c.getString(it) }
                return DiaryState(written, at?.let { runCatching { LocalTime.parse(it) }.getOrNull() })
            }
        } catch (e: SecurityException) {
            // Signed with another key: Grove keeps its state to itself.
        } catch (e: IllegalArgumentException) {
        }
    }
    return null
}

// Calendar (idea P3): whatever syncs into Android's calendar provider (Google Calendar, Outlook
// with "Sync calendars" on), read on the phone only: no accounts, no network. The work profile's
// calendars come through ENTERPRISE_CONTENT_URI when its admin allows cross-profile calendar;
// otherwise that query throws or is empty and counts as none. The choices are model/Ambient.kt's.

private fun canReadCalendar(context: Context) = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

/** Each row of a query, mapped; a refused, missing or unshared provider (the work profile) is no rows. */
private fun <T> rows(resolver: ContentResolver, uri: Uri, projection: Array<String>, selection: String?, read: (android.database.Cursor) -> T): List<T> = try {
    resolver.query(uri, projection, selection, null, null)?.use { c -> buildList { while (c.moveToNext()) add(read(c)) } }.orEmpty()
} catch (e: Exception) {
    emptyList() // SecurityException, or a column the work profile doesn't share
}

/** Today's instances from both profiles, before Moss's filters; empty without the opt-in permission. */
fun readCalendarRows(context: Context, now: LocalDateTime, zone: ZoneId = ZoneId.systemDefault()): List<CalRow> {
    if (!canReadCalendar(context)) return emptyList()
    val today = now.toLocalDate()
    // Instances overlapping today; all-day ones (UTC midnight to midnight) are dated in the model.
    val from = today.atStartOfDay(zone).toInstant().toEpochMilli()
    val to = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    fun range(base: Uri) = base.buildUpon().also {
        android.content.ContentUris.appendId(it, from)
        android.content.ContentUris.appendId(it, to)
    }.build()
    fun read(base: Uri, work: Boolean): List<CalRow> {
        val cols = listOfNotNull(
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.STATUS,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS.takeIf { !work }, // not shared across profiles
            CalendarContract.Calendars.ACCOUNT_NAME.takeIf { !work }, // the Instances view joins its calendar
        ).toTypedArray()
        return rows(context.contentResolver, range(base), cols, "${CalendarContract.Instances.VISIBLE} = 1") { c ->
            val allDay = c.getInt(3) == 1
            val begin = Instant.ofEpochMilli(c.getLong(2))
            CalRow(
                calendar = calendarKey(c.getLong(0), if (work) null else c.getString(6), work),
                title = c.getString(1),
                begin = if (allDay) LocalDateTime.ofInstant(begin, java.time.ZoneOffset.UTC) else LocalDateTime.ofInstant(begin, zone),
                allDay = allDay,
                declined = !work && c.getInt(5) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED,
                cancelled = c.getInt(4) == CalendarContract.Events.STATUS_CANCELED,
            )
        }
    }
    return read(CalendarContract.Instances.CONTENT_URI, work = false) + read(CalendarContract.Instances.ENTERPRISE_CONTENT_URI, work = true)
}

/** The visible calendars of both profiles, for Settings. */
fun readCalendars(context: Context): List<CalendarInfo> {
    if (!canReadCalendar(context)) return emptyList()
    val visible = "${CalendarContract.Calendars.VISIBLE} = 1"
    val own = rows(
        context.contentResolver,
        CalendarContract.Calendars.CONTENT_URI,
        arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.ACCOUNT_NAME),
        visible,
    ) { c -> CalendarInfo(calendarKey(c.getLong(0), c.getString(2), work = false), c.getString(1) ?: "calendar", c.getString(2).orEmpty()) }
    val work = rows(
        context.contentResolver,
        CalendarContract.Calendars.ENTERPRISE_CONTENT_URI,
        arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME),
        visible,
    ) { c -> CalendarInfo(calendarKey(c.getLong(0), null, work = true), c.getString(1) ?: "calendar", "work profile") }
    return own + work
}

/** The next alarm the clock app set (no permission needed). */
fun readNextAlarm(context: Context, zone: ZoneId = ZoneId.systemDefault()): LocalDateTime? =
    context.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) }
