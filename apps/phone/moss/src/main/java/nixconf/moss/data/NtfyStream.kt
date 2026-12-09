package nixconf.moss.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import nixconf.moss.model.NtfyEvent
import nixconf.moss.model.parseNtfyLine
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The stream's client: ntfy sends a keepalive every ~45 s, so 2 min with no byte is a dead link
 * (a network change, a resume) and the read throws, as agent-ntfy-listen's --speed-time 120.
 */
fun ntfyClient(base: OkHttpClient = OkHttpClient()): OkHttpClient = base.newBuilder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(120, TimeUnit.SECONDS)
    .callTimeout(0, TimeUnit.SECONDS)
    .retryOnConnectionFailure(false)
    .build()

/**
 * Holds one `GET <topic>/json?since=<since>` open, handing each event to [onEvent] as it
 * arrives. Blocks until the server closes the stream (returns) or the link fails (throws);
 * [onCall] gets the call so another thread can cancel it on a network change.
 */
fun readNtfy(http: OkHttpClient, topic: String, since: String, onCall: (Call) -> Unit = {}, onEvent: (NtfyEvent) -> Unit) {
    val call = http.newCall(Request.Builder().url("${topic.trimEnd('/')}/json?since=$since").build())
    onCall(call)
    call.execute().use { r ->
        if (!r.isSuccessful) throw IOException("ntfy: HTTP ${r.code}")
        val source = r.body?.source() ?: throw IOException("ntfy: no body")
        while (true) {
            val line = source.readUtf8Line() ?: return
            parseNtfyLine(line)?.let(onEvent)
        }
    }
}
