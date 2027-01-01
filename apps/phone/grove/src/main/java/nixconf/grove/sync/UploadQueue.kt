package nixconf.grove.sync

import kotlinx.serialization.Serializable

// What Grove knows about the brain's copy of each entry, and the pure rules for what to send
// next (protocol §5.4): one upload at a time, oldest entry first, audio, photos, then meta
// (photos never hold meta back: one failing this pass lets its entry's meta go first); a 4xx is
// never retried for the same bytes; network and 5xx errors back off 30 s doubling to 1 h.
// No entry content here: ids, sizes, SHA-256s of ciphertext, revs, transcript states.

/** One sealed file on the phone, as last measured (size + mtime unchanged = same bytes). */
@Serializable
data class FileStamp(
    val size: Long,
    val mtime: Long,
    /** SHA-256 of the first [sendLength] bytes: what an upload sends. */
    val sha256: String,
    /** Whole frames only (§5.3): less than [size] when a crash left a partial frame. */
    val sendLength: Long,
    val headerLength: Int,
    /** Whether the header already carries the brain's `brain:<fp>` recipient ([checkedFor]). */
    val hasBrain: Boolean,
    val checkedFor: String? = null,
) {
    val hasFrames: Boolean get() = sendLength > headerLength
}

/** An entry directory as the scan found it; [photos] by photo id. */
data class LocalEntry(val id: String, val meta: FileStamp?, val audio: FileStamp?, val photos: Map<String, FileStamp> = emptyMap())

/** A 4xx for exactly these bytes of [file]: not sent again until the file changes. */
@Serializable
data class Rejection(val file: String, val sha256: String, val code: String)

/** The meta upload in flight: a retry of the same bytes re-sends the same rev. */
@Serializable
data class MetaAttempt(val sha256: String, val rev: Long)

@Serializable
data class EntrySync(
    /** What the brain has, from upload answers and the change feed. */
    val brainMeta: FileRef? = null,
    val brainAudio: FileRef? = null,
    /** By photo id, from photo upload answers only (the change feed doesn't carry photos). */
    val brainPhotos: Map<String, FileRef> = emptyMap(),
    /** The highest meta rev sent or seen: the next one is larger. */
    val lastRev: Long = 0,
    val metaAttempt: MetaAttempt? = null,
    /** A local meta the brain answered `stale_rev` for: a newer one is there, so this one is done. */
    val metaSettled: String? = null,
    val rejected: List<Rejection> = emptyList(),
    val purged: Boolean = false,
    /** What the user asked for on this phone (§7); null: never asked. */
    val purgeWanted: Boolean? = null,
    val brainPurgeRequested: Boolean = false,
    val hidden: Boolean = false,
    val transcript: TranscriptRef? = null,
    /** ETag of the transcript cached sealed as `transcript.pdy`. */
    val cachedEtag: String? = null,
    val analysis: AnalysisRef? = null,
    /** ETag of the analysis cached sealed as `analysis.pdy`. */
    val cachedAnalysisEtag: String? = null,
    val metaStamp: FileStamp? = null,
    val audioStamp: FileStamp? = null,
    val photoStamps: Map<String, FileStamp> = emptyMap(),
) {
    val onBrain: Boolean get() = brainMeta != null || brainAudio != null

    /** Delete everywhere asked and not yet done: Hidden entries marks it, and Unhide calls it off. */
    val deletePending: Boolean get() = purgeWanted == true && !purged

    fun rejected(file: String, sha: String): Boolean = rejected.any { it.file == file && it.sha256 == sha }
}

@Serializable
data class SyncState(
    /** The change feed's cursor (§6.1). */
    val cursor: Long = 0,
    val entries: Map<String, EntrySync> = emptyMap(),
    /** Failed passes in a row (offline, unreachable, 5xx); 0 after one that reached the brain. */
    val failures: Int = 0,
    val lastSyncedAt: Long? = null,
    /** When the current run of failures began: "offline since 18:20". */
    val offlineSince: Long? = null,
    /** The brain said this device is revoked or unknown: nothing more until it pairs again. */
    val unpaired: Boolean = false,
    /** Whether the brain takes photos (§5.5: `max_photo_bytes` in `GET /v1/brain`); null: not asked yet. */
    val photosSupported: Boolean? = null,
    /** The brain's `max_photo_bytes`: a larger photo isn't sent (it would only get `413`), it waits. */
    val maxPhotoBytes: Long? = null,
) {
    fun entry(id: String): EntrySync = entries[id] ?: EntrySync()

    fun with(id: String, f: (EntrySync) -> EntrySync): SyncState = copy(entries = entries + (id to f(entry(id))))
}

