package nixconf.grove

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.view.Surface
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Locale

// Photo preparation: decode, orient, scale to <= 3000 px, re-encode as JPEG.
// Re-encoding through Bitmap.compress drops all EXIF (location included). Photo bytes stay
// in memory; nothing is written to a file or cache dir. The result must fit one PDY1 frame.

private const val MAX_EDGE = 3000

/** Long edge of a thumbnail: a 100 dp strip tile at 3x density. */
private const val THUMB_EDGE = 320
private val QUALITIES = intArrayOf(85, 75, 65)

class Prepared(
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    val takenAt: Long?,
)

/** Fit within [maxEdge] on the long edge, keeping aspect; never upscales. */
fun targetSize(width: Int, height: Int, maxEdge: Int = MAX_EDGE): Pair<Int, Int> {
    val longEdge = maxOf(width, height)
    if (longEdge <= maxEdge) return width to height
    val scale = maxEdge.toDouble() / longEdge
    return maxOf(1, Math.round(width * scale).toInt()) to maxOf(1, Math.round(height * scale).toInt())
}

/**
 * Tries quality 85, 75, 65; null if every encoding failed or exceeds [cap] bytes. A failed
 * encode ([encode] null: `Bitmap.compress` said false) or one that isn't a JPEG is skipped.
 */
fun encodeUnderCap(encode: (quality: Int) -> ByteArray?, cap: Int = MAX_FRAME_CT - 16): ByteArray? {
    for (q in QUALITIES) {
        val bytes = encode(q) ?: continue
        if (isJpeg(bytes) && bytes.size <= cap) return bytes
    }
    return null
}

fun isJpeg(bytes: ByteArray): Boolean =
    bytes.size >= 3 &&
        bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()

private fun compressed(bitmap: Bitmap): ByteArray? =
    encodeUnderCap(encode = { q ->
        val out = ByteArrayOutputStream()
        if (bitmap.compress(Bitmap.CompressFormat.JPEG, q, out)) out.toByteArray() else null
    })

private fun scaled(bitmap: Bitmap): Bitmap {
    val (w, h) = targetSize(bitmap.width, bitmap.height)
    if (w == bitmap.width && h == bitmap.height) return bitmap
    return Bitmap.createScaledBitmap(bitmap, w, h, true)
}

private fun finish(bitmap: Bitmap, takenAt: Long?): Prepared? {
    val out = scaled(bitmap)
    try {
        val jpeg = compressed(out) ?: return null
        return Prepared(jpeg, out.width, out.height, takenAt)
    } finally {
        if (out !== bitmap) out.recycle()
    }
}

private fun exifTakenAt(resolver: ContentResolver, uri: Uri): Long? = try {
    resolver.openInputStream(uri)?.use { s ->
        val raw = ExifInterface(s).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
        raw?.let { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(it)?.time }
    }
} catch (_: Exception) {
    null
}

/**
 * Picked photo: EXIF time read first, then ImageDecoder, which applies EXIF orientation.
 * The header's `info.size` is already the *oriented* size, and `setTargetSize` is read in that
 * same oriented space: since Android 10 the native decoder (frameworks/base
 * libs/hwui/hwui/ImageDecoder.cpp, `ImageDecoder::width()/height()` and `setTargetSize`) swaps
 * width and height when the EXIF origin turns the image a quarter. So a portrait photo stored
 * landscape-with-EXIF-90 reports portrait here and scales without distortion.
 */
fun prepareFromUri(resolver: ContentResolver, uri: Uri): Prepared? {
    val takenAt = exifTakenAt(resolver, uri)
    val bitmap = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val (w, h) = targetSize(info.size.width, info.size.height)
            decoder.setTargetSize(w, h)
        }
    } catch (_: Exception) {
        return null
    } catch (_: OutOfMemoryError) {
        return null
    }
    try {
        return finish(bitmap, takenAt)
    } catch (_: OutOfMemoryError) {
        return null
    } finally {
        bitmap.recycle()
    }
}

