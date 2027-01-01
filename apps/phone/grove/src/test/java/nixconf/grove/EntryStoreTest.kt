package nixconf.grove

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyPair
import java.security.KeyPairGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A FileOutputStream that throws on its [failOnCall]-th raw write() call; used to inject a mid-frame disk failure. */
private class FailingAfterWrites(file: File, private val failOnCall: Int) : FileOutputStream(file) {
    private var calls = 0

    override fun write(b: ByteArray, off: Int, len: Int) {
        calls++
        if (calls == failOnCall) throw IOException("injected failure (test)")
        super.write(b, off, len)
    }

    override fun write(b: ByteArray) = write(b, 0, b.size)
}

/** Counts [close]: a stream a refused resume opened must not leak. */
private class ClosingCounted(file: File, append: Boolean) : FileOutputStream(file, append) {
    var closed = false

    override fun close() {
        closed = true
        super.close()
    }
}

class EntryStoreTest {
    companion object {
        // 2048 bits keeps the suite fast; production uses 3072 (enforced in Task 6).
        private lateinit var device: KeyPair
        private lateinit var recovery: KeyPair

        @BeforeClass
        @JvmStatic
        fun generateKeys() {
            val gen = KeyPairGenerator.getInstance("RSA")
            gen.initialize(2048)
            device = gen.genKeyPair()
            recovery = gen.genKeyPair()
        }
    }

    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_795_000_000_000L
    private fun recipients() = listOf(
        Recipient("device:diary-device-v1", device.public),
        Recipient("recovery:abcd", recovery.public),
    )
    private fun newStore() = EntryStore(tmp.root, ::recipients, { now }, resumeKeys = InMemoryResumeKeys())

    @Test
    fun create_and_write_need_no_private_key() {
        // Public recipients only - no private key anywhere in this block.
        val store = EntryStore(tmp.root, { listOf(Recipient("device:diary-device-v1", device.public)) }, { now }, resumeKeys = InMemoryResumeKeys())
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        open.appendAudio("chunk-0".toByteArray())
        open.appendAudio("chunk-1".toByteArray())
        open.appendAudio("chunk-2".toByteArray())
        open.update { it.copy(mood = Mood(scale = 3)) }
        open.finish(1500)

        val listed = store.list(device.private)
        assertEquals(1, listed.size)
        val entry = listed[0].entry!!
        assertEquals(3, entry.mood?.scale)
        assertEquals(State.Done, entry.state)
        assertEquals(1500L, entry.durationMs)
    }

    @Test
    fun resume_clears_what_described_the_old_audio() {
        val store = newStore()
        val open = store.create(Kind.paper, Codec.opus, "Africa/Cairo", active = false, state = State.Done)
        assertFalse(open.hasAudio())
        // A reading that failed partway: some audio, its marks, levels and duration.
        open.resume(Codec.pcm_s16le)
        open.appendAudio("chunk-0".toByteArray())
        open.update { it.copy(marks = listOf(400L), codecConfig = "head") }
        open.finish(1500, listOf(3, 4, 5))
        assertTrue(open.hasAudio())

        open.resume(Codec.pcm_s16le)

        val entry = store.openForRead(open.entry.id, device.private).entry
        assertEquals(State.Recording, entry.state)
        assertEquals(0L, entry.durationMs)
        assertEquals(emptyList<Long>(), entry.marks)
        assertEquals(emptyList<Int>(), entry.levels)
        assertEquals(null, entry.codecConfig)
        open.finish(0)
    }

    @Test
    fun update_after_finish_reseals_meta() {
        // OpenEntry.update after finish() is what RecordActivity's wrap-up relies on
        // (Task 7): the entry is Done, but update() must still work - meta is always re-sealed
        // with a *fresh* key wrapped to public recipients (EntryKey.new), never the private key.
        val store = newStore()
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = open.entry.id
        open.finish(1500)

        open.update { it.copy(mood = Mood(scale = 5, words = listOf("calm"))) }

        val listed = store.list(device.private)
        assertEquals(1, listed.size)
        val entry = listed[0].entry!!
        assertEquals(State.Done, entry.state)
        assertEquals(1500L, entry.durationMs)
        assertEquals(5, entry.mood?.scale)
        assertEquals(listOf("calm"), entry.mood?.words)
    }

    @Test
    fun create_keeps_about() {
        val store = newStore()
        val week = About.Range("2026-12-21", "2026-12-27")
        val open = store.create(Kind.spoken, Codec.pcm_s16le, "Africa/Cairo", about = week)
        assertEquals(week, open.entry.about)
        open.appendAudio(ByteArray(320))
        open.finish(10)

        val entry = store.list(device.private).single().entry!!
        assertEquals(week, entry.about)
        assertEquals(Kind.spoken, entry.kind)
    }