const val FILE_META = "meta"
const val FILE_AUDIO = "audio"

/** A photo's key in [Rejection.file]. */
fun filePhoto(photoId: String) = "photo-$photoId"

sealed interface UploadTask {
    val id: String

    data class Audio(override val id: String, val stamp: FileStamp) : UploadTask

    data class Photo(override val id: String, val photoId: String, val stamp: FileStamp) : UploadTask

    data class Meta(override val id: String, val stamp: FileStamp, val rev: Long) : UploadTask

    data class Purge(override val id: String, val requested: Boolean) : UploadTask
}

/** How the brain answered one [UploadTask]. */
sealed interface UploadOutcome {
    data class Stored(val result: UploadResult) : UploadOutcome

    data class StaleRev(val storedRev: Long) : UploadOutcome

    data class RevConflict(val storedRev: Long) : UploadOutcome

    /** A 4xx that the same bytes would get again (422 codes, `not_prefix`, `too_large`, `bad_request`). */
    data class Rejected(val code: String) : UploadOutcome

    data object Purged : UploadOutcome

    /** `404` on the photo route: a brain from before photos (§5.4). Not a rejection: kept queued. */
    data object Unsupported : UploadOutcome

    data class PurgeSet(val requested: Boolean) : UploadOutcome
}

/** What Settings and Home show about sync; counts only, never content. */
data class SyncSummary(
    /** Entries with something not on the brain yet (including those waiting for a re-wrap). */
    val waiting: Int = 0,
    val waitingBytes: Long = 0,
    /** Of [waiting]: entries recorded before pairing, sent once the diary is next unlocked (§5.1). */
    val needsUnlock: Int = 0,
    /** Entries the brain turned down (§5.4: "keep queued, show a count, don't loop"). */
    val rejected: Int = 0,
    val transcribed: Int = 0,
    val transcribable: Int = 0,
    /** Photos not on the brain yet (not counting refused ones). */
    val photosWaiting: Int = 0,
    /** Photos wait because the brain predates them (§5.4): it needs an update. */
    val brainNeedsUpdate: Boolean = false,
)

object UploadQueue {
    private const val BASE_DELAY_MS = 30_000L
    private const val MAX_DELAY_MS = 3_600_000L

    /** Delay before the next pass after [failures] failed ones in a row: 30 s doubling to 1 h. */
    fun retryDelayMs(failures: Int): Long {
        if (failures <= 0) return 0
        val shift = (failures - 1).coerceAtMost(20)
        return (BASE_DELAY_MS shl shift).coerceAtMost(MAX_DELAY_MS)
    }

    /**
     * The next thing to send, or null when the brain has everything it can take. [photosFailed]:
     * entries whose photo failed retryably (5xx, network) this pass, so their meta goes without them.
     */
    fun next(state: SyncState, locals: List<LocalEntry>, activeId: String?, photosFailed: Set<String> = emptySet()): UploadTask? {
        for (local in locals.sortedBy { it.id }) {
            if (local.id == activeId) continue
            val e = state.entry(local.id)
            if (e.purged) continue
            audioTask(local, e)?.let { return it }
            if (state.photosSupported == true && local.id !in photosFailed) photoTask(local, e, state.maxPhotoBytes)?.let { return it }
            // Never held back by a photo (refused, failing or unsupported): meta carries hide and edits.
            metaTask(local, e)?.let { return it }
        }
        // Purge requests last: they only make sense for an entry the brain already holds.
        for ((id, e) in state.entries.toSortedMap()) {
            val wanted = e.purgeWanted ?: continue
            if (!e.purged && e.onBrain && wanted != e.brainPurgeRequested) return UploadTask.Purge(id, wanted)
        }
        return null
    }

    private fun audioTask(local: LocalEntry, e: EntrySync): UploadTask.Audio? {
        val a = local.audio ?: return null
        if (!a.hasBrain || !a.hasFrames) return null
        if (a.sha256 == e.brainAudio?.sha256 || e.rejected(FILE_AUDIO, a.sha256)) return null
        return UploadTask.Audio(local.id, a)
    }

