package nixconf.moss.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import nixconf.core.ui.GroveTheme
import nixconf.moss.model.Background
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