    @Test
    fun no_plaintext_on_disk() {
        val store = newStore()
        val open = store.create(Kind.typed, Codec.pcm_s16le, "Africa/Cairo")
        open.appendAudio("PLAINAUDIO".toByteArray(Charsets.US_ASCII))
        open.update { it.copy(text = "SECRET-هادي") }
        open.finish(0)

        val secretUtf8 = "SECRET-هادي".toByteArray(Charsets.UTF_8)
        val secretUtf16 = "SECRET-هادي".toByteArray(Charsets.UTF_16)
        val audioAscii = "PLAINAUDIO".toByteArray(Charsets.US_ASCII)
        tmp.root.walkTopDown().filter { it.isFile }.forEach { f ->
            val bytes = f.readBytes()
            assertFalse("found secret text in $f", contains(bytes, secretUtf8))
            assertFalse("found secret text (utf16) in $f", contains(bytes, secretUtf16))
            assertFalse("found plain audio in $f", contains(bytes, audioAscii))
        }
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    @Test
    fun meta_rewrite_is_atomic() {
        val store = newStore()
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        open.update { it.copy(mood = Mood(scale = 2)) }
        val id = open.entry.id
        open.finish(0)

        // A stale .tmp left behind by a previous (interrupted) rewrite, next to a *good* meta.pdy,
        // must not be mistaken for meta: meta.pdy always wins when it's there.
        File(File(tmp.root, id), "meta.pdy.tmp").writeBytes(byteArrayOf(1, 2, 3))

        val listed = store.list(device.private)
        assertEquals(1, listed.size)
        assertEquals(State.Done, listed[0].entry!!.state)
    }

    @Test
    fun missing_meta_falls_back_to_tmp() {
        val store = newStore()
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        open.update { it.copy(mood = Mood(scale = 4)) }
        val id = open.entry.id
        open.finish(0)

        // Simulate a crash between writing meta.pdy.tmp and renaming it away: the tmp still
        // holds a good, decodable frame, and the real meta.pdy never made it (or was removed).
        val dir = File(tmp.root, id)
        File(dir, "meta.pdy").copyTo(File(dir, "meta.pdy.tmp"), overwrite = true)
        assertTrue(File(dir, "meta.pdy").delete())

        val listed = store.list(device.private)
        assertEquals(1, listed.size)
        assertNull(listed[0].error)
        assertEquals(State.Done, listed[0].entry!!.state)
        assertEquals(4, listed[0].entry!!.mood?.scale)
    }

    @Test
    fun interrupted_entry_is_listed() {
        val storeA = newStore()
        val open = storeA.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = open.entry.id
        open.appendAudio("chunk-0".toByteArray())
        open.appendAudio("chunk-1".toByteArray())
        // open is dropped here (simulating a kill) without finish(): storeA's activeId still
        // holds it, so a *new* EntryStore instance is needed to see it as unattended.

        val storeB = newStore()
        val listed = storeB.list(device.private)
        assertEquals(1, listed.size)
        assertEquals(id, listed[0].id)
        assertEquals(State.Interrupted, listed[0].entry!!.state)

        val frames = storeB.openForRead(id, device.private).useAudioFrames { seq -> seq.map { String(it) }.toList() }
        assertEquals(listOf("chunk-0", "chunk-1"), frames)
    }

    @Test
    fun open_for_read_reports_interrupted() {
        val storeA = newStore()
        val open = storeA.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = open.entry.id
        // Dropped without finish(): storeA still thinks it's active, but a fresh instance
        // (storeB, activeId == null) has no live writer for it.

        val storeB = newStore()
        val read = storeB.openForRead(id, device.private)
        assertEquals(State.Interrupted, read.entry.state)
    }

    @Test
    fun failed_append_truncates_and_closes() {
        val store = newStore()
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = open.entry.id

        // Fail on the 5th raw write(): header (1), frame-0 length+ciphertext (2, 3), frame-1
        // length prefix (4, succeeds - these bytes really land on disk), then frame-1's
        // ciphertext (5). So the failure hits after real bytes of frame 1 are written, which
        // is what actually exercises the truncate-back-to-position path (failing on call 4
        // instead would leave nothing of frame 1 to truncate, and the test would pass even
        // with truncation removed).
        store.openAudioStream = { f, _ -> FailingAfterWrites(f, failOnCall = 5) }

        open.appendAudio("chunk-0".toByteArray())
        val audioFile = File(File(tmp.root, id), "audio.pdy")
        val lengthBeforeFailedAppend = audioFile.length()

        try {
            open.appendAudio("chunk-1".toByteArray())
            fail("expected the injected write failure to propagate")
        } catch (e: IOException) {
            // expected
        }
        // Frame 1's length prefix really hit disk (call 4) before ciphertext failed (call 5);
        // the file must be truncated back, not merely left un-appended-to further.
        assertEquals(lengthBeforeFailedAppend, audioFile.length())

        // The entry is closed for writing: no retry, no reused frame index/nonce.
        try {
            open.appendAudio("chunk-2".toByteArray())
            fail("expected appendAudio to fail fast after a write failure")
        } catch (e: IOException) {
            assertEquals("entry closed after a write failure", e.message)
        }

        // Exactly one (unreadable-as-garbage) frame made it to disk.
        val frames = store.openForRead(id, device.private).useAudioFrames { seq -> seq.map { String(it) }.toList() }
        assertEquals(listOf("chunk-0"), frames)
    }

    @Test
    fun failed_header_write_leaves_no_audio_file() {
        val store = newStore()
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = open.entry.id

        // Fail on the very first raw write(): the audio.pdy header itself.
        store.openAudioStream = { f, _ -> FailingAfterWrites(f, failOnCall = 1) }

        try {
            open.appendAudio("chunk-0".toByteArray())
            fail("expected the injected header-write failure to propagate")
        } catch (e: IOException) {
            // expected
        }

        assertFalse(File(File(tmp.root, id), "audio.pdy").isFile)
        val frames = store.openForRead(id, device.private).useAudioFrames { seq -> seq.toList() }
        assertTrue(frames.isEmpty())

        // The entry is closed for writing: no retry.
        try {
            open.appendAudio("chunk-1".toByteArray())
            fail("expected appendAudio to fail fast after a write failure")
        } catch (e: IOException) {
            assertEquals("entry closed after a write failure", e.message)
        }
    }

    @Test
    fun hidden_entries_flagged() {
        val store = newStore()
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = open.entry.id
        open.finish(0)

        store.setHidden(id, true, device.private)

        val listed = store.list(device.private)
        assertEquals(1, listed.size)
        assertTrue(listed[0].entry!!.hidden)
        assertTrue(File(tmp.root, id).isDirectory)
    }

    @Test
    fun unreadable_meta_listed_with_error() {
        val store = newStore()
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = open.entry.id
        open.finish(0)

        FileOutputStream(File(File(tmp.root, id), "meta.pdy")).use { it.write("not a sealed entry".toByteArray()) }

        val listed = store.list(device.private)
        assertEquals(1, listed.size)
        assertNull(listed[0].entry)
        assertNotNull(listed[0].error)
    }

    @Test
    fun typed_entry_has_no_codec_and_no_audio() {
        // create() needs a non-null Codec; a typed entry (Task 8, DiaryActivity's "Write
        // instead") clears it right back out before finish() and never calls appendAudio -
        // no audio.pdy is ever written. active = false: see typed_create_does_not_steal_active_id.
        val store = newStore()
        val open = store.create(Kind.typed, Codec.pcm_s16le, "Africa/Cairo", active = false)
        val id = open.entry.id
        open.update { it.copy(codec = null, text = "hello") }
        open.finish(0)

        assertFalse(File(File(tmp.root, id), "audio.pdy").exists())

        val listed = store.list(device.private)
        assertEquals(1, listed.size)
        val entry = listed[0].entry!!
        assertEquals(Kind.typed, entry.kind)
        assertNull(entry.codec)
        assertEquals("hello", entry.text)
    }

    @Test
    fun typed_create_does_not_steal_active_id() {
        // A spoken recording is still in progress (unfinished, no appendAudio/finish yet) when
        // a typed entry ("Write instead") is created and saved in the meantime. Without
        // active = false, the typed create's own entry.id would overwrite EntryStore.activeId -
        // the still-recording spoken entry would then show up as State.Interrupted (it's still
        // State.Recording on disk, with no live writer left to exempt it from that).
        val store = newStore()
        val spoken = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        assertEquals(spoken.entry.id, store.activeId)

        val typed = store.create(Kind.typed, Codec.pcm_s16le, "Africa/Cairo", active = false)
        assertEquals(spoken.entry.id, store.activeId) // unchanged - activeId was never stolen
        typed.update { it.copy(codec = null, text = "hello") }
        typed.finish(0)

        assertEquals(spoken.entry.id, store.activeId) // typed.finish() didn't clear it either

        // list() excludes activeId entirely (it has its own live OpenEntry) rather than
        // reporting it Interrupted - the only way to see that is via the live OpenEntry.entry.
        val listed = store.list(device.private)
        assertEquals(1, listed.size)
        assertEquals(typed.entry.id, listed[0].entry?.id)
        assertEquals(State.Recording, spoken.entry.state)
    }

    @Test
    fun failed_update_keeps_previous_entry() {
        // The recipients() lambda throws on its 2nd call - the 1st is create()'s own initial
        // writeMeta, so update() is what hits the failure. The in-memory entry must still be
        // exactly what it was before this call: update() must not get ahead of what's on disk.
        var calls = 0
        val store = EntryStore(
            tmp.root,
            {
                calls++
                if (calls > 1) throw IOException("injected recipients failure (test)")
                recipients()
            },
            { now },
            resumeKeys = InMemoryResumeKeys(),
        )
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val before = open.entry

        try {
            open.update { it.copy(mood = Mood(scale = 5)) }
            fail("expected update() to propagate the injected failure")
        } catch (e: IOException) {
            // expected
        }

        assertEquals(before, open.entry)
    }

    private val jpeg = "\u00ff\u00d8JPEG-SECRET-PIXELS".toByteArray(Charsets.ISO_8859_1) + ByteArray(2048) { (it * 7).toByte() }

    private fun photoFiles(id: String) = File(tmp.root, id).list()!!.filter { it.startsWith("photo-") }.sorted()

    @Test
    fun addPhoto_seals_and_lists() {
        val store = newStore()
        val open = store.create(Kind.paper, Codec.opus, "Africa/Cairo", active = false)
        open.finish(0)
        val id = open.entry.id

        val page = open.addPhoto(jpeg, PhotoRole.page, PhotoSource.camera, 1200, 1600, 1_794_000_000_000L)
        assertEquals(listOf(page), open.entry.photos)
        assertEquals(listOf(photoFileName(page.id)), photoFiles(id))
        assertTrue(Regex("^photo-[0-9A-HJKMNP-TV-Z]{26}\\.pdy$").matches(photoFileName(page.id)))
        assertEquals(PhotoRole.page, page.role)
        assertEquals(PhotoSource.camera, page.source)
        assertEquals(1200, page.width)
        assertEquals(1600, page.height)
        assertEquals(1_794_000_000_000L, page.takenAt)
        tmp.root.walkTopDown().filter { it.isFile }.forEach { f ->
            assertFalse("found photo bytes in $f", contains(f.readBytes(), "JPEG-SECRET-PIXELS".toByteArray(Charsets.US_ASCII)))
        }

        // A closed entry gets photos through ReadEntry, which holds the decoded meta.
        val read = store.openForRead(id, device.private)
        assertEquals(listOf(page), read.entry.photos)
        val second = read.addPhoto(byteArrayOf(1, 2, 3), PhotoRole.photo, PhotoSource.gallery, 4, 3, null)
        assertEquals(listOf(page, second), store.openForRead(id, device.private).entry.photos)
        assertEquals(listOf(page, second), store.list(device.private).single().entry!!.photos)

        val again = store.openForRead(id, device.private)
        assertTrue(jpeg.contentEquals(again.readPhoto(page.id)))
        assertTrue(byteArrayOf(1, 2, 3).contentEquals(again.readPhoto(second.id)))
        assertTrue("no temp left", File(tmp.root, id).list()!!.none { it.endsWith(".tmp") })
    }

    @Test
    fun readPhoto_needs_exactly_one_frame() {
        val store = newStore()
        val open = store.create(Kind.paper, Codec.opus, "Africa/Cairo", active = false)
        open.finish(0)
        val photo = open.addPhoto(jpeg, PhotoRole.page, PhotoSource.camera, 1, 1, null)
        val file = File(File(tmp.root, open.entry.id), photoFileName(photo.id))
        val good = file.readBytes()

        // A second frame (sealed under the same key) after the first: not a photo file.
        val key = EntryKey.new(recipients())
        val twoFrames = java.io.ByteArrayOutputStream().also { out ->
            out.write(key.header())
            FrameWriter(out, key, ROLE_PHOTO).apply { write(jpeg); write(jpeg) }
        }.toByteArray()
        for (bad in listOf(twoFrames, good.copyOf(good.size - 1), good + byteArrayOf(0, 0, 0))) {
            file.writeBytes(bad)
            try {
                store.openForRead(open.entry.id, device.private).readPhoto(photo.id)
                fail("a photo file that isn't exactly one frame must not read")
            } catch (e: IOException) {
                // expected
            }
        }
    }

    @Test
    fun addPhoto_rolls_back_on_meta_failure() {
        // recipients() call 1 is create()'s meta, call 2 seals the photo, call 3 is the meta
        // write that would list it: that one fails, so the sealed photo file must go too.
        var calls = 0
        val store = EntryStore(
            tmp.root,
            {
                calls++
                if (calls == 3) throw IOException("injected recipients failure (test)")
                recipients()
            },
            { now },
            resumeKeys = InMemoryResumeKeys(),
        )
        val open = store.create(Kind.paper, Codec.opus, "Africa/Cairo", active = false)
        try {
            open.addPhoto(jpeg, PhotoRole.page, PhotoSource.camera, 1, 1, null)
            fail("expected addPhoto() to propagate the injected failure")
        } catch (e: IOException) {
            // expected
        }
        assertTrue(open.entry.photos.isEmpty())
        assertEquals(emptyList<String>(), photoFiles(open.entry.id))

        // Too large for one frame: refused before anything is listed, nothing left on disk.
        try {
            open.addPhoto(ByteArray(MAX_FRAME_CT), PhotoRole.page, PhotoSource.camera, 1, 1, null)
            fail("a photo over MAX_FRAME_CT must be refused")
        } catch (e: IllegalArgumentException) {
            // expected
        }
        assertTrue(open.entry.photos.isEmpty())
        assertEquals(emptyList<String>(), photoFiles(open.entry.id))
        assertTrue(store.openForRead(open.entry.id, device.private).entry.photos.isEmpty())
    }

    @Test
    fun two_read_handles_never_drop_each_others_photos() {
        // A screen reopened mid-batch holds a second ReadEntry on the same entry: every write
        // re-reads meta, so neither handle's stale copy unlists the other's photos or brings a
        // removed one back.
        val store = newStore()
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo", active = false)
        open.finish(0)
        val id = open.entry.id
        val a = store.openForRead(id, device.private)
        val b = store.openForRead(id, device.private)

        val p1 = a.addPhoto(jpeg, PhotoRole.photo, PhotoSource.camera, 1, 1, null)
        val p2 = b.addPhoto(jpeg, PhotoRole.photo, PhotoSource.gallery, 1, 1, null)
        assertEquals(listOf(p1, p2), store.openForRead(id, device.private).entry.photos)
        val p3 = a.addPhoto(jpeg, PhotoRole.photo, PhotoSource.camera, 1, 1, null)
        assertEquals(listOf(p1, p2, p3), store.openForRead(id, device.private).entry.photos)

        b.removePhoto(p1.id)
        a.addPhoto(jpeg, PhotoRole.photo, PhotoSource.camera, 1, 1, null).also { p4 ->
            assertEquals(listOf(p2, p3, p4), store.openForRead(id, device.private).entry.photos)
            assertEquals(listOf(p2, p3, p4), a.entry.photos)
        }
        // A stale handle removing what the other already removed: still removed, nothing else lost.
        a.removePhoto(p1.id)
        assertFalse(store.openForRead(id, device.private).entry.photos.any { it.id == p1.id })

        // A mood edit through a handle that never saw these photos keeps them all.
        val stale = store.openForRead(id, device.private)
        val p5 = a.addPhoto(jpeg, PhotoRole.photo, PhotoSource.camera, 1, 1, null)
        stale.update { it.copy(mood = Mood(scale = 4)) }
        val after = store.openForRead(id, device.private).entry
        assertEquals(4, after.mood?.scale)
        assertTrue(after.photos.any { it.id == p5.id })
        assertEquals(4, after.photos.size)
        assertEquals(after.photos.map { it.id }.sorted(), photoFiles(id).map { it.removePrefix("photo-").removeSuffix(".pdy") }.sorted())
    }

    @Test
    fun openForRead_sweeps_stray_photo_temps() {
        // A crash mid-seal leaves photo-<id>.pdy.tmp (ciphertext nothing lists): opening the
        // entry removes it. Other temps (meta's, a rewrap's) and real photos stay.
        val store = newStore()
        val open = store.create(Kind.paper, Codec.opus, "Africa/Cairo", active = false)
        open.finish(0)
        val photo = open.addPhoto(jpeg, PhotoRole.page, PhotoSource.camera, 1, 1, null)
        val dir = File(tmp.root, open.entry.id)
        val stray = File(dir, photoFileName(Ulid.next(now)) + ".tmp").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val rewrap = File(dir, photoFileName(photo.id) + ".rewrap").apply { writeBytes(byteArrayOf(4)) }
        val odd = File(dir, "photo-not-a-ulid.pdy.tmp").apply { writeBytes(byteArrayOf(5)) }

        val read = store.openForRead(open.entry.id, device.private)
        assertFalse(stray.exists())
        assertTrue(rewrap.exists())
        assertTrue(odd.exists())
        assertEquals(listOf(photo), read.entry.photos)
        assertTrue(jpeg.contentEquals(read.readPhoto(photo.id)))
    }

    @Test
    fun removePhoto_deletes_file() {
        val store = newStore()
        val open = store.create(Kind.paper, Codec.opus, "Africa/Cairo", active = false)
        val first = open.addPhoto(jpeg, PhotoRole.page, PhotoSource.camera, 1, 1, null)
        val second = open.addPhoto(jpeg, PhotoRole.page, PhotoSource.camera, 1, 1, null)
        open.finish(0)
        val id = open.entry.id

        open.removePhoto(first.id)
        assertEquals(listOf(second), open.entry.photos)
        assertEquals(listOf(photoFileName(second.id)), photoFiles(id))

        val read = store.openForRead(id, device.private)
        assertEquals(listOf(second), read.entry.photos)
        // Not in meta: only a stray file, if there is one, goes.
        val stray = Ulid.next(now)
        File(File(tmp.root, id), photoFileName(stray)).writeBytes(byteArrayOf(9))
        read.removePhoto(stray)
        read.removePhoto(first.id)
        assertEquals(listOf(photoFileName(second.id)), photoFiles(id))
        read.removePhoto(second.id)
        assertEquals(emptyList<String>(), photoFiles(id))
        assertTrue(store.openForRead(id, device.private).entry.photos.isEmpty())

        try {
            read.removePhoto("../meta")
            fail("a photo id that isn't a ULID must be refused")
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun unreadable_count_ignores_readable_and_hidden() {
        val readableVisible = Listed(Entry(id = "a", recordedAt = 0, zone = "UTC", kind = Kind.spoken, codec = Codec.opus), "a", null)
        val readableHidden = Listed(
            Entry(id = "b", recordedAt = 0, zone = "UTC", kind = Kind.spoken, codec = Codec.opus, hidden = true),
            "b",
            null,
        )
        val unreadable1 = Listed(null, "c", "meta unreadable: BadPaddingException")
        val unreadable2 = Listed(null, "d", "meta unreadable: IOException")

        assertEquals(2, unreadableCount(listOf(readableVisible, readableHidden, unreadable1, unreadable2)))
        assertEquals(0, unreadableCount(listOf(readableVisible, readableHidden)))
        assertEquals(0, unreadableCount(emptyList()))
    }

    @Test
    fun failed_create_leaves_no_dir() {
        var noKeys = true
        val store = EntryStore(tmp.root, { if (noKeys) throw NoRecipients() else recipients() }, { now }, resumeKeys = InMemoryResumeKeys())

        try {
            store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
            fail("create without recipients must throw")
        } catch (e: NoRecipients) {
            // expected
        }

        assertNull(store.activeId)
        assertEquals(0, tmp.root.listFiles { f -> f.isDirectory }!!.size)

        // An empty entry dir (left by an older build's failed create) is not an entry: not
        // listed, so Home never counts it as "can't be opened".
        assertTrue(File(tmp.root, "01M7Q5CQG00VKP61JMHXG1PGJ9").mkdirs())
        noKeys = false
        assertEquals(0, store.list(device.private).size)
    }

    @Test
    fun discard_removes_the_entry_and_its_files() {
        val store = newStore()
        val keep = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        keep.finish(10_000)
        now += 1000
        val gone = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        gone.appendAudio("chunk".toByteArray())
        gone.finish(2_000)

        assertTrue(store.discard(gone.entry.id))

        assertFalse(File(tmp.root, gone.entry.id).exists())
        assertEquals(listOf(keep.entry.id), store.list(device.private).map { it.id })
        // Already gone: nothing to delete, no error.
        assertFalse(store.discard(gone.entry.id))
    }

    @Test
    fun discard_refuses_the_entry_being_recorded() {
        val store = newStore()
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        try {
            store.discard(open.entry.id)
            fail("discarding the live recording must throw")
        } catch (e: IllegalStateException) {
            // expected
        }
        assertTrue(File(tmp.root, open.entry.id).isDirectory)
    }

    @Test
    fun discard_refuses_a_path() {
        val store = newStore()
        for (bad in listOf("", ".", "..", "../x", "a/b")) {
            try {
                store.discard(bad)
                fail("\"$bad\" must be refused")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun discard_only_short_and_never_uploaded() {
        assertTrue(canDiscard(0, uploaded = false))
        assertTrue(canDiscard(DISCARD_UNDER_MS - 1, uploaded = false))
        assertFalse(canDiscard(DISCARD_UNDER_MS, uploaded = false))
        assertFalse(canDiscard(1_000, uploaded = true))
    }

    // --- Resumable audio (pause/quiet Task 1) ---

    private fun storeWith(keys: ResumeKeys) = EntryStore(tmp.root, ::recipients, { now }, resumeKeys = keys)

    private fun audioOf(store: EntryStore, id: String): List<String> =
        store.openForRead(id, device.private).useAudioFrames { seq -> seq.map { String(it) }.toList() }

    private fun audioFile(id: String) = File(File(tmp.root, id), "audio.pdy")

    @Test
    fun resume_continues_frames() {
        val keys = InMemoryResumeKeys()
        val storeA = storeWith(keys)
        val open = storeA.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = open.entry.id
        for (i in 0 until 3) open.appendAudio("chunk-$i".toByteArray())
        // Killed: storeA and open are dropped without finish().

        val storeB = storeWith(keys)
        val resumed = storeB.resume(id, device.private)
        assertEquals(id, storeB.activeId)
        assertEquals(State.Recording, resumed.entry.state)
        for (i in 3 until 5) resumed.appendAudio("chunk-$i".toByteArray())
        resumed.finish(10_000)

        assertEquals((0 until 5).map { "chunk-$it" }, audioOf(storeB, id))
    }

    @Test
    fun resume_after_partial_frame_continues_index() {
        val keys = InMemoryResumeKeys()
        val storeA = storeWith(keys)
        val open = storeA.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = open.entry.id
        for (i in 0 until 3) open.appendAudio("chunk-$i".toByteArray())
        val whole = audioFile(id).length()
        // A kill mid-frame: frame 3's length prefix and part of its ciphertext reached disk.
        FileOutputStream(audioFile(id), true).use { out ->
            out.write(byteArrayOf(0, 0, 0, 40))
            out.write(ByteArray(13) { 7 })
        }
        assertTrue(audioFile(id).length() > whole)

        val storeB = storeWith(keys)
        val seen = mutableListOf<Long>()
        storeB.onAudioEncrypt = { seen += it }
        val resumed = storeB.resume(id, device.private)
        assertEquals("the partial frame is cut", whole, audioFile(id).length())
        resumed.appendAudio("chunk-3".toByteArray())
        resumed.appendAudio("chunk-4".toByteArray())
        resumed.finish(10_000)

        assertEquals(listOf(3L, 4L), seen)
        assertEquals((0 until 5).map { "chunk-$it" }, audioOf(storeB, id))
    }

    @Test
    fun resume_twice_never_reuses_an_index() {
        val keys = InMemoryResumeKeys()
        val seen = mutableListOf<Long>()
        val chunks = mutableListOf<String>()
        fun write(open: EntryStore.OpenEntry, n: Int) = repeat(n) {
            val c = "chunk-${chunks.size}"
            open.appendAudio(c.toByteArray())
            chunks += c
        }

        val storeA = storeWith(keys).apply { onAudioEncrypt = { seen += it } }
        val first = storeA.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = first.entry.id
        write(first, 3)
        // Killed while recording.

        val storeB = storeWith(keys).apply { onAudioEncrypt = { seen += it } }
        val second = storeB.resume(id, device.private)
        write(second, 2)
        // Paused in this process, then resumed: meta comes from this process, no private key.
        second.update { it.copy(state = State.Paused, pauses = it.pauses + 1_000) }
        second.close()
        assertNull(storeB.activeId)
        val third = storeB.resume(id)
        write(third, 1)
        // Killed again, with a frame cut off halfway.
        FileOutputStream(audioFile(id), true).use { it.write(byteArrayOf(0, 0, 0)) }

        val storeC = storeWith(keys).apply { onAudioEncrypt = { seen += it } }
        assertEquals(State.Paused, storeC.list(device.private).single().entry!!.state)
        val fourth = storeC.resume(id, device.private)
        write(fourth, 2)
        fourth.finish(20_000)

        assertEquals("an index was encrypted twice: $seen", seen.size, seen.toSet().size)
        assertEquals((0L until 8L).toList(), seen)
        assertEquals(chunks, audioOf(storeC, id))
        assertEquals(listOf(1_000L), storeC.openForRead(id, device.private).entry.pauses)
    }

    @Test
    fun closed_handle_writes_no_more() {
        val store = newStore()
        val open = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        open.appendAudio("chunk-0".toByteArray())
        open.close()
        try {
            open.appendAudio("chunk-1".toByteArray())
            fail("a closed handle must not write: its frame index belongs to the next resume")
        } catch (e: IllegalStateException) {
            // expected
        }
    }

    @Test
    fun stale_handle_after_resume_is_dead() {
        val keys = InMemoryResumeKeys()
        val store = storeWith(keys)
        val old = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = old.entry.id
        old.appendAudio("chunk-0".toByteArray())
        old.update { it.copy(state = State.Paused, durationMs = 2_000, pauses = listOf(2_000)) }
        old.close()
        val live = store.resume(id)
        live.update { it.copy(marks = listOf(2_500)) }

        val stale: List<Pair<String, () -> Unit>> = listOf(
            "finish" to { old.finish(1) },
            "update" to { old.update { it.copy(durationMs = 0) } },
            "discard" to { old.discard() },
            "dropAudio" to { old.dropAudio() },
            "resume" to { old.resume(Codec.opus) },
            "appendAudio" to { old.appendAudio("x".toByteArray()) },
            "addPhoto" to { old.addPhoto(ByteArray(8), PhotoRole.photo, PhotoSource.camera, 1, 1, null) },
            "removePhoto" to { old.removePhoto("01M7Q5CQG00VKP61JMHXG1PGJ0") },
        )
        for ((name, call) in stale) {
            try {
                call()
                fail("stale handle's $name must throw")
            } catch (e: IllegalStateException) {
                // expected
            }
        }
        old.close() // closing again neither throws nor lets go of the live writer's slot

        assertEquals(id, store.activeId)
        assertTrue(keys.has(id))
        live.appendAudio("chunk-1".toByteArray())
        live.finish(4_000)
        assertNull(store.activeId)
        val read = store.openForRead(id, device.private)
        assertEquals(listOf(2_500L), read.entry.marks)
        assertEquals(listOf(2_000L), read.entry.pauses)
        assertEquals(listOf("chunk-0", "chunk-1"), audioOf(store, id))
    }

    @Test
    fun resume_key_saved_on_first_audio_and_deleted_on_finish_and_discard() {
        val keys = InMemoryResumeKeys()
        val store = storeWith(keys)

        val finished = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        assertFalse(keys.has(finished.entry.id))
        finished.appendAudio("chunk".toByteArray())
        assertTrue(keys.has(finished.entry.id))
        finished.finish(1_000)
        assertFalse(keys.has(finished.entry.id))

        now += 1000
        val cancelled = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        cancelled.appendAudio("chunk".toByteArray())
        assertTrue(keys.has(cancelled.entry.id))
        assertTrue(cancelled.discard())
        assertFalse(keys.has(cancelled.entry.id))

        now += 1000
        val paused = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        paused.appendAudio("chunk".toByteArray())
        paused.close()
        assertTrue(store.discard(paused.entry.id))
        assertFalse(keys.has(paused.entry.id))

        now += 1000
        val dropped = store.create(Kind.paper, Codec.opus, "Africa/Cairo")
        dropped.appendAudio("chunk".toByteArray())
        dropped.dropAudio()
        assertFalse(keys.has(dropped.entry.id))
    }

    @Test
    fun crashed_recording_lists_as_paused_with_key_else_interrupted() {
        val keys = InMemoryResumeKeys()
        val storeA = storeWith(keys)
        val withAudio = storeA.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        withAudio.appendAudio("chunk".toByteArray())
        now += 1000
        val noAudio = storeA.create(Kind.spoken, Codec.opus, "Africa/Cairo") // no key: audio never started
        // Killed.

        val storeB = storeWith(keys)
        val states = storeB.list(device.private).associate { it.id to it.entry!!.state }
        assertEquals(State.Paused, states[withAudio.entry.id])
        assertEquals(State.Interrupted, states[noAudio.entry.id])
        assertEquals(State.Paused, storeB.openForRead(withAudio.entry.id, device.private).entry.state)

        // A store whose keys are gone (another device, a lost Keystore key): Interrupted, as before.
        val storeC = storeWith(InMemoryResumeKeys())
        assertEquals(setOf(State.Interrupted), storeC.list(device.private).map { it.entry!!.state }.toSet())
    }

    @Test
    fun resume_without_key_throws() {
        val storeA = storeWith(InMemoryResumeKeys())
        val open = storeA.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        open.appendAudio("chunk".toByteArray())

        val storeB = storeWith(InMemoryResumeKeys())
        try {
            storeB.resume(open.entry.id, device.private)
            fail("no resume key: not resumable")
        } catch (e: NotResumable) {
            // expected
        }
        assertNull(storeB.activeId)
    }

    @Test
    fun resume_refuses_a_live_writer_and_a_finished_entry() {
        val keys = InMemoryResumeKeys()
        val store = storeWith(keys)
        val paused = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        paused.appendAudio("chunk".toByteArray())
        paused.close()
        now += 1000
        val live = store.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        try {
            store.resume(paused.entry.id)
            fail("only one writer at a time")
        } catch (e: IllegalStateException) {
            // expected
        }
        assertEquals(live.entry.id, store.activeId)
        live.appendAudio("chunk".toByteArray())
        val (secret, prefix) = keys.load(live.entry.id)!!
        live.finish(1_000)
        // Even if a key were left behind, a Done entry is never written to again.
        keys.save(live.entry.id, secret, prefix)
        try {
            store.resume(live.entry.id, device.private)
            fail("a finished entry is not resumable")
        } catch (e: NotResumable) {
            // expected
        }
        assertNull(store.activeId)
    }

    @Test
    fun file_resume_keys_round_trip_and_bind_to_the_entry() {
        val wrapping = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val keys = FileResumeKeys(tmp.root, { wrapping })
        val a = "01M7Q5CQG00VKP61JMHXG1PGJ0"
        val b = "01M7Q5CQG00VKP61JMHXG1PGJ1"
        File(tmp.root, a).mkdirs()
        File(tmp.root, b).mkdirs()
        val secret = ByteArray(32) { it.toByte() }
        val prefix = byteArrayOf(9, 8, 7, 6)

        assertFalse(keys.has(a))
        assertNull(keys.load(a))
        keys.save(a, secret, prefix)
        assertTrue(keys.has(a))
        assertEquals(listOf("resume.key"), File(tmp.root, a).list()!!.toList())
        val (s, p) = keys.load(a)!!
        assertTrue(s.contentEquals(secret) && p.contentEquals(prefix))
        assertFalse("never stored in the clear", contains(resumeKeyFile(tmp.root, a).readBytes(), secret))

        // Copied into another entry's directory, it doesn't open there.
        resumeKeyFile(tmp.root, a).copyTo(resumeKeyFile(tmp.root, b))
        assertNull(keys.load(b))

        keys.delete(a)
        assertFalse(keys.has(a))
        keys.delete(a) // nothing to delete is fine
    }

    @Test
    fun resume_refuses_a_last_frame_that_wont_authenticate() {
        // Power loss can leave the last frame whole by its length but not its bytes. It is never
        // cut and resealed (its index was sealed once: that would reuse the nonce), so frames
        // after it would be unreadable: resume refuses, logged, and the entry can only be stopped.
        val logged = mutableListOf<String>()
        DiaryLog.sink = { _, msg -> logged += msg }
        val keys = InMemoryResumeKeys()
        val storeA = storeWith(keys)
        val open = storeA.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = open.entry.id
        for (i in 0 until 2) open.appendAudio("chunk-$i".toByteArray())
        // Killed; the last byte of the last frame's tag never made it.
        val file = audioFile(id)
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x5a).toByte()
        file.writeBytes(bytes)

        val storeB = storeWith(keys)
        val seen = mutableListOf<Long>()
        storeB.onAudioEncrypt = { seen += it }
        try {
            storeB.resume(id, device.private)
            fail("resume must refuse a tail that won't authenticate")
        } catch (e: NotResumable) {
            // expected
        }
        assertTrue(seen.isEmpty())
        assertNull(storeB.activeId)
        assertTrue("nothing cut", bytes.contentEquals(file.readBytes()))
        assertTrue(logged.any { "last frame" in it && id in it })
        assertEquals(listOf("chunk-0"), audioOf(storeB, id))
        // Stopping still works.
        storeB.finishPaused(id, device.private)
        assertFalse(keys.has(id))
    }

    @Test
    fun a_refused_resume_closes_the_audio_stream_it_opened() {
        // The stream is opened before the tail is checked: a refusal (here the last frame won't
        // authenticate) must close it, not leave one fd per tap on a corrupted entry.
        val keys = InMemoryResumeKeys()
        val storeA = storeWith(keys)
        val open = storeA.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = open.entry.id
        for (i in 0 until 2) open.appendAudio("chunk-$i".toByteArray())
        val file = audioFile(id)
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x5a).toByte()
        file.writeBytes(bytes)

        val storeB = storeWith(keys)
        val opened = mutableListOf<ClosingCounted>()
        storeB.openAudioStream = { f, append -> ClosingCounted(f, append).also { opened += it } }
        try {
            storeB.resume(id, device.private)
            fail("resume must refuse a tail that won't authenticate")
        } catch (e: NotResumable) {
            // expected
        }
        assertEquals(1, opened.size)
        assertTrue("the refused resume's stream is closed", opened.single().closed)
    }

    @Test
    fun read_entry_update_keeps_the_stored_recording_state() {
        // A kill cut the recording off: meta is stored Recording and reported Paused. An edit
        // through ReadEntry must write Recording back, or a resume would take it for a pause
        // and trust its stale length.
        val keys = InMemoryResumeKeys()
        val storeA = storeWith(keys)
        val open = storeA.create(Kind.spoken, Codec.opus, "Africa/Cairo")
        val id = open.entry.id
        open.appendAudio("chunk-0".toByteArray())
        // Killed.

        val storeB = storeWith(keys)
        val read = storeB.openForRead(id, device.private)
        assertEquals(State.Paused, read.entry.state)
        read.update { it.copy(hidden = true) }
        assertEquals(State.Paused, storeB.list(device.private).single().entry!!.state)

        val resumed = storeWith(keys).resume(id, device.private)
        assertEquals(State.Recording, resumed.resumedFrom)
        assertTrue(resumed.entry.hidden)
        resumed.close()
    }
}
