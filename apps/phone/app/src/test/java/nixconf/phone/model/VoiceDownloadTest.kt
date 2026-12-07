package nixconf.phone.model

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import nixconf.phone.profile.TtsModel
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// The Speak voice: one pinned archive, unpacked as a tree (ModelDownloader).
class VoiceDownloadTest {
    @get:Rule val tmp = TemporaryFolder()

    private val files = mutableMapOf<String, ByteArray>()
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                files[request.path]?.let { MockResponse().setBody(Buffer().write(it)) }
                    ?: MockResponse().setResponseCode(404)
        }
        start()
    }

    @After
    fun shutdown() = server.shutdown()

    private val keep = setOf("model.int8.onnx", "tokens.txt", "espeak-ng-data")

    private fun tarBz2(entries: List<Pair<String, ByteArray?>>): ByteArray {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(bytes)).use { out ->
            out.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            for ((name, body) in entries) {
                out.putArchiveEntry(TarArchiveEntry(name).apply { if (body != null) size = body.size.toLong() })
                body?.let(out::write)
                out.closeArchiveEntry()
            }
        }
        return bytes.toByteArray()
    }

    private val archive = tarBz2(
        listOf(
            "kokoro/" to null,
            "kokoro/model.int8.onnx" to ByteArray(3000) { it.toByte() },
            "kokoro/tokens.txt" to "a 1\n".toByteArray(),
            "kokoro/espeak-ng-data/" to null,
            "kokoro/espeak-ng-data/voices/" to null,
            "kokoro/espeak-ng-data/voices/en" to "en".toByteArray(),
            "kokoro/README.md" to "not kept".toByteArray(),
        ),
    )

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun model(bytes: ByteArray = archive, vararg paths: String = arrayOf("/mirror/k.tar.bz2")) = TtsModel(
        name = "kokoro-test",
        voice = "af_river",
        speaker = 8,
        size = bytes.size.toLong(),
        sha256 = sha256(bytes),
        urls = paths.map { server.url(it).toString() },
    )

    private var unmetered = true
    private val downloader by lazy { ModelDownloader(OkHttpClient(), tmp.root, { unmetered }) }
    private val voiceDir get() = File(tmp.root, "kokoro-test")

    private fun download(m: TtsModel, force: Boolean = false) = runBlocking { downloader.download(m, keep, force) { _, _ -> } }

    @Test
    fun unpacks_kept_tree_and_is_ready() {
        files["/mirror/k.tar.bz2"] = archive
        val m = model()
        assertFalse(downloader.isReady(m))
        assertEquals(voiceDir, download(m).getOrThrow())
        assertTrue(downloader.isReady(m))
        assertArrayEquals(ByteArray(3000) { it.toByte() }, File(voiceDir, "model.int8.onnx").readBytes())
        assertEquals("en", File(voiceDir, "espeak-ng-data/voices/en").readText())
        assertFalse(File(voiceDir, "README.md").exists())
        // No archive, part or staging left behind.
        assertEquals(listOf("kokoro-test"), tmp.root.list()!!.toList())

        val before = server.requestCount
        download(m).getOrThrow()
        assertEquals(before, server.requestCount)
    }

    @Test
    fun unpacking_reports_the_archive_read_to_the_end() {
        files["/mirror/k.tar.bz2"] = archive
        val seen = mutableListOf<Pair<Long, Long>>()
        runBlocking { downloader.download(model(), keep, unpacking = { d, t -> seen += d to t }) { _, _ -> } }.getOrThrow()
        assertTrue(seen.isNotEmpty())
        assertEquals(seen.map { it.first }.sorted(), seen.map { it.first })
        assertEquals(archive.size.toLong() to archive.size.toLong(), seen.last())
    }

    @Test
    fun a_voice_under_a_new_name_removes_the_old_one() {
        files["/mirror/k.tar.bz2"] = archive
        download(model()).getOrThrow()
        val fp32 = tarBz2(listOf("k/model.onnx" to ByteArray(10), "k/tokens.txt" to ByteArray(1), "k/espeak-ng-data/x" to ByteArray(1)))
        files["/mirror/k.tar.bz2"] = fp32
        val m2 = model(fp32).copy(name = "kokoro-fp32", model = "model.onnx")
        runBlocking { downloader.download(m2, setOf("model.onnx", "tokens.txt", "espeak-ng-data")) { _, _ -> } }.getOrThrow()
        assertTrue(downloader.isReady(m2))
        assertTrue(File(tmp.root, "kokoro-fp32/model.onnx").isFile)
        assertEquals(listOf("kokoro-fp32"), tmp.root.list()!!.toList())
    }

    @Test
    fun falls_through_to_the_next_url() {
        files["/upstream/k.tar.bz2"] = archive
        download(model(archive, "/mirror/k.tar.bz2", "/upstream/k.tar.bz2")).getOrThrow()
        assertTrue(File(voiceDir, "tokens.txt").isFile)
    }

    @Test
    fun hash_mismatch_everywhere_fails_and_leaves_nothing() {
        files["/mirror/k.tar.bz2"] = ByteArray(500)
        val m = model().copy(sha256 = "0".repeat(64))
        assertTrue(download(m).exceptionOrNull() is HashMismatch)
        assertFalse(downloader.isReady(m))
        assertFalse(voiceDir.exists())
    }

    @Test
    fun refuses_on_metered_unless_forced() {
        files["/mirror/k.tar.bz2"] = archive
        unmetered = false
        assertTrue(download(model()).exceptionOrNull() is NotOnWifi)
        assertEquals(0, server.requestCount)
        download(model(), force = true).getOrThrow()
    }

    @Test
    fun a_new_pin_replaces_the_old_tree() {
        files["/mirror/k.tar.bz2"] = archive
        download(model()).getOrThrow()
        File(voiceDir, "stale").writeText("old")
        val next = tarBz2(
            listOf(
                "k2/model.int8.onnx" to ByteArray(10),
                "k2/tokens.txt" to ByteArray(1),
                "k2/espeak-ng-data/x" to ByteArray(1),
            ),
        )
        files["/mirror/k.tar.bz2"] = next
        val m2 = model(next)
        assertFalse(downloader.isReady(m2))
        download(m2).getOrThrow()
        assertTrue(downloader.isReady(m2))
        assertFalse(downloader.isReady(model()))
        assertFalse(File(voiceDir, "stale").exists())
    }

    @Test
    fun archive_missing_a_kept_entry_fails() {
        val partial = tarBz2(listOf("k/model.int8.onnx" to ByteArray(10)))
        files["/mirror/k.tar.bz2"] = partial
        val m = model(partial)
        assertTrue(download(m).exceptionOrNull()!!.message!!.contains("archive lacks"))
        assertFalse(downloader.isReady(m))
    }

    @Test
    fun path_traversal_in_archive_rejected() {
        val evil = tarBz2(listOf("k/espeak-ng-data/../../../evil" to ByteArray(3)))
        files["/mirror/k.tar.bz2"] = evil
        val m = model(evil)
        assertTrue(download(m).exceptionOrNull() is UnsafeName)
        assertFalse(File(tmp.root.parentFile, "evil").exists())
        assertFalse(downloader.isReady(m))
    }

    @Test
    fun unsafe_name_rejected_before_any_io() {
        for (bad in listOf(".", "..", "../x", "a/b", "")) {
            assertTrue(bad, download(model().copy(name = bad)).exceptionOrNull() is UnsafeName)
        }
        assertTrue(download(model().copy(model = "../model.onnx")).exceptionOrNull() is UnsafeName)
        assertEquals(0, server.requestCount)
    }
}
