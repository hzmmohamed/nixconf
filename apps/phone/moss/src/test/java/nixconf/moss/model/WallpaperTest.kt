package nixconf.moss.model

import java.time.LocalDate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WallpaperTest {
    private fun feed(code: String, type: String = code) = """
        {"image": {"title": "File:Heron.jpg",
          "thumbnail": {"source": "https://upload.wikimedia.org/heron-1280.jpg", "width": 1280, "height": 853},
          "image": {"source": "https://upload.wikimedia.org/heron.jpg"},
          "license": {"type": "$type", "code": "$code"},
          "artist": {"text": "Ohara Koson"},
          "file_page": "https://commons.wikimedia.org/wiki/File:Heron.jpg"}}
    """.trimIndent()

    @Test
    fun featuredUrlForTheDay() {
        assertEquals("https://api.wikimedia.org/feed/v1/wikipedia/en/featured/2026/12/06", featuredUrl(LocalDate.of(2026, 12, 6)))
    }

    @Test
    fun openLicencesAccepted() {
        val f = parseFeatured(feed("cc-by-sa-4.0", "CC BY-SA 4.0"))!!
        assertEquals("https://upload.wikimedia.org/heron-1280.jpg", f.url) // not a Commons thumb path: unchanged
        assertEquals("Ohara Koson · CC BY-SA 4.0 · Wikimedia Commons", f.credit)
        assertEquals("https://commons.wikimedia.org/wiki/File:Heron.jpg", f.page)
        listOf("cc0", "pd", "cc-by-4.0", "cc-by-2.0").forEach { assertEquals(it, true, parseFeatured(feed(it)) != null) }
    }

    @Test
    fun otherLicencesRefused() {
        assertNull(parseFeatured(feed("fair-use")))
        assertNull(parseFeatured(feed("cc-by-nc-4.0")))
        assertNull(parseFeatured(feed("cc-by-nd-4.0")))
        assertNull(parseFeatured("{}"))
    }

    @Test
    fun toneMatrixMapsGreyIntoTheBand() {
        // lo = (10, 20, 30), hi = (110, 120, 130): grey g → lo + g/255 · (hi − lo)
        val m = toneMatrix(intArrayOf(10, 20, 30), intArrayOf(110, 120, 130))
        val k = 100f / 255f
        assertArrayEquals(
            floatArrayOf(k, 0f, 0f, 0f, 10f, k, 0f, 0f, 0f, 20f, k, 0f, 0f, 0f, 30f, 0f, 0f, 0f, 1f, 0f),
            m, 1e-5f,
        )
    }

    @Test
    fun backgroundParse() {
        assertEquals(Background.PAPER, Background.parse(null))
        Background.entries.forEach { assertEquals(it, Background.parse(it.name)) }
    }

    @Test
    fun commonsThumbnailsAskedAt1440() {
        assertEquals(
            "https://upload.wikimedia.org/wikipedia/commons/thumb/a/ab/Heron.jpg/1440px-Heron.jpg",
            sharper("https://upload.wikimedia.org/wikipedia/commons/thumb/a/ab/Heron.jpg/640px-Heron.jpg"),
        )
        assertEquals("https://example.org/x.jpg", sharper("https://example.org/x.jpg"))
    }
}
