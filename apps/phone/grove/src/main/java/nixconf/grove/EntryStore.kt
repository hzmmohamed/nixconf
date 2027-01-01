package nixconf.grove

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.PrivateKey
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.spec.OAEPParameterSpec

// One directory per entry: <root>/<id>/meta.pdy and <root>/<id>/audio.pdy
// (sealed; audio only present once a frame has been written), plus one
// <root>/<id>/photo-<photoId>.pdy per photo listed in meta (header + exactly one
// ROLE_PHOTO frame, the JPEG; written once, never changed, see addPhotoTo). Each file
// carries its own header and its own entry key: meta is re-sealed with a
// fresh key on every write (header + exactly one ROLE_META frame, written
// to meta.pdy.tmp, fsynced, renamed over meta.pdy); audio keeps the key it
// was created with for the life of the recording. A key from EntryKey.open
// is decrypt-only (see EntryCipher), so reading meta to change it (update,
// setHidden) needs the private key only to read the current value - writing
// it back always goes through a fresh EntryKey.new, i.e. public keys only.
//
// Resuming (spec §4 A): while audio.pdy may still grow, its file key is also kept by
// ResumeKeys (saved when audio.pdy is created, deleted on finish/discard/dropAudio).
// EntryStore.resume cuts the file back to its last whole frame and writes on from exactly the
// number of whole frames there, through EntryKey.resumed, with one writer per entry at a time.

private const val META_FILE = "meta.pdy"
private const val META_TMP = "meta.pdy.tmp"
private const val AUDIO_FILE = "audio.pdy"
private const val REWRAP_SUFFIX = ".rewrap"
private const val DEVICE_PREFIX = "device:"
private const val PHOTO_TMP_SUFFIX = ".tmp"

/** The sealed file holding photo [photoId] in its entry's directory. */
fun photoFileName(photoId: String) = "photo-$photoId.pdy"

/** A sealed photo file's name: `photo-<ULID>.pdy` (what [exportSealed] and [EntryStore.addRecipients] pick up). */
internal val PHOTO_FILE = Regex("^photo-[0-9A-HJKMNP-TV-Z]{26}\\.pdy$")

/** [photoId] as a file name, refusing anything that isn't a ULID (a path, say). */
private fun photoFile(dir: File, photoId: String): File {
    val name = photoFileName(photoId)
    require(PHOTO_FILE.matches(name)) { "not a photo id" }
    return File(dir, name)
}

/** What [EntryStore.addRecipients] did to one sealed file. */
enum class Rewrap {
    /** A new header with the added recipients replaced the file. */
    Done,

    /** Every added recipient was already there. */
    AlreadyThere,

    /** No such file (a typed entry has no audio; a photo removed meanwhile). */
    NoFile,

    /** The entry is being recorded: its audio is left to the writer. */
    Busy,

    /** No device recipient unwraps the file key (sealed to the recovery key only, or the key is gone): it stays as it is. */
    NoKey,
}

/**
 * One entry as [EntryStore.list] sees it: either its decoded [entry], or [error] when meta
 * couldn't be opened. [error] is a short, content-free label (exception class name) safe to
 * log; [cause] is the actual exception - e.g. a [KeyUnavailable] whose cause chain a caller
 * can run through [keyStatusOf] to tell "key is gone" from "just needs unlock" from any other
 * failure. Null for a cleanly decoded entry or a decode failure unrelated to keys (e.g. corrupt
 * meta).
 */
data class Listed(val entry: Entry?, val id: String, val error: String?, val cause: Throwable? = null)

/**
 * How many of [listed] couldn't be decoded at all ([Listed.entry] null) - DiaryActivity's Home
 * shows a count of these (R28) so they don't just silently vanish from the list. A readable
 * entry is never counted here regardless of [Entry.hidden] - there's no way to know a *decoded*
 * entry's hidden flag without decoding it, which is exactly what failed for these rows.
 */
fun unreadableCount(listed: List<Listed>): Int = listed.count { it.entry == null }

/** [EntryStore.resume] found no resume key (or a finished entry, or one whose audio has another key): it can't be resumed. Content-free. */
class NotResumable(id: String) : Exception("entry $id can't be resumed")

/** fsyncs [dir] itself, so a rename or a new file inside it survives a crash right after. */
internal fun fsyncDir(dir: File) {
    FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
}

/**
 * One EntryStore per process, shared by every caller: [activeId] is in-memory only (not
 * persisted), so it only means anything as long as the same instance stays alive - that's what
 * lets a fresh instance (after a kill) see a Recording entry nobody is writing to any more as
 * [State.Interrupted] (see [list], [openForRead]). All meta reads/writes for a given entry are
 * serialized through [metaLock] so two callers (e.g. the recording thread doing [OpenEntry.update]
 * and the UI thread calling [setHidden]) never race on the same meta.pdy.tmp.
 */
