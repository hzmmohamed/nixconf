package nixconf.prune

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import nixconf.prune.model.AiPrompt
import nixconf.prune.model.ChannelInfo
import nixconf.prune.model.Verdict

/**
 * Sorts channels with peacelily's model server (llama-swap, OpenAI-compatible) over the
 * tailnet. Sends channel metadata only (AiPrompt). Blocking: call off the main thread.
 */
object AiSorter {
    /** Channels per request: well inside qwen3.5:4b's 8k context with the reply. */
    private const val BATCH = 40

    /** Verdicts by channel key; throws [IOException] when the server can't be reached. */
    fun sort(baseUrl: String, model: String, channels: List<ChannelInfo>, progress: (done: Int, total: Int) -> Unit): Map<String, Verdict> {
        val out = mutableMapOf<String, Verdict>()
        val batches = channels.chunked(BATCH)
        batches.forEachIndexed { i, batch ->
            progress(i, batches.size)
            val reply = post("${baseUrl.trimEnd('/')}/chat/completions", AiPrompt.request(model, batch))
            for ((index, verdict) in AiPrompt.parse(reply, batch.size)) out[batch[index].key] = verdict
        }
        progress(batches.size, batches.size)
        return out
    }

    private fun post(url: String, body: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            // llama-swap may have to load the model first.
            conn.readTimeout = 120_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code from the model server")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
