package nixconf.grove

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class EntryCipherTest {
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

    private fun recipients() = listOf(
        Recipient("device:diary-device-v1", device.public),
        Recipient("recovery:abcd", recovery.public),
    )

    private fun frames(n: Int) = (0 until n).map { "frame-$it-payload".toByteArray() }

    private fun sealed(key: EntryKey, role: Byte, plains: List<ByteArray>): ByteArrayOutputStream {
        val out = ByteArrayOutputStream()
        out.write(key.header())
        val writer = FrameWriter(out, key, role)
        for (p in plains) writer.write(p)
        return out
    }

    @Test
    fun roundtrip_two_recipients() {
        val key = EntryKey.new(recipients())
        val plains = frames(3)
        val sealed = sealed(key, ROLE_META, plains)
        val bytes = sealed.toByteArray()

        val headerIn1 = ByteArrayInputStream(bytes)
        val header1 = readHeader(headerIn1)
        val deviceKey = EntryKey.open(header1, device.private, "device:")
        val fromDevice = FrameReader(headerIn1, deviceKey, ROLE_META).asSequence().toList()
        assertEquals(plains.map { String(it) }, fromDevice.map { String(it) })

        val headerIn2 = ByteArrayInputStream(bytes)
        val header2 = readHeader(headerIn2)
        val recoveryKey = EntryKey.open(header2, recovery.private, "recovery:")
        val fromRecovery = FrameReader(headerIn2, recoveryKey, ROLE_META).asSequence().toList()
        assertEquals(plains.map { String(it) }, fromRecovery.map { String(it) })
    }

    @Test(expected = KeyUnavailable::class)
    fun wrong_private_key_throws_key_unavailable() {
        val key = EntryKey.new(recipients())
        val bytes = sealed(key, ROLE_META, frames(1)).toByteArray()
        val header = readHeader(ByteArrayInputStream(bytes))

        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair()
        EntryKey.open(header, other.private, "device:")
    }

    @Test
    fun truncated_tail_keeps_earlier_frames() {
        val key = EntryKey.new(recipients())
        val plains = frames(3)
        val bytes = sealed(key, ROLE_AUDIO, plains).toByteArray()
        val truncated = bytes.copyOfRange(0, bytes.size - 5)

        val input = ByteArrayInputStream(truncated)
        val header = readHeader(input)
        val readKey = EntryKey.open(header, device.private, "device:")
        val out = FrameReader(input, readKey, ROLE_AUDIO).asSequence().toList()

        assertEquals(2, out.size)
        assertEquals(String(plains[0]), String(out[0]))
        assertEquals(String(plains[1]), String(out[1]))
    }

    @Test
    fun tampered_frame_stops_there() {
        val key = EntryKey.new(recipients())
        val plains = frames(3)
        val bytes = sealed(key, ROLE_AUDIO, plains).toByteArray()

        // Flip a byte inside the second frame's ciphertext.
        val headerLen = key.header().size
        val secondFrameStart = headerLen + (4 + plains[0].size + 16)
        val tampered = bytes.copyOf()
        tampered[secondFrameStart + 4] = (tampered[secondFrameStart + 4].toInt() xor 0xFF).toByte()

        val input = ByteArrayInputStream(tampered)
        val header = readHeader(input)
        val readKey = EntryKey.open(header, device.private, "device:")
        val out = FrameReader(input, readKey, ROLE_AUDIO).asSequence().toList()

        assertEquals(1, out.size)
        assertEquals(String(plains[0]), String(out[0]))
    }

    @Test
    fun frames_not_reorderable() {
        val key = EntryKey.new(recipients())
        val plains = frames(3)
        val bytes = sealed(key, ROLE_AUDIO, plains).toByteArray()
        val headerLen = key.header().size

        // Frame layout: each is u32 len | ct (ct = plaintext + 16-byte GCM tag).
        // Swap frames 1 and 2 (0-based); frame 0 is left untouched.
        val frameLen = 4 + plains[0].size + 16
        val frame1 = bytes.copyOfRange(headerLen + frameLen, headerLen + 2 * frameLen)
        val frame2 = bytes.copyOfRange(headerLen + 2 * frameLen, headerLen + 3 * frameLen)
        val swapped = bytes.copyOf()
        System.arraycopy(frame2, 0, swapped, headerLen + frameLen, frameLen)
        System.arraycopy(frame1, 0, swapped, headerLen + 2 * frameLen, frameLen)

        val input = ByteArrayInputStream(swapped)
        val header = readHeader(input)
        val readKey = EntryKey.open(header, device.private, "device:")
        val out = FrameReader(input, readKey, ROLE_AUDIO).asSequence().toList()

        // Frame 0 still reads; the swapped index-1 slot now holds what was
        // encrypted under AAD index 2, so it fails authentication there.
        assertEquals(1, out.size)
        assertEquals(String(plains[0]), String(out[0]))
    }

    @Test
    fun meta_frame_not_readable_as_audio() {
        val key = EntryKey.new(recipients())
        val bytes = sealed(key, ROLE_META, frames(1)).toByteArray()

        val input = ByteArrayInputStream(bytes)
        val header = readHeader(input)
        val readKey = EntryKey.open(header, device.private, "device:")
        val out = FrameReader(input, readKey, ROLE_AUDIO).asSequence().toList()

        assertTrue(out.isEmpty())
    }

    @Test
    fun header_roundtrips_recipient_ids_and_nonce_prefix() {
        val key = EntryKey.new(recipients())
        val bytes = key.header()
        val header = readHeader(ByteArrayInputStream(bytes))
        assertEquals(setOf("device:diary-device-v1", "recovery:abcd"), header.recipients.keys)
        assertEquals(4, header.noncePrefix.size)
    }

    @Test
    fun bad_magic_is_rejected() {
        val bad = "XXXX".toByteArray() + byteArrayOf(0)
        try {
            readHeader(ByteArrayInputStream(bad))
            assertFalse("expected IOException", true)
        } catch (e: java.io.IOException) {
            // expected
        }
    }

    // Overwrites frame 1's u32 length prefix in a 3-frame file, then checks the
    // reader yields only frame 0 and never throws.
    private fun withForgedLength(badLength: Int): List<ByteArray> {
        val key = EntryKey.new(recipients())
        val plains = frames(3)
        val bytes = sealed(key, ROLE_AUDIO, plains).toByteArray()
        val headerLen = key.header().size
        val frameLen = 4 + plains[0].size + 16
        val secondFrameStart = headerLen + frameLen

        val forged = bytes.copyOf()
        val lenBytes = java.nio.ByteBuffer.allocate(4).putInt(badLength).array()
        System.arraycopy(lenBytes, 0, forged, secondFrameStart, 4)

        val input = ByteArrayInputStream(forged)
        val header = readHeader(input)
        val readKey = EntryKey.open(header, device.private, "device:")
        return FrameReader(input, readKey, ROLE_AUDIO).asSequence().toList()
    }

    @Test
    fun huge_length_stops_cleanly() {
        val out = withForgedLength(0x7FFFFFF0)
        assertEquals(1, out.size)
    }

    @Test
    fun short_length_stops_cleanly() {
        val out = withForgedLength(5)
        assertEquals(1, out.size)
    }

    // Device recipients wrap with OAEP_DEVICE (MGF1-SHA1, what AndroidKeyStore supports
    // before API 34); everyone else (recovery) keeps OAEP_SHA256. Each must unwrap with
    // its own spec, and the wrong one fails - not silently succeed with garbage.
    @Test
    fun per_recipient_oaep_roundtrip() {
        val recipients = listOf(
            Recipient("device:diary-device-v1", device.public, OAEP_DEVICE),
            Recipient("recovery:abcd", recovery.public, OAEP_SHA256),
        )
        val key = EntryKey.new(recipients)
        val bytes = sealed(key, ROLE_META, frames(1)).toByteArray()

        val deviceInput = ByteArrayInputStream(bytes)
        val deviceKey = EntryKey.open(readHeader(deviceInput), device.private, "device:", OAEP_DEVICE)
        assertEquals("frame-0-payload", String(FrameReader(deviceInput, deviceKey, ROLE_META).next()))

        val recoveryInput = ByteArrayInputStream(bytes)
        val recoveryKey = EntryKey.open(readHeader(recoveryInput), recovery.private, "recovery:", OAEP_SHA256)
        assertEquals("frame-0-payload", String(FrameReader(recoveryInput, recoveryKey, ROLE_META).next()))

        try {
            EntryKey.open(readHeader(ByteArrayInputStream(bytes)), device.private, "device:", OAEP_SHA256)
            assertFalse("expected the wrong OAEP spec to fail to unwrap", true)
        } catch (e: KeyUnavailable) {
            // expected
        }
    }

    @Test(expected = IllegalStateException::class)
    fun opened_key_cannot_write() {
        val key = EntryKey.new(recipients())
        val bytes = sealed(key, ROLE_META, frames(1)).toByteArray()
        val header = readHeader(ByteArrayInputStream(bytes))
        val opened = EntryKey.open(header, device.private, "device:")

        FrameWriter(ByteArrayOutputStream(), opened, ROLE_META).write("x".toByteArray())
    }

    @Test
    fun resumed_key_continues_from_its_index() {
        val key = EntryKey.new(recipients())
        val first = sealed(key, ROLE_AUDIO, frames(3))
        val (secret, prefix) = key.resumeMaterial()
        val header = key.header()

        val resumed = EntryKey.resumed(secret, prefix, header, nextIndex = 3)
        val writer = FrameWriter(first, resumed, ROLE_AUDIO, startIndex = 3)
        writer.write("frame-3-payload".toByteArray())
        writer.write("frame-4-payload".toByteArray())
        assertEquals(5L, writer.frames)

        val input = ByteArrayInputStream(first.toByteArray())
        val opened = EntryKey.open(readHeader(input), device.private, "device:")
        assertEquals(frames(5).map { String(it) }, FrameReader(input, opened, ROLE_AUDIO).asSequence().map { String(it) }.toList())
    }

    @Test
    fun writable_keys_refuse_an_index_they_already_used() {
        val key = EntryKey.new(recipients())
        FrameWriter(ByteArrayOutputStream(), key, ROLE_AUDIO).write("a".toByteArray())
        try {
            FrameWriter(ByteArrayOutputStream(), key, ROLE_AUDIO).write("b".toByteArray())
            assertFalse("index 0 sealed twice", true)
        } catch (e: IllegalStateException) {
            // expected
        }

        val (secret, prefix) = key.resumeMaterial()
        val resumed = EntryKey.resumed(secret, prefix, key.header(), nextIndex = 5)
        try {
            FrameWriter(ByteArrayOutputStream(), resumed, ROLE_AUDIO, startIndex = 4).write("c".toByteArray())
            assertFalse("a resumed key wrote below its start", true)
        } catch (e: IllegalStateException) {
            // expected
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun resumed_key_must_match_the_files_nonce_prefix() {
        val key = EntryKey.new(recipients())
        val other = EntryKey.new(recipients())
        val (secret, prefix) = key.resumeMaterial()
        EntryKey.resumed(secret, prefix, other.header(), nextIndex = 0)
    }

    @Test
    fun count_frames_stops_at_the_last_whole_frame() {
        val key = EntryKey.new(recipients())
        val bytes = sealed(key, ROLE_AUDIO, frames(3)).toByteArray() + byteArrayOf(0, 0, 0, 40, 1, 2, 3)
        val file = java.io.File.createTempFile("pdy", ".pdy").apply { deleteOnExit(); writeBytes(bytes) }
        java.nio.channels.FileChannel.open(file.toPath()).use { ch ->
            val headerLength = key.header().size
            val end = wholeFramesEnd(ch, headerLength)
            assertEquals(bytes.size - 7L, end)
            assertEquals(3L, countFrames(ch, headerLength, end))
        }
    }
}
