package nixconf.grove

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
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

/** fsyncs [dir] itself, so a rename or a new file inside it survives a crash right after. */
private fun fsyncDir(dir: File) {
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

    /** Test seam: runs in [OpenEntry.dropAudio] once audio.pdy is deleted, before meta says so (what sync could see then). */
    internal var afterAudioDelete: (String) -> Unit = {}

    /** Test seam: runs in [OpenEntry.discard] before the entry's dir is deleted (what sync could see then; a throw is a failed delete). */
    internal var beforeEntryDelete: (String) -> Unit = {}

    /** Test seam: lets a test inject a stream that fails partway through a write. Production default. */
    internal var openAudioStream: (File) -> FileOutputStream = { f -> FileOutputStream(f) }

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
     * [OpenEntry.resume]d if a recording follows.
     */
    fun create(kind: Kind, codec: Codec, zone: String, active: Boolean = true, state: State = State.Recording): OpenEntry {
        val recordedAt = now()
        val entry = Entry(
            id = Ulid.next(recordedAt),
            recordedAt = recordedAt,
            zone = zone,
            kind = kind,
            codec = codec,
            state = state,
        )
        val dir = File(root, entry.id)
        if (!dir.mkdirs()) throw IOException("cannot create $dir")
        fsyncDir(root)
        // Set before the first write so a concurrent list()/openForRead() never sees this id
        // as unattended (Interrupted) while it is, in fact, about to be written.
        if (active) activeId = entry.id
        try {
            writeMeta(dir, entry)
        } catch (e: Exception) {
            // No meta, no entry: an empty dir left behind would list as "can't be opened"
            // (and point the user at a recovery key that has nothing to open), and a stale
            // activeId would hide whichever entry reuses the slot. Undo both, then report.
            if (active && activeId == entry.id) activeId = null
            dir.deleteRecursively()
            throw e
        }
        return OpenEntry(entry, dir)
    }

    /**
     * Every entry dir under [root] except [activeId] (that one has its own live state, held by
     * its [OpenEntry]) and dirs with no meta file at all (never became an entry). An entry whose meta is unreadable is still listed, with [Listed.error] set
     * instead of [Listed.entry]. An entry whose stored state is still Recording has no live writer
     * here (this is a fresh [EntryStore], or it would be [activeId]): reported Interrupted, though
     * the file on disk is left as Recording - a later writer may still resume it.
     */
    fun list(privateKey: PrivateKey): List<Listed> {
        val dirs = root.listFiles { f -> f.isDirectory } ?: emptyArray()
        // A dir with neither meta file never became an entry (a create() that failed before
        // its first meta write - older builds left those behind): nothing to list or count.
        val entries = dirs.filter { File(it, META_FILE).isFile || File(it, META_TMP).isFile }
        return entries.filter { it.name != activeId }.map { dir ->
            try {
                val entry = readMeta(dir, privateKey)
                val reported = if (entry.state == State.Recording) entry.copy(state = State.Interrupted) else entry
                Listed(reported, dir.name, null)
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

    /** An entry stored Recording with no live writer ([id] != [activeId]) reads as Interrupted. */
    private fun reported(id: String, entry: Entry): Entry =
        if (entry.state == State.Recording && id != activeId) entry.copy(state = State.Interrupted) else entry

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
        }
        fsyncDir(root)
        return true
    }

    /**
     * Adds [add] to entry [id]'s sealed files (meta, audio, then each photo file in name order:
     * one [Rewrap] per file, in that order) by re-wrapping their headers
     * (protocol §5.1: the brain recipient for entries recorded before pairing). Needs the
     * device's [privateKey] to unwrap each file key, so it runs while the diary is unlocked;
     * a [needsUnlock] failure is thrown (the caller stops and tries again after the next
     * unlock). Each file is replaced atomically ([REWRAP_SUFFIX] temp, fsync, rename, fsync
     * dir) with its frames byte for byte; the audio of the entry being recorded is left alone.
     */
    fun addRecipients(id: String, add: List<Recipient>, privateKey: PrivateKey): List<Rewrap> {
        val dir = File(root, id)
        val meta = synchronized(metaLock) { rewrapFile(dir, META_FILE, add, privateKey) }
        val audio = if (id == activeId) Rewrap.Busy else rewrapFile(dir, AUDIO_FILE, add, privateKey)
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

        /** Set once a frame write or sync fails; every later call fails fast instead of retrying. */
        @Volatile private var failed = false

        /**
         * Seals and appends one audio frame, fsyncing it; opens audio.pdy lazily on the first call.
         * On any failure mid-write (e.g. disk full), the file is truncated back to the position it
         * had before this call - so a half-written frame never lingers to confuse the next read -
         * and the entry is marked failed: nothing it writes again could use a fresh, unused frame
         * index without risking nonce reuse against what's already on disk, so there is no retry.
         */
        fun appendAudio(chunk: ByteArray) {
            if (failed) throw IOException("entry closed after a write failure")
            if (audioWriter == null) {
                val key = EntryKey.new(recipients())
                val file = File(dir, AUDIO_FILE)
                val out = openAudioStream(file)
                try {
                    out.write(key.header())
                    out.fd.sync()
                    fsyncDir(dir)
                } catch (e: Exception) {
                    // Nothing usable made it to disk (or the dir fsync itself failed): drop the
                    // file rather than leave a header-only audio.pdy a later read can't open.
                    failed = true
                    closeQuietly(out)
                    file.delete()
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
            synchronized(metaLock) {
                val updated = f(entry)
                writeMeta(dir, updated)
                entry = updated
            }
        }

        /** Seals and lists one photo (see [EntryStore.addPhotoTo]); public keys only. */
        fun addPhoto(jpeg: ByteArray, role: PhotoRole, source: PhotoSource, width: Int, height: Int, takenAt: Long?): Photo =
            addPhotoTo(dir, ::update, jpeg, role, source, width, height, takenAt)

        /** Unlists photo [photoId], then deletes its file (see [EntryStore.removePhotoFrom]). */
        fun removePhoto(photoId: String) = removePhotoFrom(dir, { entry }, ::update, photoId)

        /**
         * Makes this entry *the* recording again ([activeId], [State.Recording]) for audio
         * recorded with [codec]: a paper entry its photos created, now read aloud. Its audio,
         * if any, is replaced by the next [appendAudio] (a fresh entry key for a fresh file), so
         * what described the old audio goes now: duration, levels, marks and codec config.
         */
        fun resume(codec: Codec) {
            activeId = entry.id
            try {
                update { it.copy(state = State.Recording, codec = codec, codecConfig = null, durationMs = 0, levels = emptyList(), marks = emptyList()) }
            } catch (e: Exception) {
                if (activeId == entry.id) activeId = null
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
            audioOut?.let { closeQuietly(it) }
            audioOut = null
            audioWriter = null
            synchronized(metaLock) {
                val file = File(dir, AUDIO_FILE)
                if (file.exists() && !file.delete()) throw IOException("cannot delete $file")
                fsyncDir(dir)
                afterAudioDelete(entry.id)
                update { it.copy(state = State.Done, durationMs = 0, levels = emptyList(), marks = emptyList(), codecConfig = null) }
            }
            if (activeId == entry.id) activeId = null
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
            audioOut?.let { closeQuietly(it) }
            audioOut = null
            audioWriter = null
            val gone = synchronized(metaLock) {
                beforeEntryDelete(entry.id)
                if (!dir.isDirectory) {
                    false
                } else {
                    if (!dir.deleteRecursively()) throw IOException("cannot delete $dir")
                    true
                }
            }
            fsyncDir(root)
            if (activeId == entry.id) activeId = null
            return gone
        }

        /**
         * Marks the entry Done, with its [levels] when there are any. Closes audio.pdy and
         * clears [activeId] (if it was this entry) even if the meta write fails.
         */
        fun finish(durationMs: Long, levels: List<Int> = emptyList()) {
            try {
                update { it.copy(state = State.Done, durationMs = durationMs, levels = levels.ifEmpty { it.levels }) }
            } finally {
                audioOut?.let { closeQuietly(it) }
                if (activeId == entry.id) activeId = null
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
         */
        fun update(f: (Entry) -> Entry) {
            synchronized(metaLock) {
                val updated = f(fresh())
                writeMeta(dir, updated)
                entry = updated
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
