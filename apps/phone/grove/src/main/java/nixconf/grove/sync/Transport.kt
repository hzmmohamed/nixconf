package nixconf.grove.sync

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

/** A request body: bytes in memory, or the first [length] bytes of an open sealed file. */
sealed interface Body {
    val length: Long
    val contentType: String

    /** Lowercase hex SHA-256 of exactly what [writeTo] sends. */
    fun sha256(): String

    fun writeTo(out: OutputStream)
}

class BytesBody(val bytes: ByteArray, override val contentType: String) : Body {
    override val length: Long get() = bytes.size.toLong()

    override fun sha256(): String = DiarySig.sha256Hex(bytes)

    override fun writeTo(out: OutputStream) = out.write(bytes)
}

/**
 * The first [length] bytes of [channel], streamed (an audio file can be large). The hash and
 * the upload both read the same open file, so a rename over it (a re-wrap) in between can't
 * mix two versions.
 */
class FileRangeBody(private val channel: FileChannel, override val length: Long, override val contentType: String = OCTET_STREAM) : Body {
    override fun sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        forEachChunk { buf -> digest.update(buf) }
        return DiarySig.hex(digest.digest())
    }

    override fun writeTo(out: OutputStream) = forEachChunk { buf -> out.write(buf.array(), buf.arrayOffset() + buf.position(), buf.remaining()) }

    private fun forEachChunk(f: (ByteBuffer) -> Unit) {
        val buf = ByteBuffer.allocate(64 * 1024)
        var pos = 0L
        while (pos < length) {
            buf.clear()
            buf.limit(minOf(buf.capacity().toLong(), length - pos).toInt())
            val n = channel.read(buf, pos)
            if (n < 0) throw IOException("file shrank while sending")
            buf.flip()
            f(buf)
            pos += n
        }
    }
}

const val OCTET_STREAM = "application/octet-stream"
const val JSON_TYPE = "application/json"

class HttpRequest(val method: String, val target: String, val headers: Map<String, String>, val body: Body?)

/** [headers] keys are lowercase. */
class HttpResponse(val status: Int, val headers: Map<String, String>, val body: ByteArray)

/** One HTTP exchange with the brain; an [IOException] means it never got an answer (offline, unreachable). */
fun interface Transport {
    fun exchange(request: HttpRequest): HttpResponse
}

/** Largest response Grove reads (a long transcript with word timings is well under this). */
private const val MAX_RESPONSE = 32 shl 20

/**
 * [Transport] over [HttpURLConnection] to [baseUrl] (`https://host:port`, see [BrainUrl]). The
 * target goes on the request line as given: ids are `[0-9A-Z]` and query values are percent-encoded
 * already, so nothing is re-encoded and the signed target is the sent one. [allowHttp] is for the JVM tests'
 * loopback server only; the app passes false (and Android refuses cleartext anyway).
 */
class UrlConnectionTransport(
    private val baseUrl: String,
    private val allowHttp: Boolean = false,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 60_000,
) : Transport {
    init {
        val scheme = URI(baseUrl).scheme
        require(scheme == "https" || (allowHttp && scheme == "http")) { "the brain is reached over HTTPS only" }
    }

    override fun exchange(request: HttpRequest): HttpResponse {
        val conn = URI(baseUrl + request.target).toURL().openConnection() as HttpURLConnection
        try {
            conn.requestMethod = request.method
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            for ((k, v) in request.headers) conn.setRequestProperty(k, v)
            val body = request.body
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", body.contentType)
                conn.setFixedLengthStreamingMode(body.length)
                conn.outputStream.use { body.writeTo(it) }
            } else if (request.method == "PUT" || request.method == "POST") {
                // An empty body still says so: diary-brain reads Content-Length.
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(0L)
                conn.outputStream.close()
            }
            val status = conn.responseCode
            val stream = if (status >= 400) conn.errorStream else conn.inputStream
            val bytes = stream?.use { readCapped(it) } ?: ByteArray(0)
            val headers = conn.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.firstOrNull().orEmpty() }
            return HttpResponse(status, headers, bytes)
        } finally {
            conn.disconnect()
        }
    }

    private fun readCapped(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_RESPONSE) throw IOException("response too large")
        }
        return out.toByteArray()
    }
}

/** The brain's address as the user typed it, made canonical: `https://host[:port]`, nothing after. */
object BrainUrl {
    /** What Settings → Sync offers before anything is typed: peacelily's diary-brain (editable). */
    const val DEFAULT = "https://peacelily.tail1a9f7c.ts.net:8443"

    /** Null when [text] isn't an HTTPS origin (no path, query or credentials). A bare host gets `https://`. */
    fun normalize(text: String): String? {
        val trimmed = text.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val uri = try {
            URI(withScheme)
        } catch (e: Exception) {
            return null
        }
        if (uri.scheme?.lowercase() != "https") return null
        val host = uri.host ?: return null
        if (uri.rawUserInfo != null || !uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null) return null
        val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
        return "https://${host.lowercase()}$port"
    }

    /** What Settings calls the brain: its first DNS label ("peacelily" for peacelily.tail….ts.net). */
    fun label(url: String): String = URI(url).host.substringBefore('.')
}
