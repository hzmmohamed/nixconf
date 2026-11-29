package nixconf.phone.lab

import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import nixconf.phone.drafts.DraftStatus
import nixconf.phone.drafts.DraftStore
import nixconf.phone.drafts.TIER_WORK
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LabLedgerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneOffset.UTC

    // Wednesday 2026-11-25, 12:00 UTC.
    private var now = LocalDateTime.of(2026, 11, 25, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val drafts by lazy { DraftStore(File(tmp.root, "drafts"), { now }) }
    private val ledger by lazy { LabLedger(File(tmp.root, "lab")) }
    private val day = 24L * 3_600_000

    private fun finished(status: DraftStatus = DraftStatus.DELIVERED, tier: String = "personal", text: String = "an invented line") =
        drafts.create("en", tier = tier).let { d -> d.copy(status = status, text = text).also(drafts::update) }

    @Test
    fun counts_today_week_total_tiers_and_uploads() {
        now -= 3 * day // Sunday: last week
        finished()
        now += 2 * day // Tuesday
        finished(tier = TIER_WORK)
        now += day // Wednesday, today
        val sent = finished()
        drafts.update(drafts.load(sent.id)!!.copy(uploadedMs = now))
        finished(DraftStatus.CANCELLED)
        drafts.create("en") // pending: not finished, not counted
        ledger.sync(drafts.finished())
        assertEquals(
            LabCounts(today = 1, week = 2, total = 3, personal = 2, work = 1, uploaded = 1, waiting = 2, cancelled = 1),
            ledger.counts(now, zone),
        )
    }

    @Test
    fun counts_survive_pruning() {
        finished()
        finished(tier = TIER_WORK)
        ledger.sync(drafts.finished())
        now += 40 * day
        drafts.prune(keepDays = 7, unsentDays = 30)
        assertTrue(drafts.finished().isEmpty())
        ledger.sync(drafts.finished())
        val c = ledger.counts(now, zone)
        assertEquals(2, c.total)
        assertEquals(0, c.today)
        assertEquals(1, c.work)
    }

    @Test
    fun a_change_is_recorded_and_the_last_row_wins() {
        val d = finished()
        ledger.sync(drafts.finished())
        drafts.update(drafts.load(d.id)!!.copy(uploadedMs = now))
        ledger.sync(drafts.finished())
        ledger.sync(drafts.finished()) // unchanged: no new line
        assertEquals(2, File(tmp.root, "lab/ledger.jsonl").readLines().size)
        assertEquals(now, ledger.rows()[d.id]!!.uploadedMs)
        // Undone later: no longer a delivered dictation.
        drafts.update(drafts.load(d.id)!!.copy(status = DraftStatus.CANCELLED))
        ledger.sync(drafts.finished())
        assertEquals(0, ledger.counts(now, zone).total)
        assertEquals(1, ledger.counts(now, zone).cancelled)
    }

    @Test
    fun never_stores_text() {
        finished(text = "a secret invented sentence")
        ledger.sync(drafts.finished())
        ledger.recordAttempt(UploadAttempt(now, UploadOutcome.SENT, sent = 1))
        for (f in File(tmp.root, "lab").listFiles()!!) assertFalse(f.readText().contains("secret"))
    }

    @Test
    fun compacts_stale_lines() {
        val d = finished()
        repeat(200) {
            drafts.update(drafts.load(d.id)!!.copy(uploadedMs = it.toLong()))
            ledger.sync(drafts.finished())
        }
        assertTrue(File(tmp.root, "lab/ledger.jsonl").readLines().size < 100)
        assertEquals(199L, ledger.rows()[d.id]!!.uploadedMs)
    }

    @Test
    fun a_line_cut_short_is_skipped() {
        finished()
        ledger.sync(drafts.finished())
        File(tmp.root, "lab/ledger.jsonl").appendText("{\"id\":\"2026")
        assertEquals(1, ledger.counts(now, zone).total)
    }

    @Test
    fun last_attempt_round_trips() {
        assertNull(ledger.lastAttempt())
        val a = UploadAttempt(now, UploadOutcome.UNREACHABLE, sent = 2, waiting = 3)
        ledger.recordAttempt(a)
        assertEquals(a, ledger.lastAttempt())
    }

    @Test
    fun attempt_from_result() {
        assertNull(UploadAttempt.of(now, UploadResult(0, 0, false), 0))
        assertEquals(UploadOutcome.SENT, UploadAttempt.of(now, UploadResult(3, 1, false), 0)!!.outcome)
        assertEquals(UploadOutcome.REJECTED, UploadAttempt.of(now, UploadResult(0, 2, false), 2)!!.outcome)
        assertEquals(UploadOutcome.UNREACHABLE, UploadAttempt.of(now, UploadResult(1, 0, true), 4)!!.outcome)
    }

    @Test
    fun describes_in_plain_words() {
        val min = 60_000L
        assertEquals("Sent 3 · 10 min ago", describe(UploadAttempt(now - 10 * min, UploadOutcome.SENT, sent = 3), now))
        assertEquals("Sent 2, 1 rejected · just now", describe(UploadAttempt(now, UploadOutcome.SENT, sent = 2, rejected = 1), now))
        assertEquals("Waiting for Wi-Fi (2 drafts)", describe(UploadAttempt(now, UploadOutcome.METERED, waiting = 2), now))
        assertEquals("Hub unreachable · 2 h ago", describe(UploadAttempt(now - 120 * min, UploadOutcome.UNREACHABLE), now))
        assertEquals(
            "Sent 1, then hub unreachable · 3 d ago",
            describe(UploadAttempt(now - 3 * day, UploadOutcome.UNREACHABLE, sent = 1), now),
        )
        assertEquals("Hub rejected 1 draft · just now", describe(UploadAttempt(now, UploadOutcome.REJECTED, rejected = 1), now))
    }
}