    /** By id (ULIDs sort by time: the order photos were added, which meta's list keeps). */
    private fun photoTask(local: LocalEntry, e: EntrySync, maxBytes: Long?): UploadTask.Photo? {
        for ((photoId, p) in local.photos.toSortedMap()) {
            if (!p.hasBrain || !p.hasFrames) continue
            if (maxBytes != null && p.sendLength > maxBytes) continue // waits for a brain that takes it
            if (p.sha256 == e.brainPhotos[photoId]?.sha256 || e.rejected(filePhoto(photoId), p.sha256)) continue
            return UploadTask.Photo(local.id, photoId, p)
        }
        return null
    }

    private fun metaTask(local: LocalEntry, e: EntrySync): UploadTask.Meta? {
        val m = local.meta ?: return null
        if (!m.hasBrain) return null
        if (m.sha256 == e.brainMeta?.sha256 || m.sha256 == e.metaSettled || e.rejected(FILE_META, m.sha256)) return null
        return UploadTask.Meta(local.id, m, revFor(e, m))
    }

    /** §5.2: the local meta write's time, bumped past every rev sent or seen; a retry keeps its rev. */
    fun revFor(e: EntrySync, m: FileStamp): Long {
        e.metaAttempt?.let { if (it.sha256 == m.sha256 && it.rev > (e.brainMeta?.rev ?: 0)) return it.rev }
        val floor = maxOf(e.lastRev, e.brainMeta?.rev ?: 0) + 1
        return maxOf(m.mtime, floor)
    }

    /**
     * [state] before sending [task], saved first: a meta's rev counts as used, and a lost answer
     * is retried with the same rev (the brain then says `unchanged`).
     */
    fun sending(state: SyncState, task: UploadTask): SyncState = when (task) {
        is UploadTask.Meta -> state.with(task.id) { it.copy(metaAttempt = MetaAttempt(task.stamp.sha256, task.rev), lastRev = maxOf(it.lastRev, task.rev)) }
        else -> state
    }

    fun applied(state: SyncState, task: UploadTask, outcome: UploadOutcome): SyncState {
        if (outcome == UploadOutcome.Unsupported) return state.copy(photosSupported = false, maxPhotoBytes = null)
        return appliedTo(state, task, outcome)
    }

    private fun appliedTo(state: SyncState, task: UploadTask, outcome: UploadOutcome): SyncState = state.with(task.id) { e ->
        when (outcome) {
            is UploadOutcome.Stored -> when (task) {
                is UploadTask.Audio -> e.copy(
                    brainAudio = FileRef(outcome.result.sha256, outcome.result.size),
                    rejected = e.rejected.filterNot { it.file == FILE_AUDIO },
                )
                is UploadTask.Photo -> e.copy(
                    brainPhotos = e.brainPhotos + (task.photoId to FileRef(outcome.result.sha256, outcome.result.size)),
                    rejected = e.rejected.filterNot { it.file == filePhoto(task.photoId) },
                )
                is UploadTask.Meta -> {
                    val rev = outcome.result.rev ?: task.rev
                    e.copy(
                        brainMeta = FileRef(outcome.result.sha256, outcome.result.size, rev),
                        lastRev = maxOf(e.lastRev, rev),
                        metaAttempt = null,
                        rejected = e.rejected.filterNot { it.file == FILE_META },
                    )
                }
                is UploadTask.Purge -> e
            }
            is UploadOutcome.StaleRev -> {
                val sha = (task as? UploadTask.Meta)?.stamp?.sha256
                e.copy(lastRev = maxOf(e.lastRev, outcome.storedRev), metaAttempt = null, metaSettled = sha)
            }
            is UploadOutcome.RevConflict -> e.copy(lastRev = maxOf(e.lastRev, outcome.storedRev, (task as? UploadTask.Meta)?.rev ?: 0), metaAttempt = null)
            is UploadOutcome.Rejected -> {
                val (file, sha) = when (task) {
                    is UploadTask.Audio -> FILE_AUDIO to task.stamp.sha256
                    is UploadTask.Photo -> filePhoto(task.photoId) to task.stamp.sha256
                    is UploadTask.Meta -> FILE_META to task.stamp.sha256
                    // A purge request the brain can't take (an entry it never saw): forget the wish.
                    is UploadTask.Purge -> return@with e.copy(purgeWanted = null)
                }
                e.copy(rejected = e.rejected.filterNot { it.file == file } + Rejection(file, sha, outcome.code), metaAttempt = if (file == FILE_META) null else e.metaAttempt)
            }
            UploadOutcome.Purged -> e.copy(purged = true, brainMeta = null, brainAudio = null, brainPhotos = emptyMap(), metaAttempt = null)
            UploadOutcome.Unsupported -> e // handled in applied()
            is UploadOutcome.PurgeSet -> e.copy(brainPurgeRequested = outcome.requested)
        }
    }