/**
 * The largest power-of-two `inSampleSize` that keeps the long edge at or above [maxEdge]:
 * decode only as many pixels as the stored photo needs (a 50 MP frame decodes at a quarter of
 * its pixels), never fewer, so the final scale is always down.
 */
fun sampleSize(width: Int, height: Int, maxEdge: Int = MAX_EDGE): Int {
    val longEdge = maxOf(width, height)
    var s = 1
    while (longEdge / (s * 2) >= maxEdge) s *= 2
    return s
}

/**
 * The ImageCapture target rotation for how the phone is held ([orientation]: an
 * OrientationEventListener's degrees). CameraScreen keeps its own layout still (so the tray
 * doesn't jump about), so the shot's rotation follows the hand, not the screen.
 */
fun captureRotation(orientation: Int): Int = when (Math.floorMod(orientation, 360)) {
    in 45 until 135 -> Surface.ROTATION_270
    in 135 until 225 -> Surface.ROTATION_180
    in 225 until 315 -> Surface.ROTATION_90
    else -> Surface.ROTATION_0
}

/**
 * Camera capture (ImageCapture's in-memory JPEG, never a file): reads the frame's bytes and
 * rotation, closes [image], then [prepareFromJpeg]. Call it off the main thread (the capture
 * callback's executor). Null if it isn't a JPEG or can't be kept (see [prepareFromJpeg]).
 */
fun prepareFromCapture(image: ImageProxy): Prepared? {
    val (jpeg, rotation) = image.use {
        if (it.format != ImageFormat.JPEG || it.planes.isEmpty()) return null
        val buffer = it.planes[0].buffer.duplicate().apply { rewind() }
        ByteArray(buffer.remaining()).also { bytes -> buffer.get(bytes) } to it.imageInfo.rotationDegrees
    }
    return prepareFromJpeg(jpeg, rotation)
}

/**
 * A capture's JPEG bytes as the camera wrote them, plus the [rotationDegrees] CameraX reports
 * (BitmapFactory ignores EXIF orientation, so the turn is applied once, here). Decodes
 * downsampled ([sampleSize]), then scales and turns in one step, so the only bitmaps alive are
 * the sampled decode and the final one (about 50 MB + 27 MB for a 50 MP sensor, not 200 MB
 * twice). Running out of memory is a photo that can't be kept (null), not a crash.
 */
fun prepareFromJpeg(jpeg: ByteArray, rotationDegrees: Int): Prepared? {
    val takenAt = System.currentTimeMillis()
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
    val decoded = try {
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: return null
    } catch (_: OutOfMemoryError) {
        return null
    }
    try {
        val (w, h) = targetSize(decoded.width, decoded.height)
        val turned = Math.floorMod(rotationDegrees, 360)
        val out = if (turned == 0 && w == decoded.width && h == decoded.height) {
            decoded
        } else {
            val m = Matrix().apply {
                postScale(w.toFloat() / decoded.width, h.toFloat() / decoded.height)
                postRotate(turned.toFloat())
            }
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
        }
        try {
            val bytes = compressed(out) ?: return null
            return Prepared(bytes, out.width, out.height, takenAt)
        } finally {
            if (out !== decoded) out.recycle()
        }
    } catch (_: OutOfMemoryError) {
        return null
    } finally {
        decoded.recycle()
    }
}

/**
 * A small preview of [jpeg] for the tray, the photo strip and the viewer's mini-map: decoded
 * with a power-of-two sample so its long edge is near [maxEdge] (never below it unless the
 * photo is smaller). In memory only. Null if it doesn't decode.
 */
fun thumbnail(jpeg: ByteArray, maxEdge: Int = THUMB_EDGE): Bitmap? = decodeSampled(jpeg, maxEdge)

/** [jpeg] decoded for the full-screen viewer (a stored photo is at most [MAX_EDGE] already). */
fun fullImage(jpeg: ByteArray): Bitmap? = decodeSampled(jpeg, MAX_EDGE)

private fun decodeSampled(jpeg: ByteArray, maxEdge: Int): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        null
    } else {
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxEdge) }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
    }
} catch (_: OutOfMemoryError) {
    null
}
