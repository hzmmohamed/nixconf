package nixconf.grove.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The queue's pure rules (protocol §5.2-§5.4, §6.1): order, idempotency, revs, 4xx handling, backoff. */
class UploadQueueTest {
    private val a = "01M7Q5CQG00VKP61JMHXG1PGJ8"
    private val b = "01M7Q5CQG00VKP61JMHXG1PGJ9"

    private fun stamp(sha: String, mtime: Long = 1000, brain: Boolean = true, frames: Boolean = true) =
        FileStamp(size = 500, mtime = mtime, sha256 = sha, sendLength = if (frames) 500 else 100, headerLength = 100, hasBrain = brain, checkedFor = "brain:x")

    private fun result(id: String, file: String, sha: String, rev: Long? = null) = UploadResult(id, file, "stored", sha, rev, 500)

    @Test
    fun backoff_doubles_from_30_s_to_an_hour() {
        assertEquals(0, UploadQueue.retryDelayMs(0))
        assertEquals(listOf(30_000L, 60_000, 120_000, 240_000, 480_000, 960_000, 1_920_000, 3_600_000, 3_600_000), (1..9).map(UploadQueue::retryDelayMs))
        assertEquals(3_600_000, UploadQueue.retryDelayMs(500))
    }

    @Test
    fun oldest_entry_first_audio_before_meta_active_skipped() {
        val locals = listOf(LocalEntry(b, stamp("mb"), stamp("ab")), LocalEntry(a, stamp("ma"), stamp("aa")))
        var s = SyncState()
        assertEquals(UploadTask.Audio(a, stamp("aa")), UploadQueue.next(s, locals, activeId = null))
        assertEquals(UploadTask.Audio(b, stamp("ab")), UploadQueue.next(s, locals, activeId = a))
        s = UploadQueue.applied(s, UploadTask.Audio(a, stamp("aa")), UploadOutcome.Stored(result(a, "audio", "aa")))
        assertEquals(UploadTask.Meta(a, stamp("ma"), 1000), UploadQueue.next(s, locals, null))
        s = UploadQueue.applied(s, UploadTask.Meta(a, stamp("ma"), 1000), UploadOutcome.Stored(result(a, "meta", "ma", 1000)))
        assertEquals(b, UploadQueue.next(s, locals, null)!!.id)
        assertTrue(s.entry(a).onBrain)
    }

    @Test
    fun nothing_without_the_brain_recipient_or_frames() {
        val locals = listOf(LocalEntry(a, stamp("m", brain = false), stamp("au", brain = false)), LocalEntry(b, null, stamp("x", frames = false)))
        assertNull(UploadQueue.next(SyncState(), locals, null))
        val sum = UploadQueue.summary(SyncState(), locals, null)
        assertEquals(1, sum.waiting)
        assertEquals(1, sum.needsUnlock)
    }

    @Test
    fun same_bytes_are_not_sent_twice() {
        val locals = listOf(LocalEntry(a, stamp("m"), stamp("au")))
        var s = SyncState().with(a) { it.copy(brainAudio = FileRef("au", 500), brainMeta = FileRef("m", 500, 1000)) }
        assertNull(UploadQueue.next(s, locals, null))
        assertEquals(0, UploadQueue.summary(s, locals, null).waiting)
        // A newer local meta (a hide, a mood edit) goes again with a larger rev.
        val newer = listOf(LocalEntry(a, stamp("m2", mtime = 900), stamp("au")))
        assertEquals(UploadTask.Meta(a, stamp("m2", mtime = 900), 1001), UploadQueue.next(s, newer, null))
        s = s.with(a) { it.copy(lastRev = 5000) }
        assertEquals(5001, (UploadQueue.next(s, newer, null) as UploadTask.Meta).rev)
    }

    @Test
    fun a_lost_answer_is_retried_with_the_same_rev() {
        val m = stamp("m", mtime = 2000)
        val task = UploadTask.Meta(a, m, 2000)
        val s = UploadQueue.sending(SyncState(), task)
        assertEquals(2000, s.entry(a).lastRev)
        assertEquals(task, UploadQueue.next(s, listOf(LocalEntry(a, m, null)), null))
        // ...but different bytes get a new one.
        assertEquals(2001, (UploadQueue.next(s, listOf(LocalEntry(a, stamp("m2", mtime = 1500), null)), null) as UploadTask.Meta).rev)
    }

