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
}
