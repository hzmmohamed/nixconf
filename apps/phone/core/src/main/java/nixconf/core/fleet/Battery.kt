package nixconf.core.fleet

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient

/** A host's power as its battery endpoint reports it (features/battery-notify, `serve`). */
data class BatteryState(val onAc: Boolean, val percent: Int?)

/** `{"pct", "minutes", "on_battery", "host", "shutdown"}`; null without `on_battery`. */
fun parseBattery(body: String): BatteryState? {
    val root = parseObject(body) ?: return null
    val onBattery = (root["on_battery"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: return null
    return BatteryState(onAc = !onBattery, percent = (root["pct"] as? JsonPrimitive)?.intOrNull)
}

/** A host's `battery` service (:7655/battery, trusted networks only). */
class BatteryClient(private val http: OkHttpClient, private val url: String, private val timeoutSeconds: Long = 5) {
    suspend fun fetch(): BatteryState? = getJson(http, url, timeoutSeconds, ::parseBattery)
}
