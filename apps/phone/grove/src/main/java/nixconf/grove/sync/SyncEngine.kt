package nixconf.grove.sync

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import kotlinx.serialization.json.Json
import nixconf.grove.DiaryLog
import nixconf.grove.PHOTO_FILE
import nixconf.grove.length
import nixconf.grove.photoFileName
import nixconf.grove.readHeader
import nixconf.grove.wholeFramesEnd

private const val META_FILE = "meta.pdy"
private const val AUDIO_FILE = "audio.pdy"

/**
 * Measures the sealed files under [root] for the queue: sizes, SHA-256s, whether the header
 * has the brain recipient. Reads only headers and ciphertext, never a key. A file whose size
 * and mtime match its last [FileStamp] isn't read again.
 */
class LocalScan(private val root: File, private val brainId: () -> String?) {
    fun scan(state: SyncState): List<LocalEntry> {
        val brain = brainId()
        val dirs = root.listFiles { f -> f.isDirectory && File(f, META_FILE).isFile } ?: return emptyList()
        return dirs.map { scanOne(it.name, state, brain) }
    }

    /** One entry measured again (after its upload); null when it is gone. */
    fun scanOne(id: String, state: SyncState, brain: String? = brainId()): LocalEntry {
        val dir = File(root, id)
        val e = state.entries[id]
        return LocalEntry(
            id,
            stamp(File(dir, META_FILE), e?.metaStamp, brain, wholeFrames = false),
            stamp(File(dir, AUDIO_FILE), e?.audioStamp, brain, wholeFrames = true),
            photos(dir, e, brain),
        )
    }

    /**
     * Every sealed `photo-<id>.pdy` (written whole by a rename: sent as is). Meta's `photos`
     * list is sealed and this scan holds no key, so the files themselves are the list; one left
     * by a crash before its meta write goes too, and the brain drops it with the next stored meta.
     */
    private fun photos(dir: File, e: EntrySync?, brain: String?): Map<String, FileStamp> {
        val names = dir.list()?.filter { PHOTO_FILE.matches(it) }.orEmpty()
        return names.mapNotNull { name ->
            val photoId = name.removePrefix("photo-").removeSuffix(".pdy")
            stamp(File(dir, name), e?.photoStamps?.get(photoId), brain, wholeFrames = false)?.let { photoId to it }
        }.toMap()
    }

    private fun stamp(file: File, cached: FileStamp?, brain: String?, wholeFrames: Boolean): FileStamp? {
        if (!file.isFile) return null
        val size = file.length()
        val mtime = file.lastModified()
        // Same size and mtime, checked against the same brain id (a new pairing changes it): same bytes.
        if (cached != null && cached.size == size && cached.mtime == mtime && cached.checkedFor == brain) return cached
        return try {
            FileChannel.open(file.toPath(), StandardOpenOption.READ).use { ch ->
                val header = readHeader(Channels.newInputStream(ch.position(0)))
                val headerLength = header.length()
                val sendLength = if (wholeFrames) wholeFramesEnd(ch, headerLength) else ch.size()
                FileStamp(
                    size = size,
                    mtime = mtime,
                    sha256 = FileRangeBody(ch, sendLength).sha256(),
                    sendLength = sendLength,
                    headerLength = headerLength,
                    hasBrain = brain != null && brain in header.recipients,
                    checkedFor = brain,
                )
            }
        } catch (e: IOException) {
            null // gone or mid-write: the next pass measures it again
        }
    }

    fun ids(): Set<String> = root.listFiles { f -> f.isDirectory }?.map { it.name }?.toSet().orEmpty()

    fun openPhoto(id: String, photoId: String): FileChannel = FileChannel.open(File(File(root, id), photoFileName(photoId)).toPath(), StandardOpenOption.READ)

    fun open(id: String, file: String): FileChannel = FileChannel.open(File(File(root, id), if (file == FILE_AUDIO) AUDIO_FILE else META_FILE).toPath(), StandardOpenOption.READ)
}

