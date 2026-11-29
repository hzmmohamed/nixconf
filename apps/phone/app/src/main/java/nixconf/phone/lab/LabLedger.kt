package nixconf.phone.lab

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nixconf.phone.drafts.DraftStatus
import nixconf.phone.drafts.DraftSummary
import nixconf.phone.drafts.TIER_WORK

// What the Lab card counts, kept past the drafts' pruning: <dir>/ledger.jsonl
// holds one row per finished dictation (id, created, tier, delivered or
// cancelled, uploaded when known; never its text), appended when a row is new
// or changed (the last line per id wins) and rewritten once mostly stale;
// <dir>/last-upload.json the last upload attempt. Rows come from the drafts
// on disk (sync), so the count starts with the first sync of this version; an
// incognito draft, deleted when delivered, is never seen and never counted.

/** One finished dictation, as the ledger keeps it. */
@Serializable
data class LedgerRow(
    val id: String,
    val createdMs: Long,
    val tier: String,
    val status: DraftStatus,
    val uploadedMs: Long? = null,
)

@Serializable
enum class UploadOutcome {
    /** Sent [UploadAttempt.sent] (and maybe some were rejected). */
    @SerialName("sent") SENT,

    /** On a metered network: [UploadAttempt.waiting] drafts wait for Wi-Fi. */
    @SerialName("metered") METERED,

    /** The hub did not answer (after [UploadAttempt.sent], if any). */
    @SerialName("unreachable") UNREACHABLE,

    /** The hub refused every draft it was offered ([UploadAttempt.rejected]). */
    @SerialName("rejected") REJECTED,
}

@Serializable
data class UploadAttempt(
    val atMs: Long,
    val outcome: UploadOutcome,
    val sent: Int = 0,
    val rejected: Int = 0,
    val waiting: Int = 0,
) {
    companion object {
        /** The attempt [result] describes, or null for a run that had nothing to send. */
        fun of(atMs: Long, result: UploadResult, waiting: Int): UploadAttempt? {
            val outcome = when {
                result.unreachable -> UploadOutcome.UNREACHABLE
                result.sent == 0 && result.rejected > 0 -> UploadOutcome.REJECTED
                result.sent > 0 -> UploadOutcome.SENT
                else -> return null
            }
            return UploadAttempt(atMs, outcome, result.sent, result.rejected, waiting)
        }
    }
}

/** Delivered dictations on this phone (cancelled ones apart), for the Lab card. */
data class LabCounts(
    val today: Int = 0,
    val week: Int = 0,
    val total: Int = 0,
    val personal: Int = 0,
    val work: Int = 0,
    val uploaded: Int = 0,
    val waiting: Int = 0,
    val cancelled: Int = 0,
)

class LabLedger(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val rowsFile = File(dir, "ledger.jsonl")
    private val attemptFile = File(dir, "last-upload.json")

    /** Rows by id (the last line wins); a line cut short by a kill is skipped. */
    @Synchronized
    fun rows(): Map<String, LedgerRow> = readLines().second

    /**
     * Records every finished draft not yet in the ledger, or changed since
     * (undone, uploaded). A failed write is retried at the next sync.
     */
    @Synchronized
    fun sync(finished: List<DraftSummary>) = ignoringIo {
        val (lines, known) = readLines()
        val fresh = finished.map { LedgerRow(it.id, it.createdMs, it.tier, it.status, it.uploadedMs) }
            .filter { known[it.id] != it }
        if (fresh.isEmpty()) return@ignoringIo
        dir.mkdirs()
        val all = known + fresh.associateBy { it.id }
        if (lines + fresh.size > 2 * all.size + COMPACT_SLACK) {
            write(rowsFile, all.values.sortedBy { it.createdMs }.joinToString("") { encode(it) })
        } else {
            FileOutputStream(rowsFile, true).use {
                it.write(fresh.joinToString("") { encode(it) }.toByteArray())
                it.fd.sync()
            }
        }
    }

    @Synchronized
    fun lastAttempt(): UploadAttempt? = try {
        json.decodeFromString(UploadAttempt.serializer(), attemptFile.readText())
    } catch (e: Exception) {
        null
    }

    @Synchronized
    fun recordAttempt(attempt: UploadAttempt) = ignoringIo {
        dir.mkdirs()
        write(attemptFile, json.encodeToString(UploadAttempt.serializer(), attempt))
    }

    /** The counts at [nowMs]: today and this week (from Monday) in [zone]. */
    fun counts(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): LabCounts {
        val rows = rows().values
        val day = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val todayMs = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val weekMs = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).atStartOfDay(zone).toInstant().toEpochMilli()
        val done = rows.filter { it.status == DraftStatus.DELIVERED }
        return LabCounts(
            today = done.count { it.createdMs >= todayMs },
            week = done.count { it.createdMs >= weekMs },
            total = done.size,
            personal = done.count { it.tier != TIER_WORK },
            work = done.count { it.tier == TIER_WORK },
            uploaded = done.count { it.uploadedMs != null },
            waiting = done.count { it.uploadedMs == null },
            cancelled = rows.count { it.status == DraftStatus.CANCELLED },
        )
    }

    // The ledger only feeds the Lab card: a full disk must not stop a dictation.
    private inline fun ignoringIo(block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            // Kept as it was.
        }
    }

    private fun encode(row: LedgerRow) = json.encodeToString(LedgerRow.serializer(), row) + "\n"

    private fun readLines(): Pair<Int, Map<String, LedgerRow>> {
        if (!rowsFile.isFile) return 0 to emptyMap()
        val lines = rowsFile.readLines().filter { it.isNotBlank() }
        val rows = LinkedHashMap<String, LedgerRow>()
        for (line in lines) {
            try {
                json.decodeFromString(LedgerRow.serializer(), line).let { rows[it.id] = it }
            } catch (e: Exception) {
                // Cut short by a kill: the next sync writes it again.
            }
        }
        return lines.size to rows
    }

    // Atomically: tmp file, fsync, rename.
    private fun write(file: File, text: String) {
        val tmp = File(dir, "${file.name}.tmp")
        FileOutputStream(tmp).use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        if (!tmp.renameTo(file)) throw IOException("cannot write $file")
    }

    companion object {
        private const val COMPACT_SLACK = 64
    }
}

/** The last upload in plain words, e.g. "Sent 3 · 10 min ago", "Waiting for Wi-Fi (2 drafts)". */
fun describe(attempt: UploadAttempt, nowMs: Long): String {
    val ago = ago(nowMs - attempt.atMs)
    val drafts = { n: Int -> if (n == 1) "1 draft" else "$n drafts" }
    return when (attempt.outcome) {
        UploadOutcome.SENT -> "Sent ${attempt.sent}" + (if (attempt.rejected > 0) ", ${attempt.rejected} rejected" else "") + " · $ago"
        UploadOutcome.METERED -> "Waiting for Wi-Fi (${drafts(attempt.waiting)})"
        UploadOutcome.UNREACHABLE -> (if (attempt.sent > 0) "Sent ${attempt.sent}, then hub unreachable" else "Hub unreachable") + " · $ago"
        UploadOutcome.REJECTED -> "Hub rejected ${drafts(attempt.rejected)} · $ago"
    }
}

/** "just now", "10 min ago", "2 h ago", "3 d ago". */
fun ago(ms: Long): String {
    val min = ms.coerceAtLeast(0) / 60_000
    return when {
        min < 1 -> "just now"
        min < 60 -> "$min min ago"
        min < 48 * 60 -> "${min / 60} h ago"
        else -> "${min / (24 * 60)} d ago"
    }
}