class EntryStore(
    private val root: File,
    private val recipients: () -> List<Recipient>,
    private val now: () -> Long,
    /** Keeps each growing audio file's key so a paused or crashed entry can be resumed ([KeystoreResumeKeys] in production). */
    private val resumeKeys: ResumeKeys,
    /** OAEP spec to unwrap the device recipient with (Task 6: [OAEP_DEVICE] in production); defaults to [OAEP_SHA256] so existing callers/tests, which wrap with that spec, keep working. */
    private val openOaep: OAEPParameterSpec = OAEP_SHA256,
) {
    /** The entry currently being recorded, if any. [list]/[openForRead] skip/un-interrupt it. */
    @Volatile var activeId: String? = null

    /** Serializes every meta read-modify-write and every meta write, across all entries. */
    private val metaLock = Any()

    /**
     * Photo temps being sealed right now ([addPhotoTo]), so [sweepPhotoTemps] never takes one
     * out from under a write. One store per process, so this sees every writer.
     */
    private val sealing: MutableSet<File> = ConcurrentHashMap.newKeySet()

    /**
     * The meta this process last sealed for each entry still Recording or Paused (see
     * [writeMeta]), so [resume] after a pause in this process needs no private key. After a
     * kill it's empty, and [resume] decodes meta with the private key it's given.
     */
    private val liveMeta = ConcurrentHashMap<String, Entry>()

    /** Makes [resume]'s check-and-claim of [activeId] atomic. */
    private val claimLock = Any()

    /**
     * The handle that holds [activeId]: only it may let go of the slot ([OpenEntry.releaseSlot]),
     * so a stale handle on the same entry (closed, then resumed through a new handle) can never
     * clear it out from under the live writer.
     */
    @Volatile private var owner: OpenEntry? = null

    /** Makes [handle] *the* recording: [activeId] and [owner]. */
    private fun claim(handle: OpenEntry) {
        owner = handle
        activeId = handle.entry.id
    }

    /**
     * Told the id of every entry [discard] deleted (sync's purge, the wrap-up's Discard), after
     * it is gone: [DiaryRecording] lets go of a paused entry that no longer exists.
     */
    @Volatile var onDiscarded: (String) -> Unit = {}

    /** Whether entry [id]'s directory is there (a deleted entry's isn't). */
    fun exists(id: String): Boolean = File(root, id).isDirectory

    /** Test seam: told every frame index the audio keys this store makes or resumes encrypt. */
    internal var onAudioEncrypt: (Long) -> Unit = {}

    /** Test seam: runs in [OpenEntry.dropAudio] once audio.pdy is deleted, before meta says so (what sync could see then). */
    internal var afterAudioDelete: (String) -> Unit = {}

    /** Test seam: runs in [OpenEntry.discard] before the entry's dir is deleted (what sync could see then; a throw is a failed delete). */
    internal var beforeEntryDelete: (String) -> Unit = {}

    /** Test seam: lets a test inject a stream that fails partway through a write; (file, append). Production default. */
    internal var openAudioStream: (File, Boolean) -> FileOutputStream = { f, append -> FileOutputStream(f, append) }

    /**
     * Test seam: how meta/audio unwrap the entry key off a header. Production default is just
     * [EntryKey.open]; a test overrides this (rather than fighting real JCA Ciphers, which
     * won't throw an arbitrary exception type on demand) to simulate what a real unwrap failure
     * looks like - e.g. AndroidKeyStore throwing KeyPermanentlyInvalidatedException, which
     * EntryKey.open would itself have caught and wrapped into [KeyUnavailable].
     */
    internal var unwrapKey: (Header, PrivateKey, String, OAEPParameterSpec) -> EntryKey =
        { header, privateKey, idPrefix, oaep -> EntryKey.open(header, privateKey, idPrefix, oaep) }

    /**
     * Starts a new entry: makes its directory and seals the initial meta. Needs only public
     * keys. [active] marks this as *the* recording [list]/[openForRead] skip/un-interrupt
     * (see their docs) - true for anything that will actually receive audio frames over time
     * (a spoken recording in progress). A typed entry ([Kind.typed], written and finished in
     * one go, Task 8's "Write instead") must pass `active = false`: it never calls
     * [OpenEntry.appendAudio], so there is no live writer for it to protect, and claiming
     * [activeId] anyway would steal the slot out from under a *real* spoken recording that's
     * genuinely in progress at the same time - that recording would then wrongly show up as
     * Interrupted (it's still `State.Recording` on disk, with no live writer left to exempt it).
     * A paper entry made by its first photo is created [State.Done] and inactive, then
     * [OpenEntry.resume]d if a recording follows. [about] is what the entry is about when it
     * isn't its own day (a review's telling: the week's range).
     */
    fun create(kind: Kind, codec: Codec, zone: String, active: Boolean = true, state: State = State.Recording, about: About? = null): OpenEntry {
        val recordedAt = now()
        val entry = Entry(
            id = Ulid.next(recordedAt),
            recordedAt = recordedAt,
            zone = zone,
            about = about,
            kind = kind,
            codec = codec,
            state = state,
        )
        val dir = File(root, entry.id)
        if (!dir.mkdirs()) throw IOException("cannot create $dir")
        fsyncDir(root)
        val open = OpenEntry(entry, dir)
        // Set before the first write so a concurrent list()/openForRead() never sees this id
        // as unattended (Interrupted) while it is, in fact, about to be written.
        if (active) claim(open)
        try {
            writeMeta(dir, entry)
        } catch (e: Exception) {
            // No meta, no entry: an empty dir left behind would list as "can't be opened"
            // (and point the user at a recovery key that has nothing to open), and a stale
            // activeId would hide whichever entry reuses the slot. Undo both, then report.
            open.releaseSlot()
            dir.deleteRecursively()
            throw e
        }
        return open
    }

    /**
     * Every entry dir under [root] except [activeId] (that one has its own live state, held by
     * its [OpenEntry]) and dirs with no meta file at all (never became an entry). An entry whose meta is unreadable is still listed, with [Listed.error] set
     * instead of [Listed.entry]. An entry whose stored state is Recording or Paused has no live
     * writer here (this is a fresh [EntryStore], or it would be [activeId]): reported Paused when
     * a resume key is kept for it (it can be [resume]d), Interrupted otherwise. The file on disk
     * is left as it is.
     */
    fun list(privateKey: PrivateKey): List<Listed> {
        val dirs = root.listFiles { f -> f.isDirectory } ?: emptyArray()
        // A dir with neither meta file never became an entry (a create() that failed before
        // its first meta write - older builds left those behind): nothing to list or count.
        val entries = dirs.filter { File(it, META_FILE).isFile || File(it, META_TMP).isFile }
        return entries.filter { it.name != activeId }.map { dir ->
            try {
                val entry = readMeta(dir, privateKey)
                Listed(reported(dir.name, entry), dir.name, null)
            } catch (e: Exception) {
                Listed(null, dir.name, "meta unreadable: ${e.javaClass.simpleName}", cause = e)
            }
        }
    }

    /**
     * Opens an existing entry for reading; needs the private key once, to decode its meta. Agrees
     * with [list]: an entry stored Recording with no live writer ([id] != [activeId]) comes back
     * Interrupted in memory. That's not persisted unless the caller calls [ReadEntry.update].
     */
    fun openForRead(id: String, privateKey: PrivateKey): ReadEntry {
        val dir = File(root, id)
        sweepPhotoTemps(dir)
        return ReadEntry(reported(id, readMeta(dir, privateKey)), dir, privateKey)
    }

    /** An entry stored Recording or Paused with no live writer ([id] != [activeId]) reads as Paused if it has a resume key, else Interrupted. */
    private fun reported(id: String, entry: Entry): Entry = when {
        id == activeId || (entry.state != State.Recording && entry.state != State.Paused) -> entry
        resumeKeys.has(id) -> entry.copy(state = State.Paused)
        else -> entry.copy(state = State.Interrupted)
    }

    /**
     * Reopens entry [id] for recording, appending to its audio.pdy with the key [ResumeKeys]
     * kept (spec §4 A): after a pause, or after a kill cut a recording off. Refused
     * ([IllegalStateException]) while any entry has a live writer ([activeId]); [NotResumable]
     * when no resume key is kept, the entry is Done, or audio.pdy's nonce prefix isn't the
     * key's. audio.pdy is cut back to its last whole frame ([wholeFramesEnd]), so a frame a kill
     * left half-written goes, and the writer continues at exactly the number of whole frames
     * left; then meta is re-sealed with state [State.Recording].
     *
     * Meta is what this process last sealed for [id] when it has that (a pause here: no key
     * needed), else decoded with [privateKey] (after a kill; [KeyUnavailable]/[IllegalStateException]
     * without one). No audio.pdy yet means the next [OpenEntry.appendAudio] starts it afresh.
     */
    fun resume(id: String, privateKey: PrivateKey? = null): OpenEntry {
        require(id.isNotEmpty() && '/' !in id && id != "." && id != "..") { "not an entry id" }
        val dir = File(root, id)
        synchronized(claimLock) {
            check(activeId == null) { "an entry is still recording" }
            val (secret, noncePrefix) = resumeKeys.load(id) ?: throw NotResumable(id)
            try {
                val entry = liveMeta[id] ?: readMeta(dir, checkNotNull(privateKey) { "entry $id needs the private key to resume" })
                if (entry.state == State.Done) throw NotResumable(id)
                val open = OpenEntry(entry, dir)
                open.resumedFrom = entry.state
                claim(open)
                try {
                    val file = File(dir, AUDIO_FILE)
                    if (file.isFile) {
                        val out = openAudioStream.invoke(file, true)
                        // Not attached yet, so open.close() below wouldn't close it: a refusal
                        // (NotResumable, a read error) closes it here.
                        val writer = try {
                            resumeWriter(id, out, file, secret, noncePrefix)
                        } catch (e: Exception) {
                            try {
                                out.close()
                            } catch (ignored: IOException) {
                                // Refused already: nothing more to do with this stream.
                            }
                            throw e
                        }
                        open.attachAudio(out, writer)
                    }
                    open.update { it.copy(state = State.Recording) }
                    return open
                } catch (e: Exception) {
                    open.close()
                    throw e
                }
            } finally {
                secret.fill(0)
                noncePrefix.fill(0)
            }
        }
    }

    /**
     * Entries a resume key is kept for that nobody is writing to ([activeId]): paused here, or
     * cut off by a kill. Needs no key at all (the meta stays sealed), so a fresh process can
     * find its paused entry before the diary is unlocked. Oldest first (ULIDs sort by time).
     * A Done entry whose key delete failed would show here too; [finishPaused] settles it.
     */
    fun pausedIds(): List<String> {
        val dirs = root.listFiles { f -> f.isDirectory } ?: return emptyList()
        return dirs.map { it.name }
            .filter { it != activeId && (File(File(root, it), META_FILE).isFile || File(File(root, it), META_TMP).isFile) && resumeKeys.has(it) }
            .sorted()
    }

    /**
     * Stops a paused entry without reopening its audio (so it works when [resume] can't: a
     * resume key that won't unwrap): meta goes Done, after [fix] (given the meta as stored, e.g.
     * State.Recording after a kill) and the resume key is deleted. Meta is what this process
     * last sealed, else decoded with [privateKey] ([IllegalStateException] without one).
     * Returns a handle on the finished entry for meta-only writes (the wrap-up); it holds no
     * writer and no [activeId].
     */
    fun finishPaused(id: String, privateKey: PrivateKey? = null, fix: (Entry) -> Entry = { it }): OpenEntry {
        require(id.isNotEmpty() && '/' !in id && id != "." && id != "..") { "not an entry id" }
        val dir = File(root, id)
        synchronized(claimLock) {
            check(activeId != id) { "entry $id is still recording" }
            val stored = liveMeta[id] ?: readMeta(dir, checkNotNull(privateKey) { "entry $id needs the private key to stop" })
            val open = OpenEntry(stored, dir)
            if (stored.state != State.Done) open.update { fix(it).copy(state = State.Done) }
            resumeKeys.delete(id)
            return open
        }
    }

    /**
     * Cancels a paused entry: deleted outright ([discard], no key needed), unless photos are
     * on disk (a paper entry read aloud): then only its audio goes and it stays Done, as
     * [OpenEntry.dropAudio] does, which needs its meta (this process's, else [privateKey]).
     * True when the entry was kept.
     */
    fun cancelPaused(id: String, privateKey: PrivateKey? = null): Boolean {
        require(id.isNotEmpty() && '/' !in id && id != "." && id != "..") { "not an entry id" }
        val dir = File(root, id)
        synchronized(claimLock) {
            check(activeId != id) { "entry $id is still recording" }
            val photos = dir.list()?.any { PHOTO_FILE.matches(it) } ?: false
            if (!photos) {
                discard(id)
                return false
            }
            val stored = liveMeta[id] ?: readMeta(dir, checkNotNull(privateKey) { "entry $id needs the private key to cancel" })
            OpenEntry(stored, dir).dropAudio()
            return true
        }
    }

    /**
     * Cuts [file] (open for append as [out]) back to its last whole frame and returns a writer
     * that seals frame N next, N being the whole frames left. Frames are counted by their length
     * prefixes alone - a whole frame that wouldn't authenticate still holds an index that was
     * sealed once, so it's counted, never written over.
     *
     * The last whole frame must authenticate, though: one that doesn't (power loss left its
     * length but not its bytes) ends every reader there, so frames written after it could never
     * be read. It can't be cut and its index sealed again (that would reuse the nonce), so the
     * entry is [NotResumable] (logged), nothing on disk changed: it can only be stopped.
     */
    private fun resumeWriter(id: String, out: FileOutputStream, file: File, secret: ByteArray, noncePrefix: ByteArray): FrameWriter {
        // out's channel is write-only: measure through a read channel, cut through out's.
        val (headerBytes, end, frames, last) = FileInputStream(file).use { input ->
            val header = readHeader(input)
            if (!header.noncePrefix.contentEquals(noncePrefix)) throw NotResumable(id)
            val headerLength = header.length()
            val channel = input.channel
            val end = wholeFramesEnd(channel, headerLength)
            val headerBytes = ByteBuffer.allocate(headerLength)
            while (headerBytes.hasRemaining()) {
                if (channel.read(headerBytes, headerBytes.position().toLong()) < 0) throw IOException("truncated header")
            }
            Measured(headerBytes.array(), end, countFrames(channel, headerLength, end), lastFrame(channel, headerLength, end))
        }
        val key = EntryKey.resumed(secret, noncePrefix, headerBytes, frames)
        if (last != null) {
            try {
                key.decrypt(last, ROLE_AUDIO, frames - 1)
            } catch (e: java.security.GeneralSecurityException) {
                DiaryLog.w("entry $id: last frame ${frames - 1} won't authenticate, not resumed")
                throw NotResumable(id)
            }
        }
        out.channel.truncate(end)
        out.fd.sync()
        key.onEncrypt = { _, index -> onAudioEncrypt(index) }
        return FrameWriter(out, key, ROLE_AUDIO, startIndex = frames)
    }

    private data class Measured(val header: ByteArray, val end: Long, val frames: Long, val last: ByteArray?)

    /** The ciphertext of the last frame ending at [end] (a [wholeFramesEnd]), walking the length prefixes; null for none. */
    private fun lastFrame(channel: FileChannel, headerLength: Int, end: Long): ByteArray? {
        var off = headerLength.toLong()
        var lastAt = -1L
        var lastLen = 0
        val lenBuf = ByteBuffer.allocate(4)
        while (off < end) {
            lenBuf.clear()
            while (lenBuf.hasRemaining()) {
                if (channel.read(lenBuf, off + lenBuf.position()) < 0) throw IOException("frame ends early")
            }
            lastAt = off + 4
            lastLen = lenBuf.getInt(0)
            off = lastAt + lastLen
        }
        if (lastAt < 0) return null
        val ct = ByteBuffer.allocate(lastLen)
        while (ct.hasRemaining()) {
            if (channel.read(ct, lastAt + ct.position()) < 0) throw IOException("frame ends early")
        }
        return ct.array()
    }

    /**
     * Deletes `photo-<ULID>.pdy.tmp` leftovers of a seal cut off by a crash (ciphertext nothing
     * lists, exports or uploads). A temp still being written ([sealing]) stays; so do every other
     * temp (meta's own is its fallback, see [readMeta]). Best effort: a failure only leaves it.
     */
    private fun sweepPhotoTemps(dir: File) {
        val names = dir.list() ?: return
        for (name in names) {
            if (!name.endsWith(PHOTO_TMP_SUFFIX) || !PHOTO_FILE.matches(name.removeSuffix(PHOTO_TMP_SUFFIX))) continue
            val tmp = File(dir, name)
            if (tmp !in sealing) tmp.delete()
        }
    }

    /** Flags [id] hidden (or unhides it). Reads meta with [privateKey], re-seals it with a fresh key. */
    fun setHidden(id: String, hidden: Boolean, privateKey: PrivateKey) {
        val dir = File(root, id)
        synchronized(metaLock) {
            writeMeta(dir, readMeta(dir, privateKey).copy(hidden = hidden))
        }
    }

    /**
     * Deletes entry [id] for good: its directory (meta, audio, any leftover .tmp) goes, then
     * [root] is fsynced so the removal survives a crash. Needs no key. It doesn't judge
     * *whether* the entry may go (the caller's [canDiscard]); it refuses only the entry being
     * recorded ([activeId]) and an [id] that isn't a plain entry name. False when there was no
     * such entry; a delete that fails partway throws.
     */
    fun discard(id: String): Boolean {
        require(id.isNotEmpty() && '/' !in id && id != "." && id != "..") { "not an entry id" }
        check(id != activeId) { "entry $id is still recording" }
        val dir = File(root, id)
        if (!dir.isDirectory) return false
        synchronized(metaLock) {
            if (!dir.deleteRecursively()) throw IOException("cannot delete $dir")
            liveMeta.remove(id)
        }
        fsyncDir(root)
        resumeKeys.delete(id)
        onDiscarded(id)
        return true
    }

    /**
     * Adds [add] to entry [id]'s sealed files (meta, audio, then each photo file in name order:
     * one [Rewrap] per file, in that order) by re-wrapping their headers
     * (protocol §5.1: the brain recipient for entries recorded before pairing). Needs the
     * device's [privateKey] to unwrap each file key, so it runs while the diary is unlocked;
     * a [needsUnlock] failure is thrown (the caller stops and tries again after the next
     * unlock). Each file is replaced atomically ([REWRAP_SUFFIX] temp, fsync, rename, fsync
     * dir) with its frames byte for byte. Audio that may still grow is left alone ([Rewrap.Busy]):
     * the entry being recorded, and one a resume key is kept for (paused, or cut off by a kill),
     * which [resume] appends to again - a copy renamed over it then would send every frame
     * recorded until the next pause to the unlinked old file. A resume key exists from the
     * moment audio.pdy can grow until it is finished for good, so the backfill after Stop
     * takes it.
     */
    fun addRecipients(id: String, add: List<Recipient>, privateKey: PrivateKey): List<Rewrap> {
        val dir = File(root, id)
        val meta = synchronized(metaLock) { rewrapFile(dir, META_FILE, add, privateKey) }
        val audio = if (id == activeId || resumeKeys.has(id)) Rewrap.Busy else rewrapFile(dir, AUDIO_FILE, add, privateKey)
        val photos = (dir.list()?.filter { PHOTO_FILE.matches(it) }?.sorted() ?: emptyList()).map { name ->
            // Under metaLock, like removePhotoFrom's delete: a rewrap never renames a removed photo back.
            synchronized(metaLock) { rewrapFile(dir, name, add, privateKey) }
        }
        return listOf(meta, audio) + photos
    }

    /**
     * Seals [jpeg] as one new photo of the entry in [dir] and lists it in meta via [update].
     * Public keys only: one [ROLE_PHOTO] frame under a fresh key to [recipients] (`.tmp`, fsync,
     * rename, fsync dir), then [update] appends the [Photo] (a new ULID id). If that meta write
     * fails, the photo file is deleted again, so nothing on disk is left that meta doesn't list.
     * A [jpeg] whose ciphertext would exceed [MAX_FRAME_CT] is refused (IllegalArgumentException).
     */
    private fun addPhotoTo(
        dir: File,
        update: ((Entry) -> Entry) -> Unit,
        jpeg: ByteArray,
        role: PhotoRole,
        source: PhotoSource,
        width: Int,
        height: Int,
        takenAt: Long?,
    ): Photo {
        val photo = Photo(id = Ulid.next(now()), role = role, takenAt = takenAt, width = width, height = height, source = source)
        val file = photoFile(dir, photo.id)
        val tmp = File(dir, file.name + PHOTO_TMP_SUFFIX)
        sealing += tmp
        try {
            val key = EntryKey.new(recipients())
            FileOutputStream(tmp).use { out ->
                out.write(key.header())
                FrameWriter(out, key, ROLE_PHOTO).write(jpeg)
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) throw IOException("cannot write $dir/${file.name}")
            fsyncDir(dir)
        } catch (e: Exception) {
            tmp.delete()
            file.delete()
            throw e
        } finally {
            sealing -= tmp
        }
        try {
            update { it.copy(photos = it.photos + photo) }
        } catch (e: Exception) {
            synchronized(metaLock) { file.delete() }
            throw e
        }
        return photo
    }

    /**
     * Drops photo [photoId] from meta (via [update], skipped when meta doesn't list it), then
     * deletes its file - in that order, so a crash in between leaves a stray file, never a
     * listed photo with no file. An id meta doesn't list only removes a stray file, if any.
     */
    private fun removePhotoFrom(dir: File, current: () -> Entry, update: ((Entry) -> Entry) -> Unit, photoId: String) {
        val file = photoFile(dir, photoId)
        synchronized(metaLock) {
            if (current().photos.any { it.id == photoId }) update { e -> e.copy(photos = e.photos.filterNot { it.id == photoId }) }
            if (file.exists() && !file.delete()) throw IOException("cannot delete $dir/${file.name}")
        }
        fsyncDir(dir)
    }

    private fun rewrapFile(dir: File, name: String, add: List<Recipient>, privateKey: PrivateKey): Rewrap {
        val file = File(dir, name)
        if (!file.isFile) return Rewrap.NoFile
        val tmp = File(dir, name + REWRAP_SUFFIX)
        FileInputStream(file).use { input ->
            val header = readHeader(input)
            if (add.all { it.id in header.recipients }) return Rewrap.AlreadyThere
            val newHeader = try {
                rewrapHeader(header, privateKey, DEVICE_PREFIX, openOaep, add)
            } catch (e: KeyUnavailable) {
                if (needsUnlock(e)) throw e
                return Rewrap.NoKey
            }
            try {
                FileOutputStream(tmp).use { out ->
                    out.write(newHeader)
                    input.copyTo(out)
                    out.fd.sync()
                }
            } catch (e: Exception) {
                tmp.delete()
                throw e
            }
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("cannot replace $dir/$name")
        }
        fsyncDir(dir)
        return Rewrap.Done
    }

    /** Re-seals [entry] into [dir]/meta.pdy with a fresh key: write .tmp, fsync, rename, fsync dir. Public keys only. */
    private fun writeMeta(dir: File, entry: Entry) {
        synchronized(metaLock) {
            val key = EntryKey.new(recipients())
            val tmp = File(dir, META_TMP)
            FileOutputStream(tmp).use { out ->
                out.write(key.header())
                val plain = DiaryJson.encodeToString(Entry.serializer(), entry).toByteArray(Charsets.UTF_8)
                FrameWriter(out, key, ROLE_META).write(plain)
                out.fd.sync()
            }
            if (!tmp.renameTo(File(dir, META_FILE))) throw IOException("cannot write $dir/$META_FILE")
            fsyncDir(dir)
            if (entry.state == State.Recording || entry.state == State.Paused) liveMeta[dir.name] = entry else liveMeta.remove(dir.name)
        }
    }

    /**
     * Decodes meta.pdy, or - if it's missing but a meta.pdy.tmp from an interrupted rewrite is
     * still there and itself decodes - meta.pdy.tmp. A meta.pdy.tmp next to a *good* meta.pdy
     * (a stale leftover from an earlier crash) is never consulted: meta.pdy always wins when
     * it's there, so a half-written-then-abandoned .tmp can't shadow the last good meta.
     */
    private fun readMeta(dir: File, privateKey: PrivateKey): Entry {
        val metaFile = File(dir, META_FILE)
        if (metaFile.isFile) return decodeMeta(metaFile, privateKey)
        val tmp = File(dir, META_TMP)
        if (tmp.isFile) return decodeMeta(tmp, privateKey)
        throw IOException("no meta file in $dir")
    }

    private fun decodeMeta(file: File, privateKey: PrivateKey): Entry =
        FileInputStream(file).use { input ->
            val header = readHeader(input)
            val key = unwrapKey(header, privateKey, DEVICE_PREFIX, openOaep)
            val reader = FrameReader(input, key, ROLE_META)
            if (!reader.hasNext()) throw IOException("meta has no frame")
            DiaryJson.decodeFromString(Entry.serializer(), String(reader.next(), Charsets.UTF_8))
        }

    /** A newly-created entry, still being recorded. Re-seals its own meta; needs no private key. */
    inner class OpenEntry internal constructor(entry: Entry, private val dir: File) {
        var entry: Entry = entry
            private set
        private var audioOut: FileOutputStream? = null
        private var audioWriter: FrameWriter? = null

        /** For a handle [EntryStore.resume] made: the state meta was stored with (Recording: a kill cut it off; Paused: a pause). */
        var resumedFrom: State? = null
            internal set

        /** Set once a frame write or sync fails; every later call fails fast instead of retrying. */
        @Volatile private var failed = false

        /**
         * Set by [close]: the handle is dead. Every call that writes (audio, meta, photos) or
         * deletes throws [IllegalStateException]; another handle ([EntryStore.resume]) may own
         * the entry now, and this one's snapshot of it is stale.
         */
        @Volatile private var closed = false

        private fun checkOpen() = check(!closed) { "entry handle closed" }

        /** [resume]'s writer for audio.pdy, already cut back to its last whole frame. */
        internal fun attachAudio(out: FileOutputStream, writer: FrameWriter) {
            audioOut = out
            audioWriter = writer
        }

        /** Clears [activeId] only if this handle is the one holding it. */
        internal fun releaseSlot() {
            if (owner === this && activeId == entry.id) {
                activeId = null
                owner = null
            }
        }

        /**
         * Seals and appends one audio frame, fsyncing it; opens audio.pdy lazily on the first call.
         * On any failure mid-write (e.g. disk full), the file is truncated back to the position it
         * had before this call - so a half-written frame never lingers to confuse the next read -
         * and the entry is marked failed: nothing it writes again could use a fresh, unused frame
         * index without risking nonce reuse against what's already on disk, so there is no retry
         * (a later [EntryStore.resume] counts what's on disk instead).
         *
         * Creating audio.pdy also saves its key with [ResumeKeys] (after the header is synced),
         * so a recording a kill cuts off can be resumed; a failure there fails this call too,
         * and the file is dropped, as for a failed header write.
         */
        fun appendAudio(chunk: ByteArray) {
            checkOpen()
            if (failed) throw IOException("entry closed after a write failure")
            if (audioWriter == null) {
                val key = EntryKey.new(recipients())
                key.onEncrypt = { _, index -> onAudioEncrypt(index) }
                val file = File(dir, AUDIO_FILE)
                val out = openAudioStream(file, false)
                try {
                    out.write(key.header())
                    out.fd.sync()
                    fsyncDir(dir)
                    val (secret, noncePrefix) = key.resumeMaterial()
                    try {
                        resumeKeys.save(entry.id, secret, noncePrefix)
                    } finally {
                        secret.fill(0)
                        noncePrefix.fill(0)
                    }
                } catch (e: Exception) {
                    // Nothing usable made it to disk (or the dir fsync itself failed): drop the
                    // file rather than leave a header-only audio.pdy a later read can't open.
                    failed = true
                    closeQuietly(out)
                    file.delete()
                    deleteResumeKeyQuietly()
                    throw e
                }
                audioOut = out
                audioWriter = FrameWriter(out, key, ROLE_AUDIO)
            }
            val out = audioOut!!
            val writer = audioWriter!!
            val pos = out.channel.position()
            try {
                writer.write(chunk)
                out.fd.sync()
            } catch (e: Exception) {
                failed = true
                try {
                    out.channel.truncate(pos)
                    out.fd.sync()
                } catch (truncateFailed: Exception) {
                    // Best effort: the write failure itself is what the caller needs to see.
                }
                throw e
            }
        }

        /**
         * Applies [f] to the in-memory entry and re-seals meta from the result, atomically. No
         * private key needed. The in-memory [entry] is only replaced *after* [writeMeta]
         * succeeds - a failed write (NoRecipients, storage full, ...) must leave the in-memory
         * copy exactly where it was, never ahead of what's actually on disk.
         */
        fun update(f: (Entry) -> Entry) {
            checkOpen()
            synchronized(metaLock) {
                val updated = f(entry)
                writeMeta(dir, updated)
                entry = updated
            }
        }

        /** Seals and lists one photo (see [EntryStore.addPhotoTo]); public keys only. */
        fun addPhoto(jpeg: ByteArray, role: PhotoRole, source: PhotoSource, width: Int, height: Int, takenAt: Long?): Photo {
            checkOpen()
            return addPhotoTo(dir, ::update, jpeg, role, source, width, height, takenAt)
        }

        /** Unlists photo [photoId], then deletes its file (see [EntryStore.removePhotoFrom]). */
        fun removePhoto(photoId: String) {
            checkOpen()
            removePhotoFrom(dir, { entry }, ::update, photoId)
        }

        /**
         * Makes this entry *the* recording again ([activeId], [State.Recording]) for audio
         * recorded with [codec]: a paper entry its photos created, now read aloud. Its audio,
         * if any, is replaced by the next [appendAudio] (a fresh entry key for a fresh file), so
         * what described the old audio goes now: duration, levels, marks and codec config.
         */
        fun resume(codec: Codec) {
            checkOpen()
            claim(this)
            try {
                update { it.copy(state = State.Recording, codec = codec, codecConfig = null, durationMs = 0, levels = emptyList(), marks = emptyList(), pauses = emptyList()) }
            } catch (e: Exception) {
                releaseSlot()
                throw e
            }
            audioOut?.let { closeQuietly(it) }
            audioOut = null
            audioWriter = null
            failed = false
        }

        /**
         * Drops the audio (the paper loop's cancelled reading, when photos keep the entry):
         * closes and deletes audio.pdy and clears what described it (duration, levels, marks,
         * codec config), leaving the entry Done. [activeId] is cleared last, only once the
         * audio is gone, so sync never sees the audio on a finished entry; on a failure it is
         * left for [finish] to clear.
         */
        fun dropAudio() {
            checkOpen()
            audioOut?.let { closeQuietly(it) }
            audioOut = null
            audioWriter = null
            synchronized(metaLock) {
                val file = File(dir, AUDIO_FILE)
                if (file.exists() && !file.delete()) throw IOException("cannot delete $file")
                fsyncDir(dir)
                resumeKeys.delete(entry.id)
                afterAudioDelete(entry.id)
                update { it.copy(state = State.Done, durationMs = 0, levels = emptyList(), marks = emptyList(), pauses = emptyList(), codecConfig = null) }
            }
            releaseSlot()
        }

        /** Whether audio.pdy is on disk (a reading that failed partway leaves what it got). */
        fun hasAudio(): Boolean = File(dir, AUDIO_FILE).isFile

        /**
         * Deletes the whole entry (a cancelled recording) while it is still [activeId], so sync
         * never sees it finished with its audio; [activeId] is cleared once it is gone. False
         * when there was nothing to delete. A failed delete throws and leaves [activeId] for
         * [finish] to clear.
         */
        fun discard(): Boolean {
            checkOpen()
            audioOut?.let { closeQuietly(it) }
            audioOut = null
            audioWriter = null
            val gone = synchronized(metaLock) {
                beforeEntryDelete(entry.id)
                if (!dir.isDirectory) {
                    false
                } else {
                    if (!dir.deleteRecursively()) throw IOException("cannot delete $dir")
                    liveMeta.remove(entry.id)
                    true
                }
            }
            fsyncDir(root)
            resumeKeys.delete(entry.id)
            releaseSlot()
            return gone
        }

        /**
         * Marks the entry Done, with its [levels] when there are any. Closes audio.pdy, deletes
         * the resume key and clears [activeId] (if it was this entry) even if the meta write fails.
         */
        fun finish(durationMs: Long, levels: List<Int> = emptyList()) {
            checkOpen()
            try {
                update { it.copy(state = State.Done, durationMs = durationMs, levels = levels.ifEmpty { it.levels }) }
            } finally {
                audioOut?.let { closeQuietly(it) }
                deleteResumeKeyQuietly()
                releaseSlot()
            }
        }

        /**
         * Lets go of the entry without finishing it (a pause): closes audio.pdy and clears
         * [activeId] (if this handle holds it), keeping the resume key, so [EntryStore.resume]
         * can reopen it. The handle is dead afterwards: [appendAudio], [update], [finish],
         * [discard], [dropAudio], [resume] and the photo calls throw [IllegalStateException]
         * (the resumed handle owns the frame index and the meta now). Closing twice is fine.
         */
        fun close() {
            closed = true
            failed = true
            audioOut?.let { closeQuietly(it) }
            audioOut = null
            audioWriter = null
            releaseSlot()
        }

        private fun deleteResumeKeyQuietly() {
            try {
                resumeKeys.delete(entry.id)
            } catch (e: Exception) {
                // Best effort: a leftover key file only makes a Done entry's audio openable
                // without a fingerprint; it lists Done all the same.
            }
        }
    }

    /** An existing entry opened for reading. Re-seals its own meta on [update]; needs no private key for that. */
    inner class ReadEntry internal constructor(entry: Entry, private val dir: File, private val privateKey: PrivateKey) {
        var entry: Entry = entry
            private set

        /**
         * Runs [block] over the entry's audio frames, in order, streamed lazily off the open
         * file (never all buffered in memory at once - a long recording stays cheap to read).
         * The file is closed as soon as [block] returns or throws; [block] must consume the
         * sequence before returning. No audio.pdy (e.g. a typed entry) means an empty sequence.
         */
        fun <T> useAudioFrames(block: (Sequence<ByteArray>) -> T): T {
            val file = File(dir, AUDIO_FILE)
            if (!file.isFile) return block(emptySequence())
            return FileInputStream(file).use { input ->
                val header = readHeader(input)
                val key = unwrapKey(header, privateKey, DEVICE_PREFIX, openOaep)
                block(FrameReader(input, key, ROLE_AUDIO).asSequence())
            }
        }

        /** Meta as it is on disk now (under [metaLock]), reported like [openForRead] does. */
        private fun fresh(): Entry = reported(dir.name, readMeta(dir, privateKey))

        /**
         * Applies [f] to meta *as it is on disk now* and re-seals the result, atomically: under
         * [metaLock], meta is re-read (so this needs the private key, i.e. the unlock window)
         * and [f] applied to that, never to this handle's possibly stale copy. Two handles on
         * one entry (a screen reopened while an earlier handle's photo batch still runs) then
         * never drop each other's photos or bring a removed one back. The in-memory [entry] is
         * replaced only *after* [writeMeta] succeeds - a failed write (NoRecipients, storage
         * full, ...) leaves it where it was, never ahead of what's on disk.
         *
         * [f] sees the entry as reported, but a writerless entry's Paused is a reading, not
         * its state: unless [f] changed the state, the stored one (Recording after a kill,
         * Paused after a pause) is written back, so [resume] and a stop from paused still
         * know a kill cut it off and measure its audio rather than trust its stale length.
         */
        fun update(f: (Entry) -> Entry) {
            synchronized(metaLock) {
                val stored = readMeta(dir, privateKey)
                val shown = reported(dir.name, stored)
                val changed = f(shown)
                val updated = if (shown.state == State.Paused && changed.state == State.Paused) changed.copy(state = stored.state) else changed
                writeMeta(dir, updated)
                entry = reported(dir.name, updated)
            }
        }

        /**
         * Photo [photoId]'s JPEG bytes, decrypted into memory only. The file must be exactly one
         * [ROLE_PHOTO] frame after its header: none, a second one, or any trailing bytes throw.
         */
        fun readPhoto(photoId: String): ByteArray {
            val file = photoFile(dir, photoId)
            return FileInputStream(file).use { input ->
                val header = readHeader(input)
                val key = unwrapKey(header, privateKey, DEVICE_PREFIX, openOaep)
                val reader = FrameReader(input, key, ROLE_PHOTO)
                if (!reader.hasNext()) throw IOException("photo has no frame")
                val jpeg = reader.next()
                // FileInputStream is unbuffered: the channel sits right after the frame just read.
                if (input.channel.position() != input.channel.size()) throw IOException("photo is more than one frame")
                jpeg
            }
        }

        /** Seals and lists one photo (see [EntryStore.addPhotoTo]); sealing needs public keys only. */
        fun addPhoto(jpeg: ByteArray, role: PhotoRole, source: PhotoSource, width: Int, height: Int, takenAt: Long?): Photo =
            addPhotoTo(dir, ::update, jpeg, role, source, width, height, takenAt)

        /** Unlists photo [photoId], then deletes its file (see [EntryStore.removePhotoFrom]). */
        fun removePhoto(photoId: String) = removePhotoFrom(dir, ::fresh, ::update, photoId)
    }
}

private fun closeQuietly(out: FileOutputStream) {
    try {
        out.close()
    } catch (e: IOException) {
        // Already failing; closing is best-effort.
    }
}
