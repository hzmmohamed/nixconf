package nixconf.grove.sync

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import nixconf.grove.RecoveryKey
import nixconf.grove.length
import nixconf.grove.readHeader

/** A software P-256 device key, as the tests' stand-in for AndroidKeyStore. */
fun testSigner(): DeviceSigner {
    val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.genKeyPair()
    return JcaSigner(kp.private, kp.public.encoded)
}

/**
 * An in-memory diary-brain for the JVM tests: the protocol's answers (§4-§7) without the
 * crypto checks of the real one (it doesn't open files; tests/test_http.py covers that), but it
 * does verify every signature, body hash and nonce, so the client's signing is exercised on
 * every call. [offline] makes the next calls fail like an unreachable host; [fail5xx] like a
 * failing brain; [reject] answers a 422 code for an entry's file (`photo-<id>` for a photo);
 * [photoRoute] false plays a brain from before photos (§5.5: no route, no `max_photo_bytes`).
 */
class FakeBrain(val brainKeys: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()) : Transport {
    val fingerprint: String = RecoveryKey.fingerprint(brainKeys.public)
    val recipientId = "brain:" + fingerprint.replace(" ", "")

    var now = 1_795_000_000_000L
    var offline = 0
    var fail5xx = 0
    val reject = HashMap<Pair<String, String>, String>()
    var photoRoute = true
    /** Like [offline] / [fail5xx], for the photo route only. */
    var photoOffline = 0
    var photoFail5xx = 0

    val devices = HashMap<String, ByteArray>() // device id -> SPKI
    val pending = HashMap<String, Pair<ByteArray, String>>() // device id -> (SPKI, code)
    var rejected = HashSet<String>()

    class Stored(var bytes: ByteArray, var rev: Long? = null)

    val meta = HashMap<String, Stored>()
    val audio = HashMap<String, Stored>()
    val photos = HashMap<Pair<String, String>, Stored>() // (entry id, photo id)
    val hidden = HashMap<String, Boolean>()
    val purgeRequested = HashSet<String>()
    val purged = HashSet<String>()
    val seqs = HashMap<String, Long>()
    val transcripts = HashMap<String, Pair<String, Int>>() // id -> (json, rev)
    val analyses = HashMap<String, Pair<String, Int>>() // id -> (json, rev)
    /** Overrides the derived analysis status, with no new seq (a job put off or starting, §6.3). */
    val analysisStatus = HashMap<String, String>()
    /** Entries whose analysis the feed lists and the route answers 404 for. */
    val analysisGone = HashSet<String>()
    /** Entries `GET /v1/entries/{id}` answers with something that isn't one. */
    val garbled = HashSet<String>()
    private var seq = 0L
    private val nonces = HashSet<String>()

    val calls = ArrayList<String>()
    /** What `GET /v1/search` answers; [calls] keeps that call's whole target. */
    var searchAnswer = """{"hits":[],"semantic":true}"""

    fun approve(deviceId: String) {
        devices[deviceId] = pending.remove(deviceId)!!.first
    }

    fun bump(id: String) {
        seqs[id] = ++seq
    }

    fun finishTranscript(id: String, text: String = "Synthetic tone one.") {
        val rev = (transcripts[id]?.second ?: 0) + 1
        transcripts[id] = """{"entry_id":"$id","run_id":"RUN1","model_id":"fake/model","audio_sha256":"${DiarySig.sha256Hex(audio[id]!!.bytes)}","created_at":$now,"duration_ms":3400,"language":"en","sentences":[{"index":0,"start_ms":0,"end_ms":1200,"text":"$text","language":"en","language_prob":0.9,"confidence":0.8,"words":[]},{"index":1,"start_ms":2000,"end_ms":3400,"text":"نغمة تجريبية","language":"ar","language_prob":0.9,"confidence":0.8,"words":[]}]}""" to rev
        bump(id)
    }

