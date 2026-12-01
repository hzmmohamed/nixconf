package nixconf.grove

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Locale

// Photo preparation: decode, orient, scale to <= 3000 px, re-encode as JPEG.
// Re-encoding through Bitmap.compress drops all EXIF (location included). Photo bytes stay
// in memory; nothing is written to a file or cache dir. The result must fit one PDY1 frame.

private const val MAX_EDGE = 3000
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

/** Picked photo: EXIF time read first, then ImageDecoder (applies EXIF orientation). */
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
    }
    try {
        return finish(bitmap, takenAt)
    } finally {
        bitmap.recycle()
    }
}

/**
 * Camera capture: [jpeg] is the ImageProxy's first-plane bytes and [rotationDegrees] its
 * imageInfo.rotationDegrees. (Takes bytes rather than an ImageProxy: CameraX isn't a dependency yet.)
 */
fun prepareFromCapture(jpeg: ByteArray, rotationDegrees: Int): Prepared? {
    val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
    val oriented = if (rotationDegrees % 360 == 0) decoded else {
        val m = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
    }
    try {
        return finish(oriented, System.currentTimeMillis())
    } finally {
        if (oriented !== decoded) oriented.recycle()
        decoded.recycle()
    }
}
