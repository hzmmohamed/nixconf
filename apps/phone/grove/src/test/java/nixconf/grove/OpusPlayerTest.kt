package nixconf.phone.diary

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** [opusDecoderCsd] is pure (no MediaCodec); the decoder itself (OpusPlayer) needs a device. */
class OpusPlayerTest {
    // A minimal 19-byte OpusHead (RFC 7845): magic, version 1, 1 channel, pre-skip (LE u16),
    // input sample rate (LE u32, unused by opusDecoderCsd), output gain, channel mapping 0.
    private fun opusHead(preSkip: Int, channels: Int = 1): ByteArray {
        val head = ByteArray(19)
        "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(head, 0)
        head[8] = 1
        head[9] = channels.toByte()
        head[10] = (preSkip and 0xFF).toByte()
        head[11] = ((preSkip ushr 8) and 0xFF).toByte()
        return head
    }

    @Test
    fun known_preskip_converts_to_nanoseconds() {
        val head = opusHead(preSkip = 312)
        val (csd0, csd1, csd2) = opusDecoderCsd(head)
        assertArrayEquals(head, csd0)
        assertEquals(6_500_000L, leLong(csd1))
        assertEquals(80_000_000L, leLong(csd2))
    }

    @Test
    fun zero_preskip() {
        val (_, csd1, _) = opusDecoderCsd(opusHead(preSkip = 0))
        assertEquals(0L, leLong(csd1))
    }

    private fun leLong(bytes: ByteArray): Long {
        var v = 0L
        for (i in 0 until 8) v = v or ((bytes[i].toLong() and 0xFF) shl (8 * i))
        return v
    }
}
