package nixconf.grove

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoPrepTest {
    @Test
    fun targetSize_scales_long_edge() {
        assertEquals(3000 to 2250, targetSize(4000, 3000))
        assertEquals(2250 to 3000, targetSize(3000, 4000))
        assertEquals(1000 to 800, targetSize(1000, 800))
    }

    @Test
    fun encodeUnderCap_steps_quality_down() {
        val calls = mutableListOf<Int>()
        val ok = ByteArray(5) { 7 }
        val r = encodeUnderCap({ q ->
            calls += q
            if (q == 85) ByteArray(20) else ok
        }, cap = 10)
        assertEquals(listOf(85, 75), calls)
        assertArrayEquals(ok, r)
        assertNull(encodeUnderCap({ ByteArray(20) }, cap = 10))
    }

    @Test
    fun isJpeg_checks_magic() {
        assertTrue(isJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
        assertFalse(isJpeg(byteArrayOf(0x89.toByte(), 0x50, 0x4E)))
        assertFalse(isJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
    }
}
