package nixconf.moss.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.LocalDate
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import nixconf.core.ui.GroveTheme
import nixconf.moss.model.Background
import nixconf.moss.model.DARK_CHROMA
import nixconf.moss.model.Ink
import nixconf.moss.model.LIGHT_CHROMA
import nixconf.moss.model.renderArt
import nixconf.moss.model.toneMatrix

/** The two paper tones a background may use (research §0): text keeps its contrast on both. */
@Composable
private fun band(): Pair<Color, Color> {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val cs = MaterialTheme.colorScheme
    return if (dark) cs.surfaceContainerLow to GroveTheme.colors.tint10 else cs.surfaceContainerLow to cs.surface
}

private fun Color.luminance() = 0.2126f * red + 0.7152f * green + 0.0722f * blue

private fun Color.rgb() = toArgb().let { intArrayOf((it shr 16) and 0xff, (it shr 8) and 0xff, it and 0xff) }

/**
 * Home's background (decision 9A): flat paper, or grain / contours drawn from the palette, or a
 * stored greyscale picture tinted into the band. Opaque: no scrim, no blur.
 */
@Composable
fun Backdrop(kind: Background, daily: File, own: File, version: Int, modifier: Modifier = Modifier) {
    val (lo, hi) = band()
    when (kind) {
        Background.PAPER -> Unit
        Background.GRAIN -> Grain(lo, hi, modifier)
        Background.CONTOURS -> Contours(GroveTheme.colors.hairlineSoft, modifier)
        Background.DUSK, Background.MIST, Background.FLOW, Background.RIDGES, Background.HALFTONE, Background.TERRACES,
        Background.SILT, Background.SILT_DYED, Background.ATTRACTOR, Background.AURA, Background.AFTERGLOW, Background.LICHEN,
        Background.SUMINAGASHI,
        -> Generated(kind, lo, hi, modifier)
        Background.DAILY, Background.OWN -> {
            val file = if (kind == Background.DAILY) daily else own
            // Decoded off the main thread (review I4); keyed so a new picture replaces the old.
            val img: ImageBitmap? by produceState<ImageBitmap?>(null, file, version) {
                value = withContext(Dispatchers.IO) {
                    try {
                        if (file.exists()) BitmapFactory.decodeFile(file.path)?.asImageBitmap() else null
                    } catch (e: Throwable) {
                        null
                    }
                }
            }
            img?.let { bitmap ->
                Image(
                    bitmap, contentDescription = null, modifier = modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                    colorFilter = ColorFilter.colorMatrix(ColorMatrix(toneMatrix(lo.rgb(), hi.rgb()))),
                )
            }
        }
    }
}

/**
 * A generative background (model/Generative.kt), rendered once per size, palette and day off the
 * main thread, then shown as one opaque bitmap. Marks go from the ground towards the other end
 * of the band: darker on light paper, lighter on dark.
 */
@Composable
private fun Generated(kind: Background, lo: Color, hi: Color, modifier: Modifier) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val c = GroveTheme.colors
    val ink = Ink(
        ground = (if (dark) lo else hi).toArgb(), mark = (if (dark) hi else lo).toArgb(),
        accent = c.accent.toArgb(), info = c.info.toArgb(), warning = c.warning.toArgb(), error = MaterialTheme.colorScheme.error.toArgb(),
        chroma = if (dark) DARK_CHROMA else LIGHT_CHROMA,
    )
    val day = LocalDate.now().toEpochDay() // read each composition: the art turns over with the date
    val density = LocalDensity.current.density
    BoxWithConstraints(modifier.fillMaxSize()) {
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val img: ImageBitmap? by produceState<ImageBitmap?>(null, kind, w, h, ink, day) {
            if (w <= 0 || h <= 0 || w == Constraints.Infinity || h == Constraints.Infinity) return@produceState
            value = withContext(Dispatchers.Default) {
                try {
                    // Capped at 1080 px wide: past that the grain is finer than anyone sees, and a piece
                    // holds up to seven float planes (about 10 MB each at 1080 × 2400).
                    val k = minOf(1f, 1080f / w)
                    val rw = (w * k).toInt().coerceAtLeast(1)
                    val rh = (h * k).toInt().coerceAtLeast(1)
                    val px = renderArt(kind, rw, rh, ink, day, density * k)
                    Bitmap.createBitmap(px, rw, rh, Bitmap.Config.ARGB_8888).asImageBitmap()
                } catch (e: Throwable) { // OutOfMemoryError included: flat paper rather than a crash
                    null
                }
            }
        }
        img?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

@Composable
private fun Grain(lo: Color, hi: Color, modifier: Modifier) {
    val dots = remember {
        val r = Random(7)
        List(9000) { Triple(r.nextFloat(), r.nextFloat(), r.nextFloat()) }
    }
    Canvas(modifier.fillMaxSize()) {
        drawRect(hi)
        val s = 1.dp.toPx()
        dots.forEach { (x, y, t) -> if (t < 0.55f) drawRect(lo, topLeft = androidx.compose.ui.geometry.Offset(x * size.width, y * size.height), size = androidx.compose.ui.geometry.Size(s, s)) }
    }
}

@Composable
private fun Contours(line: Color, modifier: Modifier) {
    Canvas(modifier.fillMaxSize()) {
        // Faint topographic rings around a point low on the right, wobbled by two sines.
        val cx = size.width * 0.78f
        val cy = size.height * 0.64f
        val stroke = Stroke(1.dp.toPx())
        for (ring in 1..22) {
            val base = ring * size.minDimension * 0.055f
            val p = Path()
            val steps = 120
            for (i in 0..steps) {
                val a = 2 * PI * i / steps
                val wob = 1f + 0.08f * sin(3 * a + ring * 0.4).toFloat() + 0.05f * cos(5 * a - ring * 0.3).toFloat()
                val x = cx + (base * wob * cos(a)).toFloat()
                val y = cy + (base * 1.25f * wob * sin(a)).toFloat()
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            drawPath(p, line, style = stroke)
        }
    }
}