    @Test
    fun stale_rev_is_done_rev_conflict_bumps() {
        val m = stamp("m", mtime = 2000)
        val locals = listOf(LocalEntry(a, m, null))
        val task = UploadTask.Meta(a, m, 2000)
        val stale = UploadQueue.applied(UploadQueue.sending(SyncState(), task), task, UploadOutcome.StaleRev(9000))
        assertNull(UploadQueue.next(stale, locals, null))
        assertEquals(9000, stale.entry(a).lastRev)
        // Even after the feed reports the brain's (other) meta, this local one stays settled.
        val fed = UploadQueue.withFeed(stale, Changes(listOf(FeedEntry(a, 3, meta = FileRef("other", 10, 9000))), 3, false))
        assertNull(UploadQueue.next(fed, locals, null))
        assertEquals(0, UploadQueue.summary(fed, locals, null).waiting)

        val conflict = UploadQueue.applied(UploadQueue.sending(SyncState(), task), task, UploadOutcome.RevConflict(2000))
        assertEquals(UploadTask.Meta(a, m, 2001), UploadQueue.next(conflict, locals, null))
    }

    @Test
    fun a_4xx_is_kept_and_counted_but_not_looped() {
        val au = stamp("au")
        val locals = listOf(LocalEntry(a, stamp("m"), au))
        val s = UploadQueue.applied(SyncState(), UploadTask.Audio(a, au), UploadOutcome.Rejected("not_prefix"))
        assertEquals(UploadTask.Meta(a, stamp("m"), 1000), UploadQueue.next(s, locals, null))
        val done = UploadQueue.applied(s, UploadTask.Meta(a, stamp("m"), 1000), UploadOutcome.Stored(result(a, "meta", "m", 1000)))
        assertNull(UploadQueue.next(done, locals, null))
        assertEquals(1, UploadQueue.summary(done, locals, null).rejected)
        // A changed file (e.g. re-wrapped) is tried again.
        assertEquals(UploadTask.Audio(a, stamp("au2")), UploadQueue.next(done, listOf(LocalEntry(a, stamp("m"), stamp("au2"))), null))
    }

    @Test
    fun purged_entries_stop_for_good() {
        val locals = listOf(LocalEntry(a, stamp("m"), stamp("au")))
        val s = UploadQueue.applied(SyncState(), UploadTask.Audio(a, stamp("au")), UploadOutcome.Purged)
        assertNull(UploadQueue.next(s, locals, null))
        val fed = UploadQueue.withFeed(SyncState(), Changes(listOf(FeedEntry(a, 9, purged = true)), 9, false))
        assertTrue(fed.entry(a).purged)
        assertEquals(9, fed.cursor)
        assertNull(UploadQueue.next(fed, locals, null))
    }

    @Test
    fun purge_requests_follow_the_wish() {
        var s = SyncState().with(a) { it.copy(brainMeta = FileRef("m", 1, 1), purgeWanted = true) }
        assertEquals(UploadTask.Purge(a, true), UploadQueue.next(s, emptyList(), null))
        s = UploadQueue.applied(s, UploadTask.Purge(a, true), UploadOutcome.PurgeSet(true))
        assertNull(UploadQueue.next(s, emptyList(), null))
        s = s.with(a) { it.copy(purgeWanted = false) }
        assertEquals(UploadTask.Purge(a, false), UploadQueue.next(s, emptyList(), null))
        // Never for an entry the brain doesn't hold.
        assertNull(UploadQueue.next(SyncState().with(b) { it.copy(purgeWanted = true) }, emptyList(), null))
    }

