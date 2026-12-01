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

    private fun jpeg(size: Int) = ByteArray(size).also {
        it[0] = 0xFF.toByte()
        it[1] = 0xD8.toByte()
        it[2] = 0xFF.toByte()
    }

    @Test
    fun encodeUnderCap_steps_quality_down() {
        val calls = mutableListOf<Int>()
        val ok = jpeg(5)
        val r = encodeUnderCap({ q ->
            calls += q
            if (q == 85) jpeg(20) else ok
        }, cap = 10)
        assertEquals(listOf(85, 75), calls)
        assertArrayEquals(ok, r)
        val all = mutableListOf<Int>()
        assertNull(encodeUnderCap({ q -> all += q; jpeg(20) }, cap = 10))
        assertEquals(listOf(85, 75, 65), all)
    }

    @Test
    fun encodeUnderCap_skips_failed_or_non_jpeg_encodes() {
        // Bitmap.compress returning false (null here), empty output or not a JPEG: never accepted.
        val calls = mutableListOf<Int>()
        val ok = jpeg(5)
        val r = encodeUnderCap({ q ->
            calls += q
            when (q) {
                85 -> null
                75 -> ByteArray(0)
                else -> ok
            }
        }, cap = 10)
        assertEquals(listOf(85, 75, 65), calls)
        assertArrayEquals(ok, r)
        assertNull(encodeUnderCap({ byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47) }, cap = 10))
        assertNull(encodeUnderCap({ ByteArray(0) }, cap = 10))
        assertNull(encodeUnderCap({ null }, cap = 10))
    }

    @Test
    fun isJpeg_checks_magic() {
        assertTrue(isJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
        assertFalse(isJpeg(byteArrayOf(0x89.toByte(), 0x50, 0x4E)))
        assertFalse(isJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
    }

    @Test
    fun sampleSize_never_decodes_below_the_target() {
        // The largest power of two that keeps the long edge at or above 3000 px.
        assertEquals(1, sampleSize(4000, 3000))
        assertEquals(2, sampleSize(8160, 6120)) // 50 MP: decoded at 4080 x 3060
        assertEquals(2, sampleSize(6120, 8160))
        assertEquals(4, sampleSize(12000, 9000))
        assertEquals(1, sampleSize(1000, 800))
        assertEquals(1, sampleSize(5999, 100))
        assertEquals(2, sampleSize(6000, 100))
        assertEquals(1, sampleSize(0, 0))
        assertEquals(4, sampleSize(1300, 1000, maxEdge = 320))
    }
}
