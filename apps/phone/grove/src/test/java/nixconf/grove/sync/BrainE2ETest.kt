package nixconf.grove.sync

import java.io.File
import java.nio.file.Files
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import nixconf.grove.Codec
import nixconf.grove.DiaryLog
import nixconf.grove.EntryStore
import nixconf.grove.InMemoryResumeKeys
import nixconf.grove.Kind
import nixconf.grove.OAEP_SHA256
import nixconf.grove.Recipient
import nixconf.grove.Rewrap
import nixconf.grove.length
import nixconf.grove.readHeader
import nixconf.grove.rewrapHeader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Grove's real sync code against a real diary-brain: the dev server of
 * modules/packages/diary-brain/dev/dev_brain.py (loopback, throwaway keys, fake transcriber),
 * started by apps/phone/grove/tools/brain-e2e.sh, which sets DIARY_BRAIN_E2E_URL and
 * DIARY_BRAIN_E2E_ADMIN. Skipped without them (the normal test run, CI). Synthetic data only:
 * the golden fixture and sine-free made-up PCM.
 */
class BrainE2ETest {
    private val url: String? = System.getenv("DIARY_BRAIN_E2E_URL")
    private val adminSocket: String? = System.getenv("DIARY_BRAIN_E2E_ADMIN") // a script: admin approve|purge|revoke ARG
    private lateinit var dir: File
    private lateinit var root: File