/** [SyncState] in one JSON file, replaced atomically. Holds no content (ids, hashes, sizes, revs). */
class SyncStateStore(private val file: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun load(): SyncState = try {
        if (file.isFile) json.decodeFromString(SyncState.serializer(), file.readText()) else SyncState()
    } catch (e: Exception) {
        DiaryLog.w("sync state unreadable, starting over: ${e.javaClass.simpleName}")
        SyncState()
    }

    fun save(state: SyncState) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(json.encodeToString(SyncState.serializer(), state).toByteArray())
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) throw IOException("cannot save sync state")
    }

    fun delete() {
        file.delete()
    }
}

/** How a pass ended, for the scheduler. */
sealed interface PassResult {
    /** Reached the brain; nothing left that it can take right now. */
    data object Done : PassResult

    /** Offline, unreachable or the brain failing: try again after [delayMs]. */
    data class Retry(val delayMs: Long) : PassResult

    /** The brain no longer knows this device: pair again. */
    data object Unpaired : PassResult

    /** Not paired at all. */
    data object Off : PassResult
}

/**
 * One sync pass (protocol §5-§7): send what the brain lacks, one file at a time, oldest
 * entry first; read the change feed; fetch new transcripts into [transcripts] and new analyses
 * into [analyses]. Blocking; the
 * caller ([SyncWorker], tests) runs it off the main thread, one pass at a time. [onState] gets
 * every saved state, so the UI and `uploaded()` follow along. [deleteLocal] removes an entry
 * this phone asked the brain to purge once the brain confirms it (§7).
 */
