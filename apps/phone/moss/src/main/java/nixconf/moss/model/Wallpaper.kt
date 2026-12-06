package nixconf.moss.model

import java.time.LocalDate
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What home draws behind its text (design/moss decision 9A, docs/plans/2026-12-06-moss-wallpapers-research.md).
 * Everything is opaque and kept inside the paper's legibility band: no scrim.
 */
enum class Background(val label: String) {
    PAPER("Paper"),
    GRAIN("Grain"),
    CONTOURS("Contours"),
    DUSK("Dusk"),
    MIST("Mist"),
    FLOW("Flow"),
    RIDGES("Ridgelines"),
    HALFTONE("Halftone"),
    TERRACES("Terraces"),
    SILT("Silt"),
    SILT_DYED("Dyed silt"),
    ATTRACTOR("Attractor"),
    AURA("Aura"),
    AFTERGLOW("Afterglow"),
    LICHEN("Lichen"),
    SUMINAGASHI("Suminagashi"),
    DAILY("Picture of the day"),
    OWN("Own image"),
    ;

    companion object {
        fun parse(stored: String?): Background = entries.firstOrNull { it.name == stored } ?: PAPER
    }
}

/** Wikimedia's featured content of a day (the desktop's wallpaper extension reads the same feed). */
fun featuredUrl(day: LocalDate): String =
    String.format(Locale.ROOT, "https://api.wikimedia.org/feed/v1/wikipedia/en/featured/%04d/%02d/%02d", day.year, day.monthValue, day.dayOfMonth)

/** The day's picture, with the credit its licence asks for. */
data class Featured(val url: String, val credit: String, val page: String)

/** Public domain, CC0, CC BY and CC BY-SA only: anything non-commercial, no-derivatives or unknown is skipped. */
fun openLicence(code: String): Boolean {
    val c = code.lowercase(Locale.ROOT)
    if ("-nc" in c || "-nd" in c) return false
    return c == "cc0" || c == "pd" || c.startsWith("public") || c.startsWith("cc-by-") || c == "cc-by"
}

fun parseFeatured(body: String): Featured? {
    val root = try {
        Json.parseToJsonElement(body) as? JsonObject
    } catch (e: Exception) {
        null
    } ?: return null
    val img = root["image"] as? JsonObject ?: return null
    fun str(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.takeIf { it.isString }?.content
    val licence = img["license"] as? JsonObject
    val code = str(licence, "code") ?: return null
    if (!openLicence(code)) return null
    val url = str(img["thumbnail"] as? JsonObject, "source")?.let(::sharper) ?: str(img["image"] as? JsonObject, "source") ?: return null
    val artist = str(img["artist"] as? JsonObject, "text")?.trim()?.takeIf { it.isNotEmpty() } ?: "Unknown author"
    val type = str(licence, "type") ?: code
    return Featured(url, "$artist · $type · Wikimedia Commons", str(img, "file_page") ?: url)
}

/**
 * A 4×5 colour matrix (android ColorMatrix order) that prints a greyscale image between two
 * paper tones: out = lo + grey/255 · (hi − lo) per channel, alpha kept. Resolved at draw time,
 * so one stored image follows light and dark.
 */
fun toneMatrix(lo: IntArray, hi: IntArray): FloatArray {
    val k = FloatArray(3) { (hi[it] - lo[it]) / 255f }
    return floatArrayOf(
        k[0], 0f, 0f, 0f, lo[0].toFloat(),
        k[1], 0f, 0f, 0f, lo[1].toFloat(),
        k[2], 0f, 0f, 0f, lo[2].toFloat(),
        0f, 0f, 0f, 1f, 0f,
    )
}

/** A Commons thumbnail URL asked at 1440 px wide (the feed's is ~640 px: blurry on a phone). */
fun sharper(url: String): String = Regex("""/\d+px-([^/]+)$""").replace(url) { "/1440px-" + it.groupValues[1] }