    /** An analysis of the served transcript (which must be there), under a new etag. */
    fun finishAnalysis(id: String, place: String = "وادي دجلة", scale: Int = 2) {
        val rev = (analyses[id]?.second ?: 0) + 1
        analyses[id] = """{"run_id":"RUN1","model_id":"fake/model","source_etag":${quoted(etag(id)!!)},"mood_guess":{"scale":$scale,"words":["tired"]},"mentions":[{"kind":"place","name":"$place","sentence_idx":1,"want_to_return":null}]}""" to rev
        bump(id)
    }

    private fun quoted(s: String) = "\"" + s.replace("\"", "\\\"") + "\""

    private fun analysisEtag(id: String) = analyses[id]?.let { "\"RUN1.${it.second}\"" }

    private fun etag(id: String) = transcripts[id]?.let { "\"RUN1.${it.second}\"" }

    private fun json(status: Int, body: String, headers: Map<String, String> = emptyMap()) = HttpResponse(status, headers, body.toByteArray())

    private fun error(status: Int, code: String, extra: String = "") = json(status, """{"error":"$code","detail":""$extra}""")

    override fun exchange(request: HttpRequest): HttpResponse {
        calls += if (request.target.startsWith("/v1/search?")) {
            "${request.method} ${request.target}"
        } else {
            "${request.method} ${request.target.substringBefore('?').replace(Regex("[0-9A-Z]{26}"), "{id}")}"
        }
        if (offline > 0) {
            offline--
            throw IOException("unreachable")
        }
        if (fail5xx > 0) {
            fail5xx--
            return error(503, "internal")
        }
        val body = request.body?.let { b -> ByteArrayOutputStream().also { b.writeTo(it) }.toByteArray() } ?: ByteArray(0)
        val path = request.target.substringBefore('?')
        val query = request.target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=') }
        if (request.method == "GET" && path == "/v1/brain") {
            val pem = RecoveryKey.toPem(brainKeys.public).replace("\n", "\\n")
            return json(200, """{"api":1,"recipient_id":"$recipientId","fingerprint":"$fingerprint","public_key_pem":"$pem","max_meta_bytes":1048576,"max_audio_bytes":268435456${if (photoRoute) ""","max_photo_bytes":8388608""" else ""}}""")
        }
        val device = request.headers[DiarySig.H_DEVICE] ?: return error(401, "bad_signature")
        if (request.method == "POST" && path == "/v1/enrol") {
            val spki = Base64.getDecoder().decode(Regex("\"public_key\":\"([^\"]+)\"").find(String(body))!!.groupValues[1])
            check(DiarySig.deviceId(spki) == device)
            checkSignature(request, body, spki)?.let { return it }
            if (device in devices) return error(409, "already_enrolled")
            val code = pending[device]?.second ?: "K7QF-2M9X"
            pending[device] = spki to code
            return json(202, """{"request_id":"R1","device_id":"$device","code":"$code","expires_at":${now + 600_000}}""")
        }
        if (path == "/v1/enrol/status") {
            val spki = devices[device] ?: pending[device]?.first
                ?: return json(200, """{"status":"${if (device in rejected) "rejected" else "unknown"}"}""")
            checkSignature(request, body, spki)?.let { return it }
            return json(200, """{"status":"${if (device in devices) "approved" else "pending"}"}""")
        }
        val spki = devices[device] ?: return error(401, "unknown_device")
        checkSignature(request, body, spki)?.let { return it }
        Regex("/v1/entries/([0-9A-Z]{26})/photos/([0-9A-Z]{26})").matchEntire(path)?.takeIf { photoRoute && request.method == "PUT" }?.let { pm ->
            val (eid, pid) = pm.destructured
            if (photoOffline > 0) {
                photoOffline--
                throw IOException("unreachable")
            }
            if (photoFail5xx > 0) {
                photoFail5xx--
                return error(500, "internal")
            }
            return if (eid in purged) error(410, "purged") else putPhoto(eid, pid, body)
        }
        val m = Regex("/v1/entries/([0-9A-Z]{26})(/[a-z-]+)?").matchEntire(path)
        val id = m?.groupValues?.get(1)
        val sub = m?.groupValues?.get(2).orEmpty()
        return when {
            request.method == "GET" && path == "/v1/device" -> json(200, """{"device_id":"$device","name":"Test","enrolled_at":1}""")
            request.method == "GET" && path == "/v1/search" -> json(200, searchAnswer)
            request.method == "GET" && path == "/v1/entries" -> feed(query["since"]!!.toLong(), query["limit"]!!.toInt())
            id != null && id in purged -> error(410, "purged")
            request.method == "PUT" && sub == "/audio" -> putAudio(id!!, body)
            request.method == "PUT" && sub == "/meta" -> putMeta(id!!, query["rev"]!!.toLong(), body)
            request.method == "GET" && sub == "/transcript" -> {
                val t = transcripts[id] ?: return error(404, "not_found")
                if (hidden[id] == true) return error(404, "hidden")
                if (request.headers["If-None-Match"] == etag(id!!)) return HttpResponse(304, mapOf("etag" to etag(id)!!), ByteArray(0))
                json(200, t.first, mapOf("etag" to etag(id)!!))
            }
            request.method == "GET" && sub == "/analysis" -> {
                val a = analyses[id]?.takeIf { id !in analysisGone } ?: return error(404, "not_found")
                if (hidden[id] == true) return error(404, "hidden")
                val tag = analysisEtag(id!!)!!
                if (request.headers["If-None-Match"] == tag) return HttpResponse(304, mapOf("etag" to tag), ByteArray(0))
                json(200, a.first, mapOf("etag" to tag))
            }
            request.method == "GET" && id != null && sub == "" && id in garbled -> json(200, "not json")
            request.method == "GET" && id != null && sub == "" -> seqs[id]?.let { json(200, item(id, it)) } ?: error(404, "not_found")
            sub == "/purge-request" -> {
                if (id !in meta && id !in audio) return error(404, "not_found")
                if (request.method == "POST") purgeRequested += id!! else purgeRequested -= id!!
                bump(id)
                json(if (request.method == "POST") 202 else 200, """{"entry_id":"$id","purge_requested":${request.method == "POST"}}""")
            }
            else -> error(404, "not_found")
        }
    }

