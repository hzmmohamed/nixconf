package nixconf.moss.data

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.net.Uri
import java.io.File
import java.time.LocalDate
import nixconf.core.R
import nixconf.moss.model.featuredUrl
import nixconf.moss.model.parseFeatured
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Pictures for home's background (decision 9A), kept as greyscale files and tinted into the
 * paper band at draw time (ui/Backdrop.kt): the picture of the day (Wikimedia featured, open
 * licences only, credited) and an own image from the photo picker. No permission but
 * SET_WALLPAPER (normal) for "match the system wallpaper".
 */
class Wallpapers(private val context: Context, private val http: OkHttpClient) {
    private val prefs = context.getSharedPreferences("moss-wallpaper", Context.MODE_PRIVATE)
    val dailyFile get() = File(context.filesDir, "wallpaper-daily.png")
    val ownFile get() = File(context.filesDir, "wallpaper-own.png")
    val dailyCredit: String? get() = prefs.getString("dailyCredit", null)
    val dailyPage: String? get() = prefs.getString("dailyPage", null)

    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Fetches today's picture: one attempt a day, success or not (the feed is ~200 KB; review
     * I5), keyed by the UTC date as the feed is, one fetch at a time. True when a new one was saved.
     */
    fun refreshDaily(force: Boolean = false): Boolean {
        val day = LocalDate.now(java.time.ZoneOffset.UTC)
        if (!force && prefs.getString("dailyTried", null) == day.toString()) return false
        if (!busy.compareAndSet(false, true)) return false
        try {
            prefs.edit().putString("dailyTried", day.toString()).apply()
            val body = fetch(featuredUrl(day))?.toString(Charsets.UTF_8) ?: return false
            val f = parseFeatured(body) ?: return false
            val bytes = fetch(f.url) ?: return false
            val bmp = decodeBounded(bytes) ?: return false
            saveGrey(bmp, dailyFile)
            prefs.edit().putString("dailyCredit", f.credit).putString("dailyPage", f.page).apply()
            return true
        } catch (e: Throwable) { // OutOfMemoryError included: never crash the home screen
            return false
        } finally {
            busy.set(false)
        }
    }

    private fun decodeBounded(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 2880 || bounds.outHeight / sample > 4000) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    fun importOwn(uri: Uri): Boolean = try {
        val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val k = minOf(1f, 1440f / info.size.width, 3200f / info.size.height)
            if (k < 1f) d.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt())
        }
        saveGrey(src, ownFile)
        true
    } catch (e: Throwable) {
        false
    }

    /** Sets the system wallpaper (seen in recents and transitions) to flat paper. */
    fun matchSystemWallpaper(): Boolean = try {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(context.getColor(R.color.paper_surface))
        // Home screen only: the lock screen keeps its own picture (review M4).
        WallpaperManager.getInstance(context).setBitmap(bmp, null, true, WallpaperManager.FLAG_SYSTEM)
        true
    } catch (e: Exception) {
        false
    }

    private fun fetch(url: String): ByteArray? = try {
        // Wikimedia asks API clients for a descriptive User-Agent; generic, nothing personal.
        val req = Request.Builder().url(url).header("User-Agent", "Moss-launcher/0.1 (personal Android launcher)").build()
        http.newCall(req).execute().use { if (it.isSuccessful) it.body?.bytes() else null }
    } catch (e: Exception) {
        null
    }

    private fun saveGrey(src: Bitmap, file: File) {
        val k = minOf(1f, 1440f / src.width, 3200f / src.height)
        val w = (src.width * k).toInt().coerceAtLeast(1)
        val h = (src.height * k).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }
        Canvas(out).drawBitmap(src, null, android.graphics.Rect(0, 0, w, h), paint)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        tmp.renameTo(file)
    }
}
