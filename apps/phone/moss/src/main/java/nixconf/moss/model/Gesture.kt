package nixconf.moss.model

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** A touch point in px. */
@kotlinx.serialization.Serializable
data class Pt(val x: Float, val y: Float)

/** One recorded sample of a gesture. */
data class Template(val name: String, val points: List<Pt>)

data class Match(val name: String, val score: Float)

const val RESAMPLE = 64

/** Strokes shorter than this (dp) are taps, not gestures. */
const val MIN_STROKE_DP = 48f

/** Lowest score (0..1, 1 = identical) that counts as a match; tuned on the phone. */
const val MATCH_THRESHOLD = 0.80f

private fun pathLength(p: List<Pt>) = p.zipWithNext().sumOf { (a, b) -> hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()) }

fun isStroke(stroke: List<Pt>, density: Float): Boolean = stroke.size >= 2 && pathLength(stroke) >= MIN_STROKE_DP * density

private fun resample(points: List<Pt>, n: Int): List<Pt> {
    val interval = pathLength(points) / (n - 1)
    if (interval == 0.0) return List(n) { points.first() }
    val src = points.toMutableList()
    val out = arrayListOf(src.first())
    var acc = 0.0
    var i = 1
    while (i < src.size) {
        val a = src[i - 1]
        val b = src[i]
        val d = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
        if (acc + d >= interval && d > 0) {
            val t = ((interval - acc) / d).toFloat()
            val q = Pt(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y))
            out.add(q)
            src.add(i, q)
            acc = 0.0
        } else {
            acc += d
        }
        i++
    }
    while (out.size < n) out.add(src.last())
    return out.take(n)
}

/**
 * Resampled to [RESAMPLE] points, scaled uniformly so the longer side is 1 (a thin "I" keeps
 * its shape), centred on the centroid. No rotation: N and Z, or a stroke drawn the other way
 * round, are different gestures.
 */
fun normalise(stroke: List<Pt>): List<Pt> {
    val r = resample(stroke, RESAMPLE)
    val w = r.maxOf { it.x } - r.minOf { it.x }
    val h = r.maxOf { it.y } - r.minOf { it.y }
    val s = max(max(w, h), 1e-6f)
    val cx = r.sumOf { it.x.toDouble() }.toFloat() / r.size
    val cy = r.sumOf { it.y.toDouble() }.toFloat() / r.size
    return r.map { Pt((it.x - cx) / s, (it.y - cy) / s) }
}

private fun distance(a: List<Pt>, b: List<Pt>): Float =
    a.indices.sumOf { hypot((a[it].x - b[it].x).toDouble(), (a[it].y - b[it].y).toDouble()) }.toFloat() / a.size

/** Template matching on ordered, normalised strokes ($1-style, without rotation). */
class Recognizer(templates: List<Template>) {
    private val normalised = templates.filter { it.points.size >= 2 }.map { it.name to normalise(it.points) }
    private val halfDiagonal = 0.5f * sqrt(2f)

    fun recognise(stroke: List<Pt>, density: Float): Match? {
        if (!isStroke(stroke, density) || normalised.isEmpty()) return null
        val c = normalise(stroke)
        val (name, d) = normalised.map { (n, t) -> n to distance(c, t) }.minBy { it.second }
        val score = 1f - d / halfDiagonal
        return if (score >= MATCH_THRESHOLD) Match(name, score) else null
    }
}

/**
 * How visible drawing a gesture is. [HIDDEN] (default): nothing on screen, a haptic tick when
 * it matches. [FAINT]: a thin hairline trail. [INK]: the teal trail and the matched name.
 */
enum class GestureFeedback(val drawsTrail: Boolean, val showsName: Boolean, val label: String) {
    HIDDEN(false, false, "Invisible (a tick when it matches)"),
    FAINT(true, false, "Faint trail"),
    INK(true, true, "Ink trail and name"),
    ;

    companion object {
        fun parse(stored: String?): GestureFeedback = entries.firstOrNull { it.name == stored } ?: HIDDEN
    }
}