    @Before
    fun setUp() {
        assumeTrue("set by tools/brain-e2e.sh", url != null && adminSocket != null)
        DiaryLog.sink = { _, msg -> println("grove: $msg") }
        dir = Files.createTempDirectory("brain-e2e").toFile()
        root = File(dir, "diary").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    /** One of the owner's commands on the dev brain (what `doas diary-brain …` does on the host). */
    private fun admin(cmd: String, arg: String) {
        val p = ProcessBuilder(adminSocket!!, cmd, arg).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals("admin $cmd: $out", 0, p.waitFor())
    }

    @Test
    fun pair_upload_transcribe_hide_purge_revoke() {
        val signer = testSigner()
        val calls = ArrayList<String>()
        val http = UrlConnectionTransport(url!!, allowHttp = true)
        val transport = Transport { r -> calls += "${r.method} ${r.target.substringBefore('?')}"; http.exchange(r) }

        // Pairing (§4): request, the owner approves the code, the phone reads "approved".
        val flow = PairingFlow(BrainClient(transport, signer), signer, "e2e")
        val pending = flow.begin(url, "E2E test", "nixconf.grove", "0.1.e2e")
        assertEquals(PairState.Pending, pending.state)
        assertEquals(pending, flow.poll(pending, 0))
        admin("approve", pending.code!!)
        val pairing = flow.poll(pending, 1)
        assertEquals(PairState.Approved, pairing.state)
        val brain = pairing.recipient()

        val deviceKeys = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()
        val device = Recipient("device:diary-device-v1", deviceKeys.public, OAEP_SHA256)
        var withBrain = false
        val store = EntryStore(root, { listOf(device) + if (withBrain) listOf(brain) else emptyList() }, System::currentTimeMillis, resumeKeys = InMemoryResumeKeys())

        // 1. The golden fixture, re-wrapped to the brain through its recovery key: Kotlin's
        //    re-wrap must pass the server's strict validation.
        val golden = File(javaClass.classLoader.getResource("diary/golden")!!.toURI())
        val goldenEntry = golden.listFiles { f -> f.isDirectory }!!.single()
        val recoveryKey = KeyFactory.getInstance("RSA").generatePrivate(
            PKCS8EncodedKeySpec(Base64.getDecoder().decode(File(golden, "recovery_test_key.pem").readLines().filterNot { it.startsWith("-----") }.joinToString(""))),
        )
        File(root, goldenEntry.name).mkdirs()
        for (name in listOf("meta.pdy", "audio.pdy")) {
            val bytes = File(goldenEntry, name).readBytes()
            val header = readHeader(bytes.inputStream())
            File(root, "${goldenEntry.name}/$name").writeBytes(rewrapHeader(header, recoveryKey, "recovery:", OAEP_SHA256, listOf(brain)) + bytes.copyOfRange(header.length(), bytes.size))
        }

        // 2. Recorded before pairing, re-wrapped by EntryStore.addRecipients (the backfill).
        val before = spoken(store, 3)
        assertEquals(listOf(Rewrap.Done, Rewrap.Done), store.addRecipients(before, listOf(brain), deviceKeys.private))

        // 3. Recorded after pairing (the brain is a recipient from the start), and a typed one.
        withBrain = true
        val after = spoken(store, 2)
        // As WriteScreen saves one: no audio, codec null in meta.
        val typed = store.create(Kind.typed, Codec.pcm_s16le, "Africa/Cairo", active = false)
            .also { it.update { e -> e.copy(codec = null, text = "made up", state = nixconf.grove.State.Done) } }.entry.id

        val stateFile = File(dir, "sync/state.json")
        val deleted = ArrayList<String>()
        fun engine(clockOffset: Long = 0) = SyncEngine(
            BrainClient(transport, signer, clock = { System.currentTimeMillis() + clockOffset }),
            LocalScan(root) { brain.id },
            SyncStateStore(stateFile),
            TranscriptCache(root, { listOf(device) }, OAEP_SHA256),
            activeId = { store.activeId },
            deleteLocal = { deleted += it; store.discard(it) },
        )

        assertEquals(PassResult.Done, engine().pass())
        val state = SyncStateStore(stateFile).load()
        for (id in listOf(goldenEntry.name, before, after, typed)) assertTrue("$id on the brain", state.entry(id).onBrain)
        assertTrue(state.entries.values.none { it.rejected.isNotEmpty() })
        assertEquals("typed: meta only", null, state.entry(typed).brainAudio)

        // Transcripts (fake transcriber): wait for the worker, then they come back sealed.
        val spokenIds = listOf(goldenEntry.name, before, after)
        val cache = TranscriptCache(root, { listOf(device) }, OAEP_SHA256)
        val deadline = System.currentTimeMillis() + 60_000
        while (spokenIds.any { !cache.has(it) } && System.currentTimeMillis() < deadline) {
            Thread.sleep(500)
            assertEquals(PassResult.Done, engine().pass())
        }
        for (id in spokenIds) {
            val t = cache.read(id, deviceKeys.private)
            assertNotNull("transcript of $id", t)
            assertEquals(id, t!!.entryId)
            assertTrue(t.sentences.first().text.startsWith("Dev transcript"))
        }
        assertEquals("none", SyncStateStore(stateFile).load().entry(typed).transcript?.status)

        // Analysis (§6.3, fake model): the entry route says when it's done, and it comes back sealed.
        val client = BrainClient(transport, signer)
        while (client.entry(after).analysis?.status != "done" && System.currentTimeMillis() < deadline) Thread.sleep(500)
        val ref = client.entry(after).analysis!!
        assertEquals("done", ref.status)
        val fetched = client.analysis(after, null) as EtagFetch.Fetched
        assertEquals(ref.etag, fetched.etag)
        assertEquals(EtagFetch.NotModified, client.analysis(after, fetched.etag))
        val analyses = AnalysisCache(root, { listOf(device) }, OAEP_SHA256)
        analyses.write(after, fetched.json)
        val analysis = analyses.read(after, deviceKeys.private)!!
        assertEquals((client.transcript(after, null) as EtagFetch.Fetched).etag, analysis.sourceEtag)
        assertEquals(3, analysis.moodGuess?.scale)
        assertEquals(listOf("Synthetic Person"), analysis.mentions.map { it.name })

        // Idempotent: nothing is sent again.
        calls.clear()
        assertEquals(PassResult.Done, engine().pass())
        assertFalse(calls.toString(), calls.any { it.startsWith("PUT") })

        // A phone clock ten minutes off is corrected once (§3).
        assertEquals(PassResult.Done, engine(clockOffset = -600_000).pass())

        // Hide is a meta edit (§7): the brain drops its transcript.
        Thread.sleep(5) // a later mtime than the first meta write
        store.setHidden(after, true, deviceKeys.private)
        assertEquals(PassResult.Done, engine().pass())
        val hidden = SyncStateStore(stateFile).load().entry(after)
        assertTrue(hidden.hidden)
        assertEquals("hidden", hidden.transcript?.status)

        // Delete everywhere: asked here, confirmed on the host, then gone here too.
        assertFalse(engine().deleteEverywhere(before))
        assertTrue(File(root, before).exists())
        assertEquals(PassResult.Done, engine().pass())
        assertTrue(SyncStateStore(stateFile).load().entry(before).brainPurgeRequested)
        admin("purge", before)
        assertEquals(PassResult.Done, engine().pass())
        assertEquals(listOf(before), deleted)
        assertFalse(File(root, before).exists())

        // Revoked on the host: the phone stops and says "pair again".
        admin("revoke", signer.deviceId)
        assertEquals(PassResult.Unpaired, engine().pass())
        assertTrue(SyncStateStore(stateFile).load().unpaired)
    }

    private fun spoken(store: EntryStore, chunks: Int): String {
        val open = store.create(Kind.spoken, Codec.pcm_s16le, "Africa/Cairo")
        // 0.5 s of made-up PCM per chunk (a ramp, not speech).
        repeat(chunks) { c -> open.appendAudio(ByteArray(16_000) { ((it + c) % 97).toByte() }) }
        open.finish(durationMs = chunks * 500L)
        return open.entry.id
    }
}
