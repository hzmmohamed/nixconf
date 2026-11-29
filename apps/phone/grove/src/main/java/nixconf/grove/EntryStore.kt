package nixconf.grove

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.PrivateKey
import javax.crypto.spec.OAEPParameterSpec

// One directory per entry: <root>/<id>/meta.pdy and <root>/<id>/audio.pdy
// (sealed; audio only present once a frame has been written). Each file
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

/** What [EntryStore.addRecipients] did to one sealed file. */
enum class Rewrap {
    /** A new header with the added recipients replaced the file. */
    Done,

    /** Every added recipient was already there. */
    AlreadyThere,

    /** No such file (a typed entry has no audio). */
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
     */
    fun create(kind: Kind, codec: Codec, zone: String, active: Boolean = true): OpenEntry {
        val recordedAt = now()
        val entry = Entry(
            id = Ulid.next(recordedAt),
            recordedAt = recordedAt,
            zone = zone,
            kind = kind,
            codec = codec,
            state = State.Recording,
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
        val entry = readMeta(dir, privateKey)
        val reported = if (entry.state == State.Recording && id != activeId) entry.copy(state = State.Interrupted) else entry
        return ReadEntry(reported, dir, privateKey)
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
     * Adds [add] to entry [id]'s sealed files (meta, then audio) by re-wrapping their headers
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
        return listOf(meta, audio)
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
    }
}

private fun closeQuietly(out: FileOutputStream) {
    try {
        out.close()
    } catch (e: IOException) {
        // Already failing; closing is best-effort.
    }
}
