package nixconf.moss.model

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt

/** A straight vertical stroke on home (design/moss-drawer): up opens the drawer, down the shade. */
enum class Swipe { UP, DOWN }

/** Vertical travel (dp) a stroke needs to count as a swipe. */
const val SWIPE_MIN_DP = 56f

/**
 * A swipe when the stroke is mostly vertical (|dy| ≥ 2.5 |dx|) and nearly straight (path at most
 * 1.25× the distance between its ends): a drawn letter turns, a swipe doesn't. Anything else is a
 * shape for the recogniser.
 */
fun swipeOf(stroke: List<Pt>, density: Float): Swipe? {
    if (stroke.size < 2) return null
    val a = stroke.first()
    val b = stroke.last()
    val dx = b.x - a.x
    val dy = b.y - a.y
    if (abs(dy) < SWIPE_MIN_DP * density || abs(dy) < 2.5f * abs(dx)) return null
    val path = stroke.zipWithNext().sumOf { (p, q) -> hypot((q.x - p.x).toDouble(), (q.y - p.y).toDouble()) }
    if (path > 1.25 * hypot(dx.toDouble(), dy.toDouble())) return null
    return if (dy < 0) Swipe.UP else Swipe.DOWN
}

/**
 * While a stroke may still become an upward swipe: how far the drawer follows it (0..1), the
 * drawer opening fully over [openPx] of travel. 0 once the stroke turns or goes down, so a shape
 * that starts upward only peeks the drawer and drops it again.
 */
fun drawerPeek(stroke: List<Pt>, openPx: Float): Float {
    if (stroke.size < 2 || openPx <= 0f) return 0f
    val a = stroke.first()
    val b = stroke.last()
    val dx = b.x - a.x
    val dy = b.y - a.y
    if (dy >= 0 || abs(dy) < 2.5f * abs(dx)) return 0f
    val path = stroke.zipWithNext().sumOf { (p, q) -> hypot((q.x - p.x).toDouble(), (q.y - p.y).toDouble()) }
    if (path > 1.25 * hypot(dx.toDouble(), dy.toDouble()) + 1.0) return 0f
    return (-dy / openPx).coerceIn(0f, 1f)
}

// ---- brightness (decision 12A) ----

/** Two fingers travelling this share of the screen's height sweep the whole range. */
const val BRIGHTNESS_SWEEP = 0.6f

/**
 * An upward flick faster than this (dp/s) goes straight to max. An ordinary two-finger slide
 * runs at 2000–3500 dp/s, so only a deliberate flick passes.
 */
const val BRIGHTNESS_FLICK_DP_S = 5000f

/** The level (0..1) after two fingers moved [dyPx] (negative is up) from a slide that began at [start]. */
fun brightnessAfter(start: Float, dyPx: Float, heightPx: Float): Float {
    if (heightPx <= 0f) return start
    return (start - dyPx / (heightPx * BRIGHTNESS_SWEEP)).coerceIn(0f, 1f)
}

/**
 * The level as a perceived fraction ↔ the system's raw setting (1..max). Eyes see brightness
 * roughly as a square root of light, so the curve is quadratic: half way up the rail is a quarter
 * of the panel's output, as Android's own slider feels.
 */
fun levelToRaw(level: Float, max: Int): Int = (level.coerceIn(0f, 1f).pow(2) * max).roundToInt().coerceIn(1, max)

fun rawToLevel(raw: Int, max: Int): Float = if (max <= 0) 0f else (raw.toFloat() / max).coerceIn(0f, 1f).pow(0.5f)

/** The word the plate shows while sliding. */
fun brightnessLabel(level: Float): String = when {
    level >= 0.995f -> "Brightness max"
    else -> "Brightness ${(level * 100).roundToInt()}%"
}