    /** The owner's `purge confirm`: the entry goes, a tombstone stays. */
    fun purge(id: String) {
        meta.remove(id)
        audio.remove(id)
        photos.keys.removeAll { it.first == id }
        transcripts.remove(id)
        analyses.remove(id)
        purgeRequested.remove(id)
        purged += id
        bump(id)
    }

    private fun checkSignature(request: HttpRequest, body: ByteArray, spki: ByteArray): HttpResponse? {
        val h = request.headers
        val ts = h[DiarySig.H_TIMESTAMP]?.toLongOrNull() ?: return error(401, "bad_signature")
        val nonce = h[DiarySig.H_NONCE] ?: return error(401, "bad_signature")
        val content = h[DiarySig.H_CONTENT] ?: return error(401, "bad_signature")
        if (kotlin.math.abs(now - ts) > 300_000) return error(401, "clock_skew", ""","server_time":$now""")
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))
        val canonical = DiarySig.canonical(request.method, request.target, ts, nonce, h[DiarySig.H_DEVICE]!!, content)
        val ok = Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(canonical)
            verify(Base64.getUrlDecoder().decode(h[DiarySig.H_SIGNATURE]!!))
        }
        if (!ok) return error(401, "bad_signature")
        if (!nonces.add(nonce)) return error(401, "replay")
        if (DiarySig.sha256Hex(body) != content) return error(400, "hash_mismatch")
        return null
    }

    private fun putAudio(id: String, body: ByteArray): HttpResponse {
        reject[id to "audio"]?.let { return error(422, it) }
        val sha = DiarySig.sha256Hex(body)
        val old = audio[id]
        val result = when {
            old == null -> "stored"
            old.bytes.contentEquals(body) -> "unchanged"
            body.size > old.bytes.size && body.copyOf(old.bytes.size).contentEquals(old.bytes) -> "stored"
            else -> return error(409, "not_prefix")
        }
        if (result == "stored") {
            audio[id] = Stored(body)
            bump(id)
        }
        return json(200, """{"entry_id":"$id","file":"audio","result":"$result","sha256":"$sha","size":${body.size}}""")
    }

    private fun putPhoto(id: String, photoId: String, body: ByteArray): HttpResponse {
        reject[id to "photo-$photoId"]?.let { return error(422, it) }
        val sha = DiarySig.sha256Hex(body)
        val old = photos[id to photoId]
        val result = when {
            old == null -> "stored"
            old.bytes.contentEquals(body) -> "unchanged"
            // A re-wrap (§5.5): same frames under another header. The real brain also checks the
            // file key and nonce prefix (sealed.same_frames); without the key, frames stand in.
            frames(old.bytes)?.let { it.contentEquals(frames(body)) } == true -> "stored"
            else -> return error(409, "immutable")
        }
        if (result == "stored") photos[id to photoId] = Stored(body)
        return json(200, """{"entry_id":"$id","file":"photo","photo_id":"$photoId","result":"$result","sha256":"$sha","size":${body.size}}""")
    }

    /** The nonce prefix (the header's last bytes) and every frame. */
    private fun frames(file: ByteArray): ByteArray? = try {
        file.copyOfRange(readHeader(file.inputStream()).length() - 4, file.size) // PDY1 nonce prefix: 4 bytes
    } catch (e: Exception) {
        null
    }

    private fun putMeta(id: String, rev: Long, body: ByteArray): HttpResponse {
        reject[id to "meta"]?.let { return error(422, it) }
        val sha = DiarySig.sha256Hex(body)
        val old = meta[id]
        val result = when {
            old == null || old.rev!! < rev -> "stored"
            old.rev == rev && old.bytes.contentEquals(body) -> "unchanged"
            old.rev == rev -> return error(409, "rev_conflict", ""","stored_rev":${old.rev}""")
            else -> return error(409, "stale_rev", ""","stored_rev":${old.rev}""")
        }
        if (result == "stored") {
            meta[id] = Stored(body, rev)
            hidden[id] = String(body).contains("HIDDEN")
            bump(id)
        }
        return json(200, """{"entry_id":"$id","file":"meta","result":"$result","sha256":"$sha","rev":$rev,"size":${body.size}}""")
    }

    private fun feed(since: Long, limit: Int): HttpResponse {
        val rows = seqs.filter { it.value > since }.entries.sortedBy { it.value }
        val page = rows.take(limit)
        val items = page.joinToString(",") { (id, s) -> item(id, s) }
        val next = page.lastOrNull()?.value ?: since
        return json(200, """{"entries":[$items],"next":$next,"more":${rows.size > page.size}}""")
    }

    /** One entry as the feed and `GET /v1/entries/{id}` give it. */
    private fun item(id: String, s: Long): String {
        if (id in purged) {
            return """{"entry_id":"$id","seq":$s,"meta":null,"audio":null,"hidden":false,"purge_requested":false,"purged":true,"transcript":null,"analysis":null}"""
        }
        val mt = meta[id]?.let { """{"sha256":"${DiarySig.sha256Hex(it.bytes)}","rev":${it.rev},"size":${it.bytes.size}}""" } ?: "null"
        val au = audio[id]?.let { """{"sha256":"${DiarySig.sha256Hex(it.bytes)}","size":${it.bytes.size}}""" } ?: "null"
        val status = when {
            hidden[id] == true -> "hidden"
            id in transcripts -> "done"
            else -> "queued"
        }
        val tag = if (status == "done") quoted(etag(id)!!) else "null"
        val analysis = when {
            hidden[id] == true -> "hidden"
            else -> analysisStatus[id] ?: if (id in analyses) "done" else if (id in transcripts) "waiting" else "none"
        }
        val analysisTag = analysisEtag(id)?.takeIf { hidden[id] != true }?.let(::quoted) ?: "null"
        return """{"entry_id":"$id","seq":$s,"meta":$mt,"audio":$au,"hidden":${hidden[id] == true},"purge_requested":${id in purgeRequested},"purged":false,"transcript":{"status":"$status","run_id":null,"model_id":null,"etag":$tag,"updated_at":null},"analysis":{"status":"$analysis","run_id":null,"model_id":null,"etag":$analysisTag,"updated_at":null}}"""
    }
}