    @Test
    fun feed_and_transcripts_to_fetch() {
        val t = TranscriptRef("done", "RUN1", "m", "\"RUN1.1\"", 5)
        var s = UploadQueue.withFeed(
            SyncState(cursor = 2),
            Changes(listOf(FeedEntry(a, 4, FileRef("m", 1, 7), FileRef("au", 2), transcript = t), FeedEntry(b, 5, transcript = TranscriptRef("queued"))), 5, false),
        )
        assertEquals(5, s.cursor)
        assertEquals(7, s.entry(a).lastRev)
        assertEquals(listOf(a), UploadQueue.transcriptsToFetch(s, setOf(a, b)))
        assertEquals(emptyList<String>(), UploadQueue.transcriptsToFetch(s, setOf(b)))
        s = s.with(a) { it.copy(cachedEtag = "\"RUN1.1\"") }
        assertEquals(emptyList<String>(), UploadQueue.transcriptsToFetch(s, setOf(a, b)))
        s = UploadQueue.withFeed(s, Changes(listOf(FeedEntry(a, 6, FileRef("m", 1, 7), FileRef("au", 2), transcript = t.copy(etag = "\"RUN1.2\""))), 6, false))
        assertEquals(listOf(a), UploadQueue.transcriptsToFetch(s, setOf(a)))
        // A cursor never goes back.
        assertEquals(6, UploadQueue.withFeed(s, Changes(emptyList(), 0, false)).cursor)
    }

    @Test
    fun summary_counts() {
        val locals = listOf(LocalEntry(a, stamp("m"), stamp("au")), LocalEntry(b, stamp("mb"), null))
        val s = SyncState().with(a) { it.copy(brainAudio = FileRef("au", 500), brainMeta = FileRef("m", 500, 1), transcript = TranscriptRef("done")) }
        assertEquals(SyncSummary(waiting = 1, waitingBytes = 500, needsUnlock = 0, rejected = 0, transcribed = 1, transcribable = 1), UploadQueue.summary(s, locals, null))
        assertEquals(0, UploadQueue.summary(s, locals, activeId = b).waiting)
    }

    private val p1 = "01M7Q5CQG00VKP61JMHXG1PGK1"
    private val p2 = "01M7Q5CQG00VKP61JMHXG1PGK2"
    private val photosOn = SyncState(photosSupported = true)

    @Test
    fun photos_go_between_audio_and_meta() {
        // Listed out of order: sent by id (ULIDs sort by time, so that's the order they were added).
        val locals = listOf(LocalEntry(a, stamp("m"), stamp("au"), mapOf(p2 to stamp("q2"), p1 to stamp("q1"))))
        var s = photosOn
        val sent = ArrayList<UploadTask>()
        while (true) {
            val task = UploadQueue.next(s, locals, null) ?: break
            sent += task
            val r = when (task) {
                is UploadTask.Audio -> result(a, "audio", task.stamp.sha256)
                is UploadTask.Photo -> result(a, "photo", task.stamp.sha256)
                is UploadTask.Meta -> result(a, "meta", task.stamp.sha256, task.rev)
                is UploadTask.Purge -> error("no purge")
            }
            s = UploadQueue.applied(s, task, UploadOutcome.Stored(r))
        }
        assertEquals(listOf(UploadTask.Audio(a, stamp("au")), UploadTask.Photo(a, p1, stamp("q1")), UploadTask.Photo(a, p2, stamp("q2")), UploadTask.Meta(a, stamp("m"), 1000)), sent)
        assertEquals(mapOf(p1 to FileRef("q1", 500), p2 to FileRef("q2", 500)), s.entry(a).brainPhotos)
        assertEquals(0, UploadQueue.summary(s, locals, null).photosWaiting)
        assertEquals(0, UploadQueue.summary(s, locals, null).waiting)
    }

    @Test
    fun rejected_photo_does_not_hold_meta() {
        val hidden = stamp("m-hidden", mtime = 3000)
        val locals = listOf(LocalEntry(a, hidden, null, mapOf(p1 to stamp("q1"))))
        val photo = UploadTask.Photo(a, p1, stamp("q1"))
        assertEquals(photo, UploadQueue.next(photosOn, locals, null))
        val s = UploadQueue.applied(photosOn, photo, UploadOutcome.Rejected("bad_file"))
        assertEquals(listOf(Rejection("photo-$p1", "q1", "bad_file")), s.entry(a).rejected)
        // The hide still reaches the brain, and the refused photo isn't looped.
        assertEquals(UploadTask.Meta(a, hidden, 3000), UploadQueue.next(s, locals, null))
        val done = UploadQueue.applied(s, UploadTask.Meta(a, hidden, 3000), UploadOutcome.Stored(result(a, "meta", "m-hidden", 3000)))
        assertNull(UploadQueue.next(done, locals, null))
        val sum = UploadQueue.summary(done, locals, null)
        assertEquals(1, sum.rejected)
        assertEquals(0, sum.photosWaiting)
        assertEquals(0, sum.waiting)
    }

    @Test
    fun unsupported_brain_skips_photos_but_sends_meta() {
        val locals = listOf(LocalEntry(a, stamp("m"), null, mapOf(p1 to stamp("q1"))))
        for (supported in listOf(null, false)) {
            val s = SyncState(photosSupported = supported)
            assertEquals(UploadTask.Meta(a, stamp("m"), 1000), UploadQueue.next(s, locals, null))
            val done = UploadQueue.applied(s, UploadTask.Meta(a, stamp("m"), 1000), UploadOutcome.Stored(result(a, "meta", "m", 1000)))
            assertNull(UploadQueue.next(done, locals, null))
            val sum = UploadQueue.summary(done, locals, null)
            assertEquals(1, sum.photosWaiting)
            assertEquals(supported == false, sum.brainNeedsUpdate)
        }
        // Not yet known: the photo counts as waiting like any file; known missing: only as a photo.
        assertEquals(1, UploadQueue.summary(SyncState().with(a) { it.copy(brainMeta = FileRef("m", 500, 1000)) }, locals, null).waiting)
        assertEquals(0, UploadQueue.summary(SyncState(photosSupported = false).with(a) { it.copy(brainMeta = FileRef("m", 500, 1000)) }, locals, null).waiting)
        // A photo without the brain recipient waits for the re-wrap.
        val unwrapped = listOf(LocalEntry(a, null, null, mapOf(p1 to stamp("q1", brain = false))))
        assertNull(UploadQueue.next(photosOn, unwrapped, null))
        assertEquals(1, UploadQueue.summary(photosOn, unwrapped, null).needsUnlock)
    }

    @Test
    fun photo_404_marks_unsupported() {
        val locals = listOf(LocalEntry(a, stamp("m"), null, mapOf(p1 to stamp("q1"))))
        val photo = UploadTask.Photo(a, p1, stamp("q1"))
        val s = UploadQueue.applied(photosOn, photo, UploadOutcome.Unsupported)
        assertEquals(false, s.photosSupported)
        assertEquals(emptyList<Rejection>(), s.entry(a).rejected)
        assertEquals(UploadTask.Meta(a, stamp("m"), 1000), UploadQueue.next(s, locals, null))
        // Once the brain is updated, the same photo goes.
        assertEquals(photo, UploadQueue.next(s.copy(photosSupported = true), locals, null))
    }

    @Test
    fun photo_retry_after_rewrap() {
        val s = UploadQueue.applied(photosOn, UploadTask.Photo(a, p1, stamp("q1", brain = true)), UploadOutcome.Rejected("wrong_recipient"))
        assertNull(UploadQueue.next(s, listOf(LocalEntry(a, null, null, mapOf(p1 to stamp("q1")))), null))
        val rewrapped = listOf(LocalEntry(a, null, null, mapOf(p1 to stamp("q1b"))))
        assertEquals(UploadTask.Photo(a, p1, stamp("q1b")), UploadQueue.next(s, rewrapped, null))
        val stored = UploadQueue.applied(s, UploadTask.Photo(a, p1, stamp("q1b")), UploadOutcome.Stored(result(a, "photo", "q1b")))
        assertEquals(emptyList<Rejection>(), stored.entry(a).rejected)
        assertNull(UploadQueue.next(stored, rewrapped, null))
    }

    @Test
    fun a_rewrapped_photo_goes_again_and_replaces_the_stored_one() {
        // The brain takes the same frames under a new header (§5.4 re-wrap): 200 stored, not 409.
        val photo = UploadTask.Photo(a, p1, stamp("q1"))
        val s = UploadQueue.applied(photosOn, photo, UploadOutcome.Stored(result(a, "photo", "q1")))
        assertNull(UploadQueue.next(s, listOf(LocalEntry(a, null, null, mapOf(p1 to stamp("q1")))), null))
        val rewrapped = listOf(LocalEntry(a, null, null, mapOf(p1 to stamp("q1b"))))
        val again = UploadTask.Photo(a, p1, stamp("q1b"))
        assertEquals(again, UploadQueue.next(s, rewrapped, null))
        val stored = UploadQueue.applied(s, again, UploadOutcome.Stored(result(a, "photo", "q1b")))
        assertEquals(mapOf(p1 to FileRef("q1b", 500)), stored.entry(a).brainPhotos)
        assertNull(UploadQueue.next(stored, rewrapped, null))
    }

    @Test
    fun photos_failing_this_pass_let_the_meta_go() {
        val hidden = stamp("m-hidden", mtime = 3000)
        val locals = listOf(LocalEntry(a, hidden, null, mapOf(p1 to stamp("q1"), p2 to stamp("q2"))), LocalEntry(b, stamp("mb"), null))
        assertEquals(UploadTask.Photo(a, p1, stamp("q1")), UploadQueue.next(photosOn, locals, null))
        // p1 failed retryably (5xx, network): the rest of a's photos wait for the next pass, its meta doesn't.
        assertEquals(UploadTask.Meta(a, hidden, 3000), UploadQueue.next(photosOn, locals, null, photosFailed = setOf(a)))
        val done = UploadQueue.applied(photosOn, UploadTask.Meta(a, hidden, 3000), UploadOutcome.Stored(result(a, "meta", "m-hidden", 3000)))
        assertEquals(b, UploadQueue.next(done, locals, null, photosFailed = setOf(a))!!.id)
        // Nothing recorded: the next pass starts with the photo again.
        assertEquals(UploadTask.Photo(a, p1, stamp("q1")), UploadQueue.next(done, locals, null))
        assertEquals(2, UploadQueue.summary(done, locals, null).photosWaiting)
    }

    @Test
    fun photos_over_the_brain_cap_are_not_queued_but_wait() {
        val big = stamp("q1").copy(size = 9_000, sendLength = 9_000)
        val locals = listOf(LocalEntry(a, stamp("m"), null, mapOf(p1 to big, p2 to stamp("q2"))))
        val capped = photosOn.copy(maxPhotoBytes = 8_999)
        assertEquals(UploadTask.Photo(a, p2, stamp("q2")), UploadQueue.next(capped, locals, null))
        val s = UploadQueue.applied(capped, UploadTask.Photo(a, p2, stamp("q2")), UploadOutcome.Stored(result(a, "photo", "q2")))
        assertEquals(UploadTask.Meta(a, stamp("m"), 1000), UploadQueue.next(s, locals, null))
        val done = UploadQueue.applied(s, UploadTask.Meta(a, stamp("m"), 1000), UploadOutcome.Stored(result(a, "meta", "m", 1000)))
        assertNull(UploadQueue.next(done, locals, null))
        val sum = UploadQueue.summary(done, locals, null)
        assertEquals(1, sum.photosWaiting)
        assertEquals(0, sum.rejected)
        // Exactly at the cap goes; a brain that takes more sends it.
        assertEquals(UploadTask.Photo(a, p1, big), UploadQueue.next(done.copy(maxPhotoBytes = 9_000), locals, null))
    }

    @Test
    fun purge_clears_photos() {
        val withPhoto = photosOn.with(a) { it.copy(brainMeta = FileRef("m", 1, 1), brainPhotos = mapOf(p1 to FileRef("q1", 500))) }
        val photo = UploadTask.Photo(a, p1, stamp("q2"))
        assertEquals(emptyMap<String, FileRef>(), UploadQueue.applied(withPhoto, photo, UploadOutcome.Purged).entry(a).brainPhotos)
        val fed = UploadQueue.withFeed(withPhoto, Changes(listOf(FeedEntry(a, 9, purged = true)), 9, false))
        assertEquals(emptyMap<String, FileRef>(), fed.entry(a).brainPhotos)
        // An ordinary feed row doesn't carry photos: what the uploads learnt stays.
        val row = UploadQueue.withFeed(withPhoto, Changes(listOf(FeedEntry(a, 10, meta = FileRef("m", 1, 1))), 10, false))
        assertEquals(mapOf(p1 to FileRef("q1", 500)), row.entry(a).brainPhotos)
    }

    @Test
    fun old_state_decodes_with_photo_defaults() {
        val old = """{"cursor":3,"entries":{"$a":{"lastRev":5}}}"""
        val s = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(SyncState.serializer(), old)
        assertNull(s.photosSupported)
        assertNull(s.maxPhotoBytes)
        assertEquals(emptyMap<String, FileRef>(), s.entry(a).brainPhotos)
        assertEquals(emptyMap<String, FileStamp>(), s.entry(a).photoStamps)
    }

    @Test
    fun delete_pending_until_purged_or_withdrawn() {
        assertFalse(EntrySync().deletePending)
        assertTrue(EntrySync(purgeWanted = true).deletePending)
        assertFalse(EntrySync(purgeWanted = true, purged = true).deletePending)
        assertFalse(EntrySync(purgeWanted = false).deletePending)
    }

    @Test
    fun analyses_to_fetch_skip_hidden_purged_and_cached() {
        val done = AnalysisRef("done", etag = "\"R.1\"")
        val s = SyncState()
            .with(a) { it.copy(analysis = done) }
            .with(b) { it.copy(analysis = done) }
        assertEquals(listOf(a, b), UploadQueue.analysesToFetch(s, setOf(b, a)))
        assertEquals(listOf(b), UploadQueue.analysesToFetch(s, setOf(b)))
        assertEquals(listOf(b), UploadQueue.analysesToFetch(s.with(a) { it.copy(hidden = true) }, setOf(a, b)))
        assertEquals(listOf(b), UploadQueue.analysesToFetch(s.with(a) { it.copy(purged = true) }, setOf(a, b)))
        assertEquals(listOf(b), UploadQueue.analysesToFetch(s.with(a) { it.copy(cachedAnalysisEtag = "\"R.1\"") }, setOf(a, b)))
        assertEquals(listOf(b), UploadQueue.analysesToFetch(s.with(a) { it.copy(analysis = AnalysisRef("queued")) }, setOf(a, b)))
    }

    @Test
    fun an_older_analysis_is_fetched_while_a_new_one_runs() {
        val s = UploadQueue.withFeed(SyncState(), Changes(listOf(FeedEntry(a, 4, analysis = AnalysisRef("running", etag = "\"R.1\""))), 4, false))
        assertEquals(listOf(a), UploadQueue.analysesToFetch(s, setOf(a)))
        val purged = UploadQueue.withFeed(s, Changes(listOf(FeedEntry(a, 5, purged = true)), 5, false))
        assertNull(purged.entry(a).analysis)
    }

    @Test
    fun a_refresh_kicks_a_pass_only_when_it_found_something_to_fetch() {
        val s = SyncState()
            .with(a) { it.copy(transcript = TranscriptRef("done", etag = "\"RUN1.1\"")) }
            .with(b) { it.copy(analysis = AnalysisRef("done", etag = "\"R.1\""), cachedAnalysisEtag = "\"R.1\"") }
        assertTrue(UploadQueue.fetchWaits(s, listOf(a)))
        assertFalse(UploadQueue.fetchWaits(s, listOf(b)))
        assertFalse(UploadQueue.fetchWaits(s.with(a) { it.copy(cachedEtag = "\"RUN1.1\"") }, listOf(a, b)))
        assertTrue(UploadQueue.fetchWaits(s.with(b) { it.copy(analysis = AnalysisRef("done", etag = "\"R.2\"")) }, listOf(b)))
        assertFalse(UploadQueue.fetchWaits(s, emptyList()))
    }
}
