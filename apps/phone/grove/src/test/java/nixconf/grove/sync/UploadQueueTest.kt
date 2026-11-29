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

    @Test
    fun delete_pending_until_purged_or_withdrawn() {
        assertFalse(EntrySync().deletePending)
        assertTrue(EntrySync(purgeWanted = true).deletePending)
        assertFalse(EntrySync(purgeWanted = true, purged = true).deletePending)
        assertFalse(EntrySync(purgeWanted = false).deletePending)
    }
}
