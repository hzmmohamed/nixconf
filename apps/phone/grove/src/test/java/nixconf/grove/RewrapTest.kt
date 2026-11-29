package nixconf.grove

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Adding the brain recipient to entries sealed before pairing (protocol §5.1) is a header-only
 * re-wrap: the same file key and nonce prefix, every frame byte identical, one more recipient
 * that opens it. Checked on the golden fixture (through its recovery key, as diary-brain's
 * test_sealed.py does with sealed.rewrap) and through [EntryStore.addRecipients].
 */
class RewrapTest {
    private val golden = File(javaClass.classLoader.getResource("diary/golden")!!.toURI())
    private val brainKeys = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()
    private val brain = Recipient("brain:" + RecoveryKey.fingerprint(brainKeys.public).replace(" ", ""), brainKeys.public, OAEP_SHA256)
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("rewrap").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun recoveryKey(): PrivateKey {
        val b64 = File(golden, "recovery_test_key.pem").readText().lineSequence().filterNot { it.startsWith("-----") }.joinToString("")
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(b64)))
    }

    private fun frames(bytes: ByteArray, key: PrivateKey, prefix: String, role: Byte): ByteArray {
        val input = ByteArrayInputStream(bytes)
        val header = readHeader(input)
        val out = ByteArrayOutputStream()
        FrameReader(input, EntryKey.open(header, key, prefix), role).forEach { out.write(it) }
        return out.toByteArray()
    }

    @Test
    fun golden_rewrap_keeps_every_frame_and_the_brain_opens_it() {
        val entry = golden.listFiles { f -> f.isDirectory }!!.single()
        for ((name, role, expected) in listOf(Triple("audio.pdy", ROLE_AUDIO, "expected_frames.bin"), Triple("meta.pdy", ROLE_META, "expected_meta.json"))) {
            val original = File(entry, name).readBytes()
            val header = readHeader(ByteArrayInputStream(original))
            val newHeader = rewrapHeader(header, recoveryKey(), "recovery:", OAEP_SHA256, listOf(brain))
            val rewrapped = newHeader + original.copyOfRange(header.length(), original.size)

            val after = readHeader(ByteArrayInputStream(rewrapped))
            assertEquals(header.recipients.keys.toList() + brain.id, after.recipients.keys.toList())
            for ((id, wrapped) in header.recipients) assertArrayEquals("$name: $id untouched", wrapped, after.recipients[id])
            assertArrayEquals(header.noncePrefix, after.noncePrefix)
            assertArrayEquals(
                "$name: frames byte for byte",
                original.copyOfRange(header.length(), original.size),
                rewrapped.copyOfRange(after.length(), rewrapped.size),
            )
            val plain = File(golden, expected).readBytes()
            assertArrayEquals(plain, frames(rewrapped, brainKeys.private, "brain:", role))
            assertArrayEquals(plain, frames(rewrapped, recoveryKey(), "recovery:", role))
        }
    }

    @Test
    fun header_length_matches_the_bytes_on_disk() {
        val audio = File(golden.listFiles { f -> f.isDirectory }!!.single(), "audio.pdy")
        val header = FileInputStream(audio).use { readHeader(it) }
        FileChannel.open(audio.toPath(), StandardOpenOption.READ).use { ch ->
            assertEquals(audio.length(), wholeFramesEnd(ch, header.length()))
        }
    }

    @Test
    fun store_adds_the_brain_to_meta_and_audio_atomically() {
        val deviceKeys = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()
        val device = Recipient("device:diary-device-v1", deviceKeys.public, OAEP_SHA256)
        val root = File(dir, "diary").apply { mkdirs() }
        val store = EntryStore(root, { listOf(device) }, { 1_795_000_000_000L })
        val open = store.create(Kind.spoken, Codec.pcm_s16le, "Africa/Cairo")
        open.appendAudio(ByteArray(640) { it.toByte() })
        open.appendAudio(ByteArray(640) { (it * 3).toByte() })
        open.finish(1000)
        val id = open.entry.id
        val audioBefore = File(root, "$id/audio.pdy").readBytes()
        val audioFrames = frames(audioBefore, deviceKeys.private, "device:", ROLE_AUDIO)

        assertEquals(listOf(Rewrap.Done, Rewrap.Done), store.addRecipients(id, listOf(brain), deviceKeys.private))
        val audioAfter = File(root, "$id/audio.pdy").readBytes()
        assertNotEquals(audioBefore.size, audioAfter.size)
        assertArrayEquals(audioFrames, frames(audioAfter, brainKeys.private, "brain:", ROLE_AUDIO))
        assertArrayEquals(audioFrames, frames(audioAfter, deviceKeys.private, "device:", ROLE_AUDIO))
        assertEquals(id, DiaryJson.decodeFromString(Entry.serializer(), String(frames(File(root, "$id/meta.pdy").readBytes(), brainKeys.private, "brain:", ROLE_META))).id)
        assertTrue("no temp left", File(root, id).list()!!.none { it.endsWith(".rewrap") })
        // Twice is a no-op.
        assertEquals(listOf(Rewrap.AlreadyThere, Rewrap.AlreadyThere), store.addRecipients(id, listOf(brain), deviceKeys.private))
        assertArrayEquals(audioAfter, File(root, "$id/audio.pdy").readBytes())
        // The entry still reads as before.
        assertEquals(id, store.openForRead(id, deviceKeys.private).entry.id)
    }

    @Test
    fun a_typed_entry_a_recording_and_a_recovery_only_entry() {
        val deviceKeys = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()
        val recoveryKeys = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.genKeyPair()
        var recipients = listOf(Recipient("device:diary-device-v1", deviceKeys.public, OAEP_SHA256))
        val root = File(dir, "diary").apply { mkdirs() }
        val store = EntryStore(root, { recipients }, { 1_795_000_000_000L })

        val typed = store.create(Kind.typed, Codec.opus, "Africa/Cairo", active = false).also { it.finish(0) }.entry.id
        assertEquals(listOf(Rewrap.Done, Rewrap.NoFile), store.addRecipients(typed, listOf(brain), deviceKeys.private))

        val live = store.create(Kind.spoken, Codec.pcm_s16le, "Africa/Cairo")
        live.appendAudio(ByteArray(640))
        assertEquals(listOf(Rewrap.Done, Rewrap.Busy), store.addRecipients(live.entry.id, listOf(brain), deviceKeys.private))
        live.finish(1000)

        // R23's fallback: sealed to the recovery key alone. The phone can't open it, so it stays as it is.
        recipients = listOf(Recipient("recovery:abcd", recoveryKeys.public, OAEP_SHA256))
        val orphan = store.create(Kind.spoken, Codec.pcm_s16le, "Africa/Cairo")
        orphan.appendAudio(ByteArray(640))
        orphan.finish(1000)
        assertEquals(listOf(Rewrap.NoKey, Rewrap.NoKey), store.addRecipients(orphan.entry.id, listOf(brain), deviceKeys.private))
    }
}
