package nixconf.moss.data

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

private fun obj(body: String): JsonObject? = try {
    Json.parseToJsonElement(body) as? JsonObject
} catch (e: Exception) {
    null
}

/** Whether any network is a VPN (Tailscale, the only one on this phone); null when unknown. */
fun vpnUp(cm: ConnectivityManager): Boolean? = try {
    cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
} catch (e: SecurityException) {
    null
}

/** Syncthing's GET /rest/db/completion: behind when below 100 %. */
fun parseSyncBehind(body: String): Boolean? =
    (obj(body)?.get("completion") as? JsonPrimitive)?.doubleOrNull?.let { it < 100.0 }

/** peacelily's resident models (ai-server.nix residentModels): loaded always, so not "warm". */
val RESIDENT_MODELS = setOf("qwen3-embedding:0.6b", "qwen3-reranker:0.6b", "qwen3.5:4b")

/** llama-swap's GET /running: true when a chat or coding model (not a resident) is loaded. */
fun parseModelsLoaded(body: String): Boolean? {
    val running = obj(body)?.get("running") as? JsonArray ?: return null
    return running.any { m ->
        val name = ((m as? JsonObject)?.get("model") as? JsonPrimitive)?.content
        name != null && name !in RESIDENT_MODELS
    }
}

/** One small GET with a short timeout; null on any failure. */
suspend fun get(http: OkHttpClient, url: String, headers: Map<String, String> = emptyMap(), timeoutSeconds: Long = 3): String? =
    withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            http.newBuilder().callTimeout(timeoutSeconds, TimeUnit.SECONDS).build().newCall(req).execute().use {
                if (it.isSuccessful) it.body?.string() else null
            }
        } catch (e: java.io.IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }
