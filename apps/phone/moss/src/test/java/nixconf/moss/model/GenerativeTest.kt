package nixconf.moss.model

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GenerativeTest {
    // The paper palettes (core/src/main/res/values{,-night}/palette.xml): ground, mark, accent, info, warning, error.
    private val light = Ink(0xffeff1f5.toInt(), 0xffe6e9ef.toInt(), 0xff297816.toInt(), 0xff135cea.toInt(), 0xffaf4816.toInt(), 0xffce0436.toInt())
    private val dark = Ink(0xff181825.toInt(), 0xff303042.toInt(), 0xffa6e3a1.toInt(), 0xff89b4fa.toInt(), 0xfffab387.toInt(), 0xfff38ba8.toInt(), DARK_CHROMA)
    private val arts = Background.entries.filter { it.generative }

    private fun y(c: Int) = lum(lin(c))

    @Test
    fun thirteenArts() = assertEquals(13, arts.size)

    @Test
    fun everyPixelStaysInTheLegibilityBand() {
        // Research §0: text contrast holds only if every pixel's luminance stays between the band's
        // two paper tones. Hue is added at constant luminance; 1 % contrast covers 8-bit rounding.
        for (ink in listOf(light, dark)) {
            val lo = minOf(y(ink.ground), y(ink.mark))
            val hi = maxOf(y(ink.ground), y(ink.mark))
            for (art in arts) {
                val px = renderArt(art, 180, 400, ink, day = 20793, unit = 0.5f)
                assertEquals(180 * 400, px.size)
                val worstDark = px.minOf { y(it) }
                val worstLight = px.maxOf { y(it) }
                assertTrue("$art too dark: $worstDark < $lo", (lo + 0.05f) / (worstDark + 0.05f) <= 1.01f)
                assertTrue("$art too light: $worstLight > $hi", (worstLight + 0.05f) / (hi + 0.05f) <= 1.01f)
                assertTrue("$art opaque", px.all { (it ushr 24) == 0xff })
            }
        }
    }

    @Test
    fun sameSeedSamePicture() {
        for (art in arts) {
            val a = renderArt(art, 90, 200, light, day = 20793, unit = 0.5f)
            val b = renderArt(art, 90, 200, light, day = 20793, unit = 0.5f)
            val c = renderArt(art, 90, 200, light, day = 20794, unit = 0.5f)
            assertTrue("$art deterministic", a.contentEquals(b))
            assertFalse("$art changes from one day to the next", a.contentEquals(c))
        }
    }

    @Test
    fun lichenKeepsYesterday() {
        // Lichen grows: everything inked on the 6th is still inked on the 7th, on the same rock.
        val w = 120
        val h = 260
        val flat = light.copy(chroma = 0f)
        val bare = renderArt(Background.LICHEN, w, h, flat, day = 20788, unit = 0.5f) // 1 Dec: nearly bare rock
        val later = renderArt(Background.LICHEN, w, h, flat, day = 20798, unit = 0.5f) // 11 Dec
        val inked = { px: IntArray -> px.count { y(it) < y(light.ground) - 0.01f } }
        assertTrue("grows over the month", inked(later) > inked(bare))
    }

    /** Not a check: MOSS_RENDER_DIR=/some/dir writes full-size PNGs of every art, light and dark, to look at. */
    @Test
    fun renderPreviews() {
        val dir = System.getenv("MOSS_RENDER_DIR")?.let(::File) ?: return
        dir.mkdirs()
        for ((name, ink) in listOf("light" to light, "dark" to dark)) for (art in arts) {
            val w = 1080
            val h = 2400
            val t0 = System.nanoTime()
            val px = renderArt(art, w, h, ink, day = 20793, unit = 2.75f)
            println("render $art $name: ${(System.nanoTime() - t0) / 1_000_000} ms")
            File(dir, "${art.name.lowercase()}-$name.png").writeBytes(png(px, w, h))
        }
    }

    /** A minimal RGB PNG (no java.awt on the unit-test classpath). */
    private fun png(px: IntArray, w: Int, h: Int): ByteArray {
        val raw = java.io.ByteArrayOutputStream()
        for (y in 0 until h) {
            raw.write(0)
            for (x in 0 until w) {
                val c = px[y * w + x]
                raw.write((c shr 16) and 0xff); raw.write((c shr 8) and 0xff); raw.write(c and 0xff)
            }
        }
        val out = java.io.ByteArrayOutputStream()
        val data = java.io.DataOutputStream(out)
        fun chunk(type: String, body: ByteArray) {
            data.writeInt(body.size)
            val tb = type.toByteArray(Charsets.US_ASCII) + body
            data.write(tb)
            data.writeInt(java.util.zip.CRC32().apply { update(tb) }.value.toInt())
        }
        data.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
        val ihdr = java.io.ByteArrayOutputStream().also { java.io.DataOutputStream(it).apply { writeInt(w); writeInt(h); write(byteArrayOf(8, 2, 0, 0, 0)) } }
        chunk("IHDR", ihdr.toByteArray())
        val z = java.io.ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(z).use { it.write(raw.toByteArray()) }
        chunk("IDAT", z.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
}