class SyncEngine(
    private val client: BrainClient,
    private val scan: LocalScan,
    private val store: SyncStateStore,
    private val transcripts: TranscriptCache,
    private val activeId: () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val deleteLocal: (String) -> Unit = {},
    private val onState: (SyncState) -> Unit = {},
    private val analyses: AnalysisCache? = null,
) {
    private var state = store.load()

    private fun save(s: SyncState) {
        state = s
        store.save(s)
        onState(s)
    }

    /** The user's wish for entry [id] (§7: purge is only ever asked for here); the next pass sends it. */
    fun setPurgeWanted(id: String, wanted: Boolean?) {
        state = store.load()
        save(state.with(id) { it.copy(purgeWanted = wanted) })
    }

    /**
     * "Delete everywhere" on the Entry screen (§7): the purge wish for [id], which the next pass
     * sends once the brain holds the entry, and [deleteLocal] when the owner confirms it there.
     * An entry nothing of which has left (no file on the brain, no meta answer outstanding) or
     * that the brain already purged goes here at once: true. The wish stays saved either way,
     * so an upload that was in flight still gets its purge request.
     */
    fun deleteEverywhere(id: String): Boolean {
        state = store.load()
        val e = state.entry(id)
        save(state.with(id) { it.copy(purgeWanted = true) })
        if (e.onBrain && !e.purged) return false
        if (e.metaAttempt != null && !e.purged) return false
        deleteLocal(id)
        return true
    }

    fun pass(): PassResult {
        state = store.load()
        if (state.unpaired) return PassResult.Unpaired
        return try {
            checkPhotos()
            upload()
            readFeed()
            // The feed can show a copy the phone didn't know of (a lost answer) that a purge
            // was asked for here: ask now rather than on some later pass.
            if (state.entries.any { (_, e) -> e.purgeWanted == true && !e.brainPurgeRequested && e.onBrain && !e.purged }) upload()
            fetchTranscripts()
            fetchAnalyses()
            save(state.copy(failures = 0, offlineSince = null, lastSyncedAt = clock()))
            PassResult.Done
        } catch (e: IOException) {
            failed(e.javaClass.simpleName)
        } catch (e: BrainError) {
            if (e.status == 401 && (e.code == "revoked" || e.code == "unknown_device")) {
                save(state.copy(unpaired = true))
                PassResult.Unpaired
            } else {
                failed("${e.status} ${e.code}")
            }
        }
    }

    /** Once a pass, until the brain says yes (and its cap is known): an update of the brain turns photo uploads on. */
    private fun checkPhotos() {
        if (state.photosSupported == true && state.maxPhotoBytes != null) return
        val max = client.brainInfo().maxPhotoBytes
        val supported = max != null
        if (supported != state.photosSupported || max != state.maxPhotoBytes) save(state.copy(photosSupported = supported, maxPhotoBytes = max))
    }

    private fun failed(why: String): PassResult {
        val failures = state.failures + 1
        DiaryLog.w("sync pass failed ($why), attempt $failures")
        save(state.copy(failures = failures, offlineSince = state.offlineSince ?: clock()))
        return PassResult.Retry(UploadQueue.retryDelayMs(failures))
    }

    private fun upload() {
        var locals = scan.scan(state)
        save(withStamps(state, locals))
        // Bounded, and never the same task twice running, so a brain that keeps answering
        // oddly can't spin a pass; whatever is left goes in the next one.
        var last: UploadTask? = null
        // A photo failing retryably doesn't end the pass at once: its entry's meta (a hide, an
        // edit) still goes, without that entry's photos; the pass then fails with the photo's error.
        val photosFailed = HashSet<String>()
        var photoError: Exception? = null
        for (n in 1..MAX_TASKS_PER_PASS) {
            val task = UploadQueue.next(state, locals, activeId(), photosFailed) ?: break
            if (task == last) break // (a meta after rev_conflict differs: it has a new rev)
            last = task
            save(UploadQueue.sending(state, task))
            val outcome = try {
                perform(task)
            } catch (e: Exception) {
                if (task !is UploadTask.Photo || !retryable(e)) throw e
                photosFailed += task.id
                photoError = photoError ?: e
                continue
            }
            save(UploadQueue.applied(state, task, outcome))
            val again = scan.scanOne(task.id, state)
            locals = locals.map { if (it.id == task.id) again else it }
            save(withStamps(state, listOf(again)))
        }
        photoError?.let { throw it }
    }

    /** Errors a later pass retries (§5.4): network, 5xx, 429; not auth, nor a 4xx [outcomeOf] settles. */
    private fun retryable(e: Exception): Boolean = e is IOException || (e is BrainError && (e.status >= 500 || e.status == 429))

    private fun withStamps(s: SyncState, locals: List<LocalEntry>): SyncState {
        var out = s
        for (l in locals) {
            val e = out.entry(l.id)
            if (e.metaStamp != l.meta || e.audioStamp != l.audio || e.photoStamps != l.photos) {
                out = out.with(l.id) { it.copy(metaStamp = l.meta, audioStamp = l.audio, photoStamps = l.photos) }
            }
        }
        return out
    }

    private fun perform(task: UploadTask): UploadOutcome = try {
        when (task) {
            is UploadTask.Audio -> scan.open(task.id, FILE_AUDIO).use { ch ->
                UploadOutcome.Stored(client.putAudio(task.id, FileRangeBody(ch, task.stamp.sendLength)))
            }
            is UploadTask.Photo -> scan.openPhoto(task.id, task.photoId).use { ch ->
                UploadOutcome.Stored(client.putPhoto(task.id, task.photoId, FileRangeBody(ch, task.stamp.sendLength)))
            }
            is UploadTask.Meta -> scan.open(task.id, FILE_META).use { ch ->
                UploadOutcome.Stored(client.putMeta(task.id, task.rev, FileRangeBody(ch, task.stamp.sendLength)))
            }
            is UploadTask.Purge -> {
                client.purgeRequest(task.id, task.requested)
                UploadOutcome.PurgeSet(task.requested)
            }
        }
    } catch (e: BrainError) {
        outcomeOf(task, e) ?: throw e
    }

    /** The answers that settle this one task; null for those that end the pass (auth, 5xx, 429). */
    private fun outcomeOf(task: UploadTask, e: BrainError): UploadOutcome? = when {
        task is UploadTask.Photo && e.status == 404 -> UploadOutcome.Unsupported
        e.code == "stale_rev" -> UploadOutcome.StaleRev(e.long("stored_rev") ?: 0)
        e.code == "rev_conflict" -> UploadOutcome.RevConflict(e.long("stored_rev") ?: 0)
        e.status == 410 -> UploadOutcome.Purged
        e.code == "not_prefix" || e.code == "immutable" || e.status == 413 || e.status == 422 || e.status == 404 -> UploadOutcome.Rejected(e.code)
        e.status == 400 && e.code == "bad_request" -> UploadOutcome.Rejected(e.code)
        else -> null
    }

    private fun readFeed() {
        repeat(MAX_FEED_PAGES) {
            val changes = client.changes(state.cursor)
            save(UploadQueue.withFeed(state, changes))
            for (f in changes.entries) {
                if (f.purged && state.entry(f.entryId).purgeWanted == true && f.entryId != activeId()) {
                    deleteLocal(f.entryId)
                }
            }
            if (!changes.more) return
        }
    }

    private fun fetchTranscripts() {
        for (id in UploadQueue.transcriptsToFetch(state, scan.ids())) {
            val e = state.entry(id)
            fetchSealed(
                id,
                what = "transcript",
                feedEtag = e.transcript?.etag ?: continue,
                cachedEtag = e.cachedEtag?.takeIf { transcripts.has(id) },
                get = client::transcript,
                write = transcripts::write,
            ) { copy(cachedEtag = it) }
        }
    }

    private fun fetchAnalyses() {
        val cache = analyses ?: return
        for (id in UploadQueue.analysesToFetch(state, scan.ids())) {
            val e = state.entry(id)
            fetchSealed(
                id,
                what = "analysis",
                feedEtag = e.analysis?.etag ?: continue,
                cachedEtag = e.cachedAnalysisEtag?.takeIf { cache.has(id) },
                get = client::analysis,
                write = cache::write,
            ) { copy(cachedAnalysisEtag = it) }
        }
    }

    /** One transcript or analysis into its sealed cache, and its ETag into the state ([cached]). */
    private fun fetchSealed(
        id: String,
        what: String,
        feedEtag: String,
        cachedEtag: String?,
        get: (String, String?) -> EtagFetch,
        write: (String, ByteArray) -> Unit,
        cached: EntrySync.(String) -> EntrySync,
    ) {
        try {
            when (val r = get(id, cachedEtag)) {
                is EtagFetch.Fetched -> try {
                    write(id, r.json)
                    save(state.with(id) { it.cached(r.etag) })
                } catch (bad: Exception) {
                    // Not one we can keep (malformed, or the entry went meanwhile): the next pass asks again.
                    DiaryLog.w("$what not cached: ${bad.javaClass.simpleName}")
                }
                EtagFetch.NotModified -> save(state.with(id) { it.cached(feedEtag) })
            }
        } catch (err: BrainError) {
            when (err.status) {
                410 -> save(state.with(id) { it.copy(purged = true) })
                404 -> Unit // hidden or gone since the feed: the next feed says
                else -> throw err
            }
        }
    }

    /**
     * Reads [ids] one by one, for what the feed can't tell: a job put off or starting gives an
     * entry no new `seq` (§6.3). The cursor stays. Never throws for the network, the brain or
     * the state file: its caller is the UI, and the next pass catches up.
     */
    fun refreshEntries(ids: List<String>) {
        state = store.load()
        for (id in ids) {
            val f = try {
                client.entry(id)
            } catch (e: IOException) {
                return
            } catch (e: BrainError) {
                // Auth, throttling and a failing brain would answer the next id the same way.
                if (e.status == 401 || e.status == 429 || e.status >= 500) {
                    DiaryLog.w("entry refresh failed (${e.status} ${e.code})")
                    return
                }
                continue // this entry's own: never sent, purged, or an answer that isn't one
            }
            try {
                save(UploadQueue.withFeed(state, Changes(listOf(f), state.cursor, false)))
            } catch (e: IOException) {
                DiaryLog.w("entry refresh not saved: ${e.javaClass.simpleName}")
                return
            }
        }
    }

    private companion object {
        const val MAX_TASKS_PER_PASS = 2_000
        const val MAX_FEED_PAGES = 1_000
    }
}
