package nixconf.grove

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackTest {
    private fun packet(vararg bytes: Int) = ByteArray(bytes.size) { bytes[it].toByte() }

    // TOC: config << 3 | stereo << 2 | code.
    private fun toc(config: Int, code: Int = 0) = (config shl 3) or code

    @Test
    fun toc_frame_sizes() {
        assertEquals(960, OpusToc.samples(packet(toc(1)))) // SILK NB 20 ms
        assertEquals(2880, OpusToc.samples(packet(toc(11)))) // SILK WB 60 ms
        assertEquals(480, OpusToc.samples(packet(toc(12)))) // hybrid SWB 10 ms
        assertEquals(960, OpusToc.samples(packet(toc(15)))) // hybrid FB 20 ms
        assertEquals(120, OpusToc.samples(packet(toc(16)))) // CELT NB 2.5 ms
        assertEquals(960, OpusToc.samples(packet(toc(31)))) // CELT FB 20 ms
    }

    @Test
    fun toc_frame_counts() {
        assertEquals(1920, OpusToc.samples(packet(toc(9, code = 1), 0))) // two 20 ms frames, equal size
        assertEquals(1920, OpusToc.samples(packet(toc(9, code = 2), 0))) // two frames, different sizes
        assertEquals(3 * 960, OpusToc.samples(packet(toc(9, code = 3), 3))) // code 3: count in byte 1
        assertEquals(3 * 960, OpusToc.samples(packet(toc(9, code = 3), 0x80 or 0x40 or 3))) // VBR + padding flags ignored
        assertEquals(20_000L, OpusToc.durationUs(packet(toc(9))))
    }

    @Test
    fun toc_malformed_is_zero() {
        assertEquals(0, OpusToc.samples(ByteArray(0)))
        assertEquals(0, OpusToc.samples(packet(toc(9, code = 3)))) // code 3 without its count byte
    }

    @Test
    fun seek_phases_around_the_target() {
        val target = 1_000_000L // 1 s
        assertEquals(Seek.Phase.Skip, Seek.phase(endUs = 900_000, targetUs = target))
        assertEquals(Seek.Phase.Skip, Seek.phase(endUs = 920_000, targetUs = target)) // ends right at the pre-roll
        assertEquals(Seek.Phase.Preroll, Seek.phase(endUs = 940_000, targetUs = target))
        assertEquals(Seek.Phase.Preroll, Seek.phase(endUs = 1_000_000, targetUs = target)) // ends at the target
        assertEquals(Seek.Phase.Play, Seek.phase(endUs = 1_010_000, targetUs = target)) // holds the target
        assertEquals(Seek.Phase.Play, Seek.phase(endUs = 5_000_000, targetUs = target))
        // From the start: nothing to skip or pre-roll.
        assertEquals(Seek.Phase.Play, Seek.phase(endUs = 20_000, targetUs = 0))
    }

    @Test
    fun seek_pcm_offsets() {
        // 16 kHz mono 16-bit: 32 bytes per ms.
        assertEquals(32_000L, Seek.pcmByte(1000))
        assertNull(Seek.pcmFrom(frameStart = 0, size = 64_000, targetByte = 64_000)) // whole frame before
        assertEquals(0, Seek.pcmFrom(frameStart = 64_000, size = 64_000, targetByte = 32_000)) // frame after: all of it
        assertEquals(32_000, Seek.pcmFrom(frameStart = 0, size = 64_000, targetByte = 32_000))
        assertEquals(100, Seek.pcmFrom(frameStart = 0, size = 64_000, targetByte = 101)) // on a sample boundary
    }

    @Test
    fun clamp_and_skip() {
        assertEquals(0L, Seek.clamp(-5, 10_000))
        assertEquals(10_000L, Seek.clamp(12_000, 10_000))
        assertEquals(12_000L, Seek.clamp(12_000, 0)) // unknown length: only the start bounds it
        assertEquals(0L, Seek.skip(4_000, -Seek.SKIP_MS, 60_000))
        assertEquals(14_000L, Seek.skip(4_000, Seek.SKIP_MS, 60_000))
        assertEquals(60_000L, Seek.skip(55_000, Seek.SKIP_MS, 60_000))
    }

    @Test
    fun position_from_the_track() {
        assertEquals(30_000L, Seek.positionMs(startMs = 30_000, framesPlayed = 0, sampleRate = 48_000))
        assertEquals(31_500L, Seek.positionMs(startMs = 30_000, framesPlayed = 72_000, sampleRate = 48_000))
        assertEquals(1_000L, Seek.positionMs(startMs = 0, framesPlayed = 16_000, sampleRate = 16_000))
    }

    @Test
    fun speed_cycles() {
        assertEquals(1.5f, Speed.next(1f))
        assertEquals(2f, Speed.next(1.5f))
        assertEquals(1f, Speed.next(2f))
        assertEquals(1f, Speed.next(0.8f)) // unknown: back to normal
        assertEquals("1×", Speed.label(1f))
        assertEquals("1.5×", Speed.label(1.5f))
        assertEquals("2×", Speed.label(2f))
    }
}