    /** One page of the change feed (§6.1) folded in; the cursor moves to its `next`. */
    fun withFeed(state: SyncState, changes: Changes): SyncState {
        var s = state
        for (f in changes.entries) {
            s = s.with(f.entryId) { e ->
                if (f.purged) {
                    e.copy(purged = true, brainMeta = null, brainAudio = null, brainPhotos = emptyMap(), transcript = null, analysis = null, brainPurgeRequested = false, metaAttempt = null)
                } else {
                    e.copy(
                        brainMeta = f.meta,
                        brainAudio = f.audio,
                        lastRev = maxOf(e.lastRev, f.meta?.rev ?: 0),
                        hidden = f.hidden,
                        brainPurgeRequested = f.purgeRequested,
                        transcript = f.transcript,
                        analysis = f.analysis,
                    )
                }
            }
        }
        return s.copy(cursor = maxOf(s.cursor, changes.next))
    }

    /** Entries whose transcript the brain has and the phone hasn't cached (or cached an older one of). */
    fun transcriptsToFetch(state: SyncState, localIds: Set<String>): List<String> =
        state.entries.filter { (id, e) ->
            val t = e.transcript
            id in localIds && !e.purged && !e.hidden && t?.status == "done" && t.etag != null && t.etag != e.cachedEtag
        }.keys.sorted()

    /**
     * Entries with an analysis the phone hasn't cached (or cached an older one of). Whatever its
     * status: while a new one runs the route still serves the older one (§6.3).
     */
    fun analysesToFetch(state: SyncState, localIds: Set<String>): List<String> =
        state.entries.filter { (id, e) ->
            val etag = e.analysis?.etag
            id in localIds && !e.purged && !e.hidden && etag != null && etag != e.cachedAnalysisEtag
        }.keys.sorted()

    /** True when a pass has a transcript or analysis of [ids] to fetch: after a refresh, start one now. */
    fun fetchWaits(state: SyncState, ids: Collection<String>): Boolean {
        val local = ids.toSet()
        return transcriptsToFetch(state, local).isNotEmpty() || analysesToFetch(state, local).isNotEmpty()
    }

    fun summary(state: SyncState, locals: List<LocalEntry>, activeId: String?): SyncSummary {
        var waiting = 0
        var bytes = 0L
        var unlock = 0
        var rejected = 0
        var transcribed = 0
        var transcribable = 0
        var photosWaiting = 0
        for (local in locals) {
            if (local.id == activeId) continue
            val e = state.entry(local.id)
            if (e.purged) continue
            val photos = local.photos.filterValues { it.hasFrames }.map { (pid, f) -> Triple(filePhoto(pid), f, e.brainPhotos[pid]) }
            val files = listOfNotNull(
                local.audio?.takeIf { it.hasFrames }?.let { Triple(FILE_AUDIO, it, e.brainAudio) },
                local.meta?.let { Triple(FILE_META, it, e.brainMeta) },
            ) + photos
            val unsent = files.filter { (file, f, brain) -> f.sha256 != brain?.sha256 && !(file == FILE_META && f.sha256 == e.metaSettled) }
            val isRejected = unsent.any { (file, f) -> e.rejected(file, f.sha256) }
            if (isRejected) rejected++
            val pendingAll = unsent.filterNot { (file, f) -> e.rejected(file, f.sha256) }
            val isPhoto = { t: Triple<String, FileStamp, FileRef?> -> t.first != FILE_AUDIO && t.first != FILE_META }
            photosWaiting += pendingAll.count(isPhoto)
            // Photos a brain from before them can't take don't keep the entry "waiting": they're shown on their own.
            val pending = if (state.photosSupported == false) pendingAll.filterNot(isPhoto) else pendingAll
            if (pending.isNotEmpty()) {
                waiting++
                bytes += pending.sumOf { it.second.sendLength }
                if (pending.any { !it.second.hasBrain }) unlock++
            }
            if (local.audio?.hasFrames == true && !e.hidden) {
                transcribable++
                if (e.transcript?.status == "done") transcribed++
            }
        }
        return SyncSummary(waiting, bytes, unlock, rejected, transcribed, transcribable, photosWaiting, state.photosSupported == false && photosWaiting > 0)
    }
}
