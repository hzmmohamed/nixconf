package nixconf.core.fleet

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * butternut's POST /wake/<host> next to its /routes (modules/nixos/features/data-usage/routes.py):
 * a magic packet to a registry host with a MAC, for the registry's phones only.
 */
fun wakeUrl(routesUrl: String, host: String): String? =
    routesUrl.takeIf { it.endsWith("/routes") }?.let { it.removeSuffix("/routes") + "/wake/" + host }

/** True when butternut sent the packet (202) or the host was up already (200). */
suspend fun postWake(http: OkHttpClient, url: String, timeoutSeconds: Long = 10): Boolean = withContext(Dispatchers.IO) {
    val client = http.newBuilder().callTimeout(timeoutSeconds, TimeUnit.SECONDS).build()
    try {
        client.newCall(Request.Builder().url(url).post(ByteArray(0).toRequestBody()).build()).execute().use { it.isSuccessful }
    } catch (e: java.io.IOException) {
        false
    }
}
