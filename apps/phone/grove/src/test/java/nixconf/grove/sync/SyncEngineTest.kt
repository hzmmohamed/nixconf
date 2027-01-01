package nixconf.grove.sync

import java.io.File
import java.nio.file.Files
import java.security.KeyPairGenerator
import nixconf.grove.Codec
import nixconf.grove.DiaryLog
import nixconf.grove.EntryStore
import nixconf.grove.InMemoryResumeKeys
import nixconf.grove.Kind
import nixconf.grove.OAEP_SHA256
import nixconf.grove.PhotoRole
import nixconf.grove.PhotoSource
import nixconf.grove.Recipient
import nixconf.grove.Rewrap
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A whole sync pass against [FakeBrain]: real sealed entries written by [EntryStore] (software
 * keys standing in for the Keystore), real signing, the queue's state saved to disk between
 * passes. Synthetic data only.
 */
class SyncEngineTest {
    private lateinit var dir: File
    private lateinit var root: File
    private val deviceKeys = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()
    private val device = Recipient("device:diary-device-v1", deviceKeys.public, OAEP_SHA256)
    private val brain = FakeBrain()
    private val brainRecipient = Recipient(brain.recipientId, brain.brainKeys.public, OAEP_SHA256)
    private var paired = true
    private var phoneClock = brain.now
    private lateinit var store: EntryStore
    private lateinit var engine: SyncEngine
    private val deleted = ArrayList<String>()
    private val signer = testSigner()

    @Before
    fun setUp() {
        DiaryLog.sink = { _, _ -> }
        dir = Files.createTempDirectory("sync-engine").toFile()
        root = File(dir, "diary").apply { mkdirs() }
        store = EntryStore(root, { listOf(device) + if (paired) listOf(brainRecipient) else emptyList() }, { brain.now }, resumeKeys = InMemoryResumeKeys())
        brain.devices[signer.deviceId] = signer.publicKeyDer
        engine = newEngine()
    }

    private fun newEngine() = SyncEngine(
        client = BrainClient(brain, signer, clock = { phoneClock }),
        scan = LocalScan(root) { brain.recipientId.takeIf { paired } },
        store = SyncStateStore(File(dir, "sync/state.json")),
        transcripts = TranscriptCache(root, { listOf(device) }, OAEP_SHA256),
        activeId = { store.activeId },
        clock = { brain.now },
        deleteLocal = { deleted += it; store.discard(it) },
        analyses = analyses(),
    )

    private fun analyses() = AnalysisCache(root, { listOf(device) }, OAEP_SHA256)

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun state() = SyncStateStore(File(dir, "sync/state.json")).load()

    private fun spoken(chunks: Int = 2): String {
        val open = store.create(Kind.spoken, Codec.pcm_s16le, "Africa/Cairo")
        repeat(chunks) { open.appendAudio(ByteArray(640) { (it + chunks).toByte() }) }
        open.finish(durationMs = 1000)
        return open.entry.id
    }

