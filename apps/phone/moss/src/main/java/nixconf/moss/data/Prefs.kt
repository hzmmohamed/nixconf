package nixconf.moss.data

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.Locale
import nixconf.moss.model.Binding
import nixconf.moss.model.ClockSchedule
import nixconf.moss.model.bindingsFromJson
import nixconf.moss.model.bindingsToJson
import nixconf.moss.model.defaultWorkdays

/** Moss's settings and memory, on this phone only (no backup: data_extraction_rules). */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("moss", Context.MODE_PRIVATE)

    var favourites: List<String>
        get() = p.getString("favourites", null)?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList()
        set(v) = p.edit().putString("favourites", v.joinToString("\n")).apply()

    var hidden: Set<String>
        get() = p.getStringSet("hidden", emptySet())!!.toSet()
        set(v) = p.edit().putStringSet("hidden", v).apply()

    var frecency: String
        get() = p.getString("frecency", "{}")!!
        set(v) = p.edit().putString("frecency", v).apply()

    var bindings: List<Binding>
        get() = bindingsFromJson(p.getString("bindings", "[]")!!)
        set(v) = p.edit().putString("bindings", bindingsToJson(v)).apply()

    var gestureFeedback: nixconf.moss.model.GestureFeedback
        get() = nixconf.moss.model.GestureFeedback.parse(p.getString("gestureFeedback", null))
        set(v) = p.edit().putString("gestureFeedback", v.name).apply()

    var aliases: Map<String, String>
        get() = p.getString("aliases", null)?.lines()?.mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }?.toMap() ?: emptyMap()
        set(v) = p.edit().putString("aliases", v.entries.joinToString("\n") { "${it.key}\t${it.value}" }).apply()

    var background: nixconf.moss.model.Background
        get() = nixconf.moss.model.Background.parse(p.getString("background", null))
        set(v) = p.edit().putString("background", v.name).apply()

    var searchKinds: Set<nixconf.moss.model.SearchKind>
        get() = nixconf.moss.model.SearchKind.parse(p.getStringSet("searchKinds", null))
        set(v) = p.edit().putStringSet("searchKinds", v.map { it.name }.toSet()).apply()

    /** Folder trees picked for file search (content:// tree URIs). */
    var fileFolders: List<String>
        get() = p.getString("fileFolders", null)?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList()
        set(v) = p.edit().putString("fileFolders", v.joinToString("\n")).apply()

    /** The brightness setting's top, learned from the system slider; 0 = not learned. */
    var brightnessMax: Int
        get() = p.getInt("brightnessMax", 0)
        set(v) = p.edit().putInt("brightnessMax", v).apply()

    /** Agent notifications (AgentPushService): on by default. */
    var agentPushes: Boolean
        get() = p.getBoolean("agentPushes", true)
        set(v) = p.edit().putBoolean("agentPushes", v).apply()

    /** The listener's memory: the last ntfy message ids shown, and the server time read through. */
    var pushSeen: List<String>
        get() = p.getString("pushSeen", null)?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList()
        set(v) = p.edit().putString("pushSeen", v.joinToString("\n")).apply()
    var pushThrough: Long?
        get() = p.getLong("pushThrough", -1L).takeIf { it >= 0 }
        set(v) = p.edit().putLong("pushThrough", v ?: -1L).apply()

    var syncthingKey: String
        get() = p.getString("syncthingKey", "")!!
        set(v) = p.edit().putString("syncthingKey", v.trim()).apply()

    var clock: ClockSchedule
        get() {
            val days = p.getString("clockDays", null)?.split(',')?.mapNotNull { runCatching { DayOfWeek.valueOf(it) }.getOrNull() }?.toSet()
            return ClockSchedule(
                from = LocalTime.ofSecondOfDay(p.getInt("clockFrom", 9 * 3600).toLong()),
                to = LocalTime.ofSecondOfDay(p.getInt("clockTo", 17 * 3600).toLong()),
                days = days ?: defaultWorkdays(Locale.getDefault()),
            )
        }
        set(v) = p.edit()
            .putInt("clockFrom", v.from.toSecondOfDay())
            .putInt("clockTo", v.to.toSecondOfDay())
            .putString("clockDays", v.days.joinToString(",") { it.name })
            .apply()

    // ---- ambient (design/moss-ambient): the place, weather cache, memories, rests ----

    /** The place for weather and sun times, rounded to 0.1°; null until the user types a city. */
    var place: nixconf.moss.model.Place?
        get() {
            val name = p.getString("placeName", null) ?: return null
            if (!p.contains("placeLat")) return null
            return nixconf.moss.model.Place(name, p.getFloat("placeLat", 0f).toDouble(), p.getFloat("placeLon", 0f).toDouble())
        }
        set(v) {
            val e = p.edit()
            if (v == null) {
                e.remove("placeName").remove("placeLat").remove("placeLon")
            } else {
                e.putString("placeName", v.name)
                    .putFloat("placeLat", nixconf.moss.model.round01(v.lat).toFloat())
                    .putFloat("placeLon", nixconf.moss.model.round01(v.lon).toFloat())
            }
            // A new place: the old weather says nothing about it.
            e.remove("forecastBody").remove("airBody").remove("weatherAt").apply()
        }

    var weatherOnHome: nixconf.moss.model.WeatherOnHome
        get() = nixconf.moss.model.WeatherOnHome.parse(p.getString("weatherOnHome", null))
        set(v) = p.edit().putString("weatherOnHome", v.name).apply()

    /** Paper follows the sun (decision 21A): on by default once a place is set. */
    var sunPaper: Boolean
        get() = p.getBoolean("sunPaper", true)
        set(v) = p.edit().putBoolean("sunPaper", v).apply()

    /** The cached Open-Meteo answers (raw) and when they were fetched (ms; 0 = never). */
    var forecastBody: String?
        get() = p.getString("forecastBody", null)
        set(v) = p.edit().putString("forecastBody", v).apply()
    var airBody: String?
        get() = p.getString("airBody", null)
        set(v) = p.edit().putString("airBody", v).apply()
    var weatherAt: Long
        get() = p.getLong("weatherAt", 0L)
        set(v) = p.edit().putLong("weatherAt", v).apply()

    /** Immich API key with memory.read only, for "on this day" (counts only). */
    var immichKey: String
        get() = p.getString("immichKey", "")!!
        set(v) = p.edit().putString("immichKey", v.trim()).apply()

    /** Today's memories as "year:count" pairs, and the day they're for (epoch day). */
    var memories: Pair<Long, List<nixconf.moss.model.Memory>>?
        get() {
            if (!p.contains("memoriesDay")) return null
            val list = p.getString("memories", "")!!.split(',').mapNotNull { pair ->
                pair.split(':').takeIf { it.size == 2 }?.let { (y, n) -> y.toIntOrNull()?.let { yy -> n.toIntOrNull()?.let { nixconf.moss.model.Memory(yy, it) } } }
            }
            return p.getLong("memoriesDay", 0L) to list
        }
        set(v) = if (v == null) {
            p.edit().remove("memoriesDay").remove("memories").apply()
        } else {
            p.edit().putLong("memoriesDay", v.first).putString("memories", v.second.joinToString(",") { "${it.year}:${it.photos}" }).apply()
        }

    /** The day the memory line was tapped (it's done for that day). */
    var memoryDone: java.time.LocalDate?
        get() = p.getLong("memoryDone", Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }?.let(java.time.LocalDate::ofEpochDay)
        set(v) = p.edit().putLong("memoryDone", v?.toEpochDay() ?: Long.MIN_VALUE).apply()

    /** Calendars switched off in Settings (CalendarInfo.key); every other visible one counts. */
    var calendarsOff: Set<String>
        get() = p.getStringSet("calendarsOff", emptySet())!!.toSet()
        set(v) = p.edit().putStringSet("calendarsOff", v).apply()

    /** Human-line kinds swiped away ("not today"), until (inclusive) that day. */
    var resting: Map<nixconf.moss.model.HumanKind, java.time.LocalDate>
        get() = nixconf.moss.model.HumanKind.entries.mapNotNull { k ->
            p.getLong("rest_${k.name}", Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }?.let { k to java.time.LocalDate.ofEpochDay(it) }
        }.toMap()
        set(v) {
            val e = p.edit()
            nixconf.moss.model.HumanKind.entries.forEach { k -> v[k]?.let { e.putLong("rest_${k.name}", it.toEpochDay()) } ?: e.remove("rest_${k.name}") }
            e.apply()
        }
}
