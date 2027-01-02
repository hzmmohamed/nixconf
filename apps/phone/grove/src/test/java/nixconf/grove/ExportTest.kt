package nixconf.grove

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExportTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun zip_holds_only_sealed_files() {
        val entryDir = File(tmp.root, "entry-1").apply { mkdirs() }
        File(entryDir, "meta.pdy").writeBytes("meta-ciphertext".toByteArray())
        File(entryDir, "audio.pdy").writeBytes("audio-ciphertext".toByteArray())
        File(entryDir, "meta.pdy.tmp").writeBytes("stale-tmp".toByteArray())
        File(entryDir, "stray.txt").writeBytes("not sealed".toByteArray())

        val out = ByteArrayOutputStream()
        exportSealed(tmp.root, out)

        assertEquals(setOf("entry-1/meta.pdy", "entry-1/audio.pdy"), zipEntryNames(out))
    }

    @Test
    fun export_needs_no_private_key() {
        // The signature alone proves it (File + OutputStream, nothing key-shaped). A directory
        // with no sealed files at all still produces a valid (empty) zip rather than throwing.
        val out = ByteArrayOutputStream()
        exportSealed(tmp.root, out)
        assertTrue(zipEntryNames(out).isEmpty())
        assertTrue(out.size() > 0) // a valid empty zip still has an end-of-central-directory record
    }

    @Test
    fun export_includes_photos() {
        val entryDir = File(tmp.root, "entry-1").apply { mkdirs() }
        File(entryDir, "meta.pdy").writeBytes("meta-ciphertext".toByteArray())
        val photo = "photo-01M7Q5CQG00VKP61JMHXG1PGJ0.pdy"
        File(entryDir, photo).writeBytes("photo-ciphertext".toByteArray())
        File(entryDir, "photo-01M7Q5CQG00VKP61JMHXG1PGJ0.pdy.tmp").writeBytes("half-sealed".toByteArray())
        File(entryDir, "photo-01M7Q5CQG00VKP61JMHXG1PGJ0.pdy.rewrap").writeBytes("half-rewrapped".toByteArray())
        File(entryDir, "photo-not-a-ulid.pdy").writeBytes("stray".toByteArray())
        File(entryDir, "photo-01m7q5cqg00vkp61jmhxg1pgj0.pdy").writeBytes("lowercase".toByteArray())

        val out = ByteArrayOutputStream()
        exportSealed(tmp.root, out)

        assertEquals(setOf("entry-1/meta.pdy", "entry-1/$photo"), zipEntryNames(out))
    }

    @Test
    fun export_includes_the_names_book_as_sealed() {
        File(tmp.root, "entry-1").mkdirs()
        File(tmp.root, "entry-1/meta.pdy").writeBytes("meta-ciphertext".toByteArray())
        val sealed = "names-ciphertext".toByteArray()
        File(tmp.root, "names.pdy").writeBytes(sealed)
        File(tmp.root, "names.pdy.tmp").writeBytes("half-written".toByteArray())

        val out = ByteArrayOutputStream()
        exportSealed(tmp.root, out)

        assertEquals(setOf("entry-1/meta.pdy", "names.pdy"), zipEntryNames(out))
        assertTrue(zipBytes(out, "names.pdy").contentEquals(sealed))
    }

    @Test
    fun export_skips_resume_key() {
        val entryDir = File(tmp.root, "entry-1").apply { mkdirs() }
        File(entryDir, "meta.pdy").writeBytes("meta-ciphertext".toByteArray())
        File(entryDir, "audio.pdy").writeBytes("audio-ciphertext".toByteArray())
        File(entryDir, RESUME_KEY_FILE).writeBytes("wrapped-file-key".toByteArray())
        File(entryDir, "$RESUME_KEY_FILE.tmp").writeBytes("half-written".toByteArray())

        val out = ByteArrayOutputStream()
        exportSealed(tmp.root, out)

        assertEquals(setOf("entry-1/meta.pdy", "entry-1/audio.pdy"), zipEntryNames(out))
    }

    @Test
    fun export_cuts_a_torn_audio_frame() {
        // A kill (or a failed write whose truncate also failed) left frame 2 half-written. Resume
        // re-seals frame 2 under the same nonce, so the torn ciphertext must not be exported.
        val device = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair()
        val key = EntryKey.new(listOf(Recipient("device:diary-device-v1", device.public)))
        val whole = ByteArrayOutputStream().apply {
            write(key.header())
            FrameWriter(this, key, ROLE_AUDIO).apply { write("frame-0".toByteArray()); write("frame-1".toByteArray()) }
        }.toByteArray()
        val entryDir = File(tmp.root, "entry-1").apply { mkdirs() }
        File(entryDir, "audio.pdy").writeBytes(whole + byteArrayOf(0, 0, 0, 40, 1, 2, 3, 4, 5))

        val out = ByteArrayOutputStream()
        exportSealed(tmp.root, out)

        assertTrue(zipBytes(out, "entry-1/audio.pdy").contentEquals(whole))
    }

    private fun zipBytes(out: ByteArrayOutputStream, name: String): ByteArray {
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == name) return zip.readBytes()
                entry = zip.nextEntry
            }
        }
        throw AssertionError("$name not in the zip")
    }

    private fun zipEntryNames(out: ByteArrayOutputStream): Set<String> {
        val names = mutableSetOf<String>()
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                names.add(entry.name)
                entry = zip.nextEntry
            }
        }
        return names
    }
}