    /** A spoken entry with [n] photos (fake JPEG bytes: the fake brain doesn't open them). */
    private fun withPhotos(n: Int = 2): Pair<String, List<String>> {
        val open = store.create(Kind.spoken, Codec.pcm_s16le, "Africa/Cairo")
        open.appendAudio(ByteArray(640) { it.toByte() })
        val ids = (1..n).map { i -> open.addPhoto(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), i.toByte()), PhotoRole.page, PhotoSource.camera, 10, 20, null).id }
        open.finish(durationMs = 1000)
        return open.entry.id to ids
    }

    private fun puts() = brain.calls.filter { it.startsWith("PUT") || it.startsWith("POST") || it.startsWith("DELETE") }

    @Test
    fun uploads_audio_then_meta_once() {
        val id = spoken()
        assertEquals(PassResult.Done, engine.pass())
        assertEquals(listOf("PUT /v1/entries/{id}/audio", "PUT /v1/entries/{id}/meta"), puts())
        assertArrayEquals(File(root, "$id/audio.pdy").readBytes(), brain.audio[id]!!.bytes)
        assertArrayEquals(File(root, "$id/meta.pdy").readBytes(), brain.meta[id]!!.bytes)
        assertTrue(state().entry(id).onBrain)
        brain.calls.clear()
        assertEquals(PassResult.Done, newEngine().pass())
        assertEquals(emptyList<String>(), puts())
    }

    @Test
    fun uploads_entry_with_photos_end_to_end() {
        val (id, photoIds) = withPhotos()
        assertEquals(PassResult.Done, engine.pass())
        val photoPut = "PUT /v1/entries/{id}/photos/{id}"
        assertEquals(listOf("PUT /v1/entries/{id}/audio", photoPut, photoPut, "PUT /v1/entries/{id}/meta"), puts())
        for (p in photoIds) assertArrayEquals(File(root, "$id/photo-$p.pdy").readBytes(), brain.photos[id to p]!!.bytes)
        assertEquals(photoIds.toSet(), state().entry(id).brainPhotos.keys)
        assertEquals(true, state().photosSupported)
        assertEquals(8_388_608L, state().maxPhotoBytes)
        assertEquals(1, brain.calls.count { it == "GET /v1/brain" })
        brain.calls.clear()
        assertEquals(PassResult.Done, newEngine().pass())
        assertEquals(emptyList<String>(), puts())
        assertFalse("known supported: not asked again", brain.calls.contains("GET /v1/brain"))
        assertEquals(0, UploadQueue.summary(state(), LocalScan(root) { brain.recipientId }.scan(state()), null).photosWaiting)
    }

    @Test
    fun an_old_brain_keeps_photos_queued_and_still_gets_meta() {
        val (id, photoIds) = withPhotos(1)
        brain.photoRoute = false
        engine.pass()
        // Not supported per GET /v1/brain: no photo PUT at all, meta goes.
        assertEquals(listOf("PUT /v1/entries/{id}/audio", "PUT /v1/entries/{id}/meta"), puts())
        assertEquals(false, state().photosSupported)
        val sum = UploadQueue.summary(state(), LocalScan(root) { brain.recipientId }.scan(state()), null)
        assertEquals(1, sum.photosWaiting)
        assertTrue(sum.brainNeedsUpdate)
        // A 404 on the route itself (the brain said yes, then didn't have it): unsupported, not rejected.
        val hidden = SyncStateStore(File(dir, "sync/state.json"))
        hidden.save(hidden.load().copy(photosSupported = true, maxPhotoBytes = 8_388_608))
        brain.now += 5_000
        store.setHidden(id, true, deviceKeys.private)
        brain.calls.clear()
        engine.pass()
        assertEquals(listOf("PUT /v1/entries/{id}/photos/{id}", "PUT /v1/entries/{id}/meta"), puts())
        assertEquals(false, state().photosSupported)
        assertEquals(emptyList<Rejection>(), state().entry(id).rejected)
        assertArrayEquals("the hidden meta reached the brain", File(root, "$id/meta.pdy").readBytes(), brain.meta[id]!!.bytes)
        // Updated brain: the next pass asks again and the photo goes.
        brain.photoRoute = true
        brain.calls.clear()
        engine.pass()
        assertEquals(listOf("PUT /v1/entries/{id}/photos/{id}"), puts())
        assertEquals(1, brain.calls.count { it == "GET /v1/brain" })
        assertArrayEquals(File(root, "$id/photo-${photoIds[0]}.pdy").readBytes(), brain.photos[id to photoIds[0]]!!.bytes)
    }

    @Test
    fun a_rejected_photo_does_not_hold_the_hide() {
        val (id, photoIds) = withPhotos(1)
        brain.reject[id to "photo-${photoIds[0]}"] = "bad_file"
        engine.pass()
        brain.now += 5_000
        store.setHidden(id, true, deviceKeys.private)
        brain.calls.clear()
        engine.pass()
        assertEquals(listOf("PUT /v1/entries/{id}/meta"), puts())
        assertArrayEquals("the hidden meta reached the brain", File(root, "$id/meta.pdy").readBytes(), brain.meta[id]!!.bytes)
        assertEquals(1, UploadQueue.summary(state(), LocalScan(root) { brain.recipientId }.scan(state()), null).rejected)
    }

    @Test
    fun a_failing_photo_does_not_hold_the_hide() {
        for (offline in listOf(false, true)) {
            brain.calls.clear()
            val (id, photoIds) = withPhotos(2)
            brain.now += 5_000
            store.setHidden(id, true, deviceKeys.private)
            if (offline) brain.photoOffline = 100 else brain.photoFail5xx = 100
            val photoPut = "PUT /v1/entries/{id}/photos/{id}"
            // The photo fails (500 / network) and the pass still backs off, but the hidden meta goes first.
            assertTrue(engine.pass() is PassResult.Retry)
            assertEquals(listOf("PUT /v1/entries/{id}/audio", photoPut, "PUT /v1/entries/{id}/meta"), puts())
            assertArrayEquals("the hidden meta reached the brain", File(root, "$id/meta.pdy").readBytes(), brain.meta[id]!!.bytes)
            assertEquals(emptyList<Rejection>(), state().entry(id).rejected)
            assertEquals(2, UploadQueue.summary(state(), LocalScan(root) { brain.recipientId }.scan(state()), null).photosWaiting)
            // Once the brain takes photos again, both go and nothing else is resent.
            brain.photoOffline = 0
            brain.photoFail5xx = 0
            brain.calls.clear()
            assertEquals(PassResult.Done, engine.pass())
            assertEquals(listOf(photoPut, photoPut), puts())
            for (p in photoIds) assertArrayEquals(File(root, "$id/photo-$p.pdy").readBytes(), brain.photos[id to p]!!.bytes)
        }
    }

    @Test
    fun a_rewrapped_photo_replaces_the_stored_one() {
        val (id, photoIds) = withPhotos(1)
        engine.pass()
        val first = brain.photos[id to photoIds[0]]!!.bytes
        val extra = Recipient("recovery:extra", KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair().public, OAEP_SHA256)
        store.addRecipients(id, listOf(extra), deviceKeys.private)
        val rewrapped = File(root, "$id/photo-${photoIds[0]}.pdy").readBytes()
        assertFalse(first.contentEquals(rewrapped))
        brain.calls.clear()
        engine.pass()
        assertTrue(puts().contains("PUT /v1/entries/{id}/photos/{id}"))
        assertArrayEquals("same frames, new header: stored, not 409", rewrapped, brain.photos[id to photoIds[0]]!!.bytes)
        assertEquals(DiarySig.sha256Hex(rewrapped), state().entry(id).brainPhotos[photoIds[0]]!!.sha256)
        assertFalse(state().entry(id).rejected.any { it.file.startsWith("photo-") })
    }

    @Test
    fun the_recording_in_progress_waits() {
        val open = store.create(Kind.spoken, Codec.pcm_s16le, "Africa/Cairo")
        open.appendAudio(ByteArray(640))
        engine.pass()
        assertEquals(emptyList<String>(), puts())
        open.appendAudio(ByteArray(640))
        open.finish(1000)
        engine.pass()
        assertEquals(2, puts().size)
    }

    @Test
    fun a_partial_trailing_frame_is_not_sent() {
        val id = spoken()
        val audio = File(root, "$id/audio.pdy")
        val whole = audio.readBytes()
        audio.appendBytes(byteArrayOf(0, 0, 0, 40, 1, 2, 3)) // a crash mid-frame
        engine.pass()
        assertArrayEquals(whole, brain.audio[id]!!.bytes)
    }

    @Test
    fun a_meta_edit_goes_again_with_a_larger_rev() {
        val id = spoken()
        engine.pass()
        val firstRev = brain.meta[id]!!.rev!!
        brain.now += 5_000
        phoneClock = brain.now
        store.setHidden(id, true, deviceKeys.private)
        brain.calls.clear()
        engine.pass()
        assertEquals(listOf("PUT /v1/entries/{id}/meta"), puts())
        assertTrue(brain.meta[id]!!.rev!! > firstRev)
        assertArrayEquals(File(root, "$id/meta.pdy").readBytes(), brain.meta[id]!!.bytes)
    }

    @Test
    fun a_newer_meta_on_the_brain_settles_ours_and_a_conflict_bumps() {
        val id = spoken()
        brain.meta[id] = FakeBrain.Stored("someone else's".toByteArray(), rev = Long.MAX_VALUE / 2)
        engine.pass()
        assertEquals(listOf("PUT /v1/entries/{id}/audio", "PUT /v1/entries/{id}/meta"), puts())
        brain.calls.clear()
        engine.pass()
        assertEquals("stale_rev settles it: no loop", emptyList<String>(), puts())

        val other = spoken(chunks = 3)
        val mtime = File(root, "$other/meta.pdy").lastModified()
        brain.meta[other] = FakeBrain.Stored("same rev, other bytes".toByteArray(), rev = mtime)
        brain.calls.clear()
        engine.pass()
        assertEquals(listOf("PUT /v1/entries/{id}/audio", "PUT /v1/entries/{id}/meta", "PUT /v1/entries/{id}/meta"), puts())
        assertEquals(mtime + 1, brain.meta[other]!!.rev)
    }

    @Test
    fun offline_and_5xx_back_off_then_recover() {
        val id = spoken()
        brain.offline = 1
        assertEquals(PassResult.Retry(30_000), engine.pass())
        assertEquals(1, state().failures)
        assertEquals(brain.now, state().offlineSince)
        brain.fail5xx = 1
        assertEquals(PassResult.Retry(60_000), engine.pass())
        assertEquals(PassResult.Done, engine.pass())
        assertEquals(0, state().failures)
        assertEquals(null, state().offlineSince)
        assertTrue(state().entry(id).onBrain)
    }

    @Test
    fun a_lost_answer_is_harmless() {
        val id = spoken()
        // The audio PUT reaches the brain but its answer is lost: the next pass gets "unchanged".
        brain.offline = 0
        val lossy = Transport { req ->
            val r = brain.exchange(req)
            if (req.target.endsWith("/audio") && brain.audio[id] != null && brain.calls.count { it.endsWith("/audio") } == 1) throw java.io.IOException("lost")
            r
        }
        val e = SyncEngine(BrainClient(lossy, signer, { phoneClock }), LocalScan(root) { brain.recipientId }, SyncStateStore(File(dir, "sync/state.json")), TranscriptCache(root, { listOf(device) }, OAEP_SHA256), { null }, { brain.now })
        assertTrue(e.pass() is PassResult.Retry)
        assertEquals(PassResult.Done, e.pass())
        assertTrue(state().entry(id).onBrain)
    }

    @Test
    fun a_rejected_file_is_counted_not_looped() {
        val id = spoken()
        brain.reject[id to "audio"] = "wrong_recipient"
        assertEquals(PassResult.Done, engine.pass())
        assertEquals(listOf("PUT /v1/entries/{id}/audio", "PUT /v1/entries/{id}/meta"), puts())
        val locals = LocalScan(root) { brain.recipientId }.scan(state())
        assertEquals(1, UploadQueue.summary(state(), locals, null).rejected)
        brain.calls.clear()
        engine.pass()
        assertEquals(emptyList<String>(), puts())
    }

    @Test
    fun entries_from_before_pairing_wait_for_the_rewrap() {
        paired = false
        val id = spoken()
        paired = true
        engine.pass()
        assertEquals(emptyList<String>(), puts())
        assertEquals(1, UploadQueue.summary(state(), LocalScan(root) { brain.recipientId }.scan(state()), null).needsUnlock)
        assertEquals(listOf(Rewrap.Done, Rewrap.Done), store.addRecipients(id, listOf(brainRecipient), deviceKeys.private))
        engine.pass()
        assertEquals(2, puts().size)
        assertTrue(state().entry(id).onBrain)
    }

    @Test
    fun purged_on_the_brain_stops_and_a_purge_asked_here_deletes_here() {
        val id = spoken()
        brain.purged += id
        engine.pass()
        assertTrue(state().entry(id).purged)
        brain.calls.clear()
        engine.pass()
        assertEquals(emptyList<String>(), puts())
        assertTrue(File(root, id).isDirectory) // not asked for here: the phone keeps it

        val other = spoken(chunks = 3)
        engine.pass()
        engine.setPurgeWanted(other, true)
        brain.calls.clear()
        engine.pass()
        assertEquals(listOf("POST /v1/entries/{id}/purge-request"), puts())
        assertTrue(other in brain.purgeRequested)
        brain.purge(other)
        engine.pass()
        assertEquals(listOf(other), deleted)
        assertFalse(File(root, other).exists())
    }

    @Test
    fun delete_everywhere_asks_the_brain_and_deletes_here_once_confirmed() {
        val id = spoken()
        engine.pass()
        assertFalse(engine.deleteEverywhere(id))
        assertTrue(File(root, id).isDirectory) // until the owner confirms on the brain
        brain.calls.clear()
        engine.pass()
        assertEquals(listOf("POST /v1/entries/{id}/purge-request"), puts())
        assertTrue(id in brain.purgeRequested)
        engine.pass()
        assertEquals(emptyList<String>(), deleted)
        brain.purge(id)
        engine.pass()
        assertEquals(listOf(id), deleted)
        assertFalse(File(root, id).exists())
    }

    @Test
    fun delete_everywhere_of_an_entry_that_never_left_deletes_it_at_once() {
        val id = spoken()
        assertTrue(engine.deleteEverywhere(id))
        assertEquals(listOf(id), deleted)
        assertFalse(File(root, id).exists())
        brain.calls.clear()
        engine.pass()
        assertEquals(emptyList<String>(), puts())
        assertFalse(id in brain.audio)
    }

    @Test
    fun delete_everywhere_during_a_lost_upload_answer_still_asks_the_brain() {
        val id = spoken()
        // The audio reached the brain but the answer didn't: the phone thinks nothing left.
        brain.audio[id] = FakeBrain.Stored(File(root, "$id/audio.pdy").readBytes())
        brain.bump(id)
        assertTrue(engine.deleteEverywhere(id))
        brain.calls.clear()
        engine.pass() // the feed shows the brain's copy; the saved wish follows it
        assertEquals(listOf("POST /v1/entries/{id}/purge-request"), puts())
    }

    @Test
    fun a_revoked_device_stops_until_paired_again() {
        spoken()
        brain.devices.clear()
        assertEquals(PassResult.Unpaired, engine.pass())
        assertTrue(state().unpaired)
        brain.calls.clear()
        assertEquals(PassResult.Unpaired, engine.pass())
        assertEquals(emptyList<String>(), brain.calls)
    }

    @Test
    fun the_phone_clock_off_by_ten_minutes_is_corrected_once() {
        val id = spoken()
        phoneClock = brain.now - 600_000
        assertEquals(PassResult.Done, engine.pass())
        assertTrue(state().entry(id).onBrain)
    }

    @Test
    fun transcripts_are_fetched_once_and_cached_sealed() {
        val id = spoken()
        engine.pass()
        brain.finishTranscript(id)
        engine.pass()
        val cache = TranscriptCache(root, { listOf(device) }, OAEP_SHA256)
        val t = cache.read(id, deviceKeys.private)
        assertNotNull(t)
        assertEquals(listOf("Synthetic tone one.", "نغمة تجريبية"), t!!.sentences.map { it.text })
        val raw = File(root, "$id/transcript.pdy").readBytes()
        assertFalse("sealed, no plaintext", String(raw, Charsets.ISO_8859_1).contains("Synthetic"))
        brain.calls.clear()
        engine.pass()
        assertFalse(brain.calls.any { it.endsWith("/transcript") })
        brain.finishTranscript(id, "A second run.")
        engine.pass()
        assertEquals("A second run.", cache.read(id, deviceKeys.private)!!.sentences[0].text)
    }

    @Test
    fun analyses_are_fetched_once_and_cached_sealed() {
        val id = spoken()
        engine.pass()
        brain.finishTranscript(id)
        brain.finishAnalysis(id)
        engine.pass()
        val a = analyses().read(id, deviceKeys.private)!!
        assertEquals(listOf("وادي دجلة"), a.mentions.map { it.name })
        brain.calls.clear()
        engine.pass()
        assertFalse("same etag: not asked", brain.calls.any { it.endsWith("/analysis") })
        brain.finishAnalysis(id, place = "the Corniche")
        engine.pass()
        assertEquals("the Corniche", analyses().read(id, deviceKeys.private)!!.mentions[0].name)
    }

    @Test
    fun an_analysis_the_brain_no_longer_serves_does_not_fail_the_pass() {
        val id = spoken()
        engine.pass()
        brain.finishTranscript(id)
        brain.finishAnalysis(id)
        brain.analysisGone += id // listed in the feed, 404 on the route
        assertEquals(PassResult.Done, engine.pass())
        assertFalse(analyses().has(id))
    }

    @Test
    fun a_confirmed_purge_takes_the_cached_analysis_with_it() {
        val id = spoken()
        engine.pass()
        brain.finishTranscript(id)
        brain.finishAnalysis(id)
        engine.pass()
        assertTrue(File(root, "$id/analysis.pdy").isFile)
        assertFalse(engine.deleteEverywhere(id))
        engine.pass()
        brain.purge(id)
        engine.pass()
        assertFalse(File(root, "$id/analysis.pdy").exists())
        assertEquals(null, state().entry(id).analysis)
    }

    @Test
    fun refresh_reads_deferred_without_a_new_seq() {
        val id = spoken()
        engine.pass()
        brain.finishTranscript(id)
        engine.pass()
        assertEquals("waiting", state().entry(id).analysis!!.status)
        val cursor = state().cursor
        brain.analysisStatus[id] = "deferred"
        engine.refreshEntries(listOf(id))
        assertEquals("deferred", state().entry(id).analysis!!.status)
        assertEquals(cursor, state().cursor)
    }

    @Test
    fun refresh_is_quiet_offline_and_skips_entries_the_brain_lacks() {
        val id = spoken()
        engine.pass()
        brain.analysisStatus[id] = "running"
        brain.offline = 1
        engine.refreshEntries(listOf(id))
        assertEquals("none", state().entry(id).analysis!!.status)
        engine.refreshEntries(listOf(spoken(chunks = 3), id)) // the first never left the phone
        assertEquals("running", state().entry(id).analysis!!.status)
    }

    @Test
    fun refresh_goes_on_past_a_bad_answer_for_one_entry() {
        val first = spoken()
        val second = spoken(chunks = 3)
        engine.pass()
        brain.analysisStatus[second] = "running"
        brain.garbled += first
        engine.refreshEntries(listOf(first, second))
        assertEquals("running", state().entry(second).analysis!!.status)
    }

    @Test
    fun refresh_is_quiet_when_the_state_cannot_be_saved() {
        val id = spoken()
        engine.pass()
        brain.analysisStatus[id] = "running"
        File(dir, "sync/state.json.tmp").mkdirs() // in the way of the atomic write
        engine.refreshEntries(listOf(id))
        assertEquals("none", state().entry(id).analysis!!.status)
    }
}
