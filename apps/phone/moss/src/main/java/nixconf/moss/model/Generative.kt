package nixconf.moss.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import java.time.LocalDate

/**
 * Colours a generative background may use (research §0, §3): [ground] and [mark] bound the
 * legibility band, the other four only lend hue. Hue is added at constant WCAG luminance, so
 * every pixel's contrast against text stays inside the band whatever the art does.
 */
data class Ink(val ground: Int, val mark: Int, val accent: Int, val info: Int, val warning: Int, val error: Int, val chroma: Float = LIGHT_CHROMA)

/** How much hue, relative to the band's luminance: dark paper needs more to show any. */
const val LIGHT_CHROMA = 0.09f
const val DARK_CHROMA = 0.35f

/** The backgrounds drawn by [renderArt]: grain, gradients and line art inside the paper band. */
val Background.generative: Boolean
    get() = this in GENERATIVE

private val GENERATIVE = setOf(
    Background.DUSK, Background.MIST, Background.FLOW, Background.RIDGES, Background.HALFTONE, Background.TERRACES,
    Background.SILT, Background.SILT_DYED, Background.ATTRACTOR, Background.AURA, Background.AFTERGLOW, Background.LICHEN,
    Background.SUMINAGASHI,
)

/**
 * Renders one generative background as ARGB pixels, row-major. Pure and deterministic: the same
 * [day] (days since 1970-01-01) draws the same picture, so each changes once a day; Lichen reads
 * the date itself. [unit] is pixels per dp, for line widths and dot spacing.
 */
fun renderArt(kind: Background, w: Int, h: Int, ink: Ink, day: Long, unit: Float = 2.75f): IntArray {
    require(w > 0 && h > 0)
    val c = Canvas(w, h, unit, day * 31 + kind.ordinal)
    val hues = when (kind) {
        Background.DUSK -> c.dusk().toList()
        Background.MIST -> c.mist().toList()
        Background.FLOW -> c.flow().toList()
        Background.RIDGES -> c.ridges().toList()
        Background.HALFTONE -> c.halftone().toList()
        Background.TERRACES -> c.terraces().toList()
        Background.SILT -> c.silt(dyed = false)
        Background.SILT_DYED -> c.silt(dyed = true)
        Background.ATTRACTOR -> c.attractor()
        Background.AURA -> c.aura()
        Background.AFTERGLOW -> c.afterglow()
        Background.LICHEN -> c.lichen(day, kind.ordinal.toLong())
        Background.SUMINAGASHI -> c.suminagashi()
        else -> listOf(Hue.INFO) // not generative: flat ground
    }
    return c.paint(ink, hues.map { pick(ink, it) })
}

private enum class Hue { ACCENT, INFO, WARNING, ERROR }

private fun pick(ink: Ink, h: Hue) = when (h) {
    Hue.ACCENT -> ink.accent
    Hue.INFO -> ink.info
    Hue.WARNING -> ink.warning
    Hue.ERROR -> ink.error
}

/**
 * Per pixel: t in 0..1 (ground → mark) and up to four hue weights in 0..1 (a, b, then two made on
 * demand). Arts write these; [paint] turns them into colours, with film grain on t and on hue.
 */
private class Canvas(val w: Int, val h: Int, val unit: Float, seed: Long) {
    val t = FloatArray(w * h)
    val a = FloatArray(w * h)
    val b = FloatArray(w * h)
    var grain = 0.3f

    /** Grain on hue: the hue offset scaled by 1 ± this, per pixel. What makes a gradient look printed. */
    var cgrain = 0f

    /** This piece's saturation, times the theme's chroma. Safe at any value: [paint] shortens hue at the sRGB edge. */
    var sat = 1f
    private var c2: FloatArray? = null
    private var c3: FloatArray? = null

    /** Hue plane k (0 = a, 1 = b, 2 and 3 allocated on first use: a plane is 4 bytes a pixel). */
    fun plane(k: Int): FloatArray = when (k) {
        0 -> a
        1 -> b
        2 -> c2 ?: FloatArray(w * h).also { c2 = it }
        else -> c3 ?: FloatArray(w * h).also { c3 = it }
    }
    val rnd = Random(seed)
    val noise = Noise(seed)

    /** Shorter side: arts work in units of it, so a composition keeps its scale on any phone. */
    val m = min(w, h).toFloat()
    val tall = h / m

    /** A smooth field sampled every few pixels and bilinearly filled in (fields are cheap that way). */
    fun field(step: Int = 4, f: (Float, Float) -> Float): FloatArray {
        val cw = w / step + 2
        val ch = h / step + 2
        val coarse = FloatArray(cw * ch)
        for (j in 0 until ch) for (i in 0 until cw) coarse[j * cw + i] = f(i * step / m, j * step / m)
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val fy = y.toFloat() / step
            val j = fy.toInt()
            val ty = fy - j
            for (x in 0 until w) {
                val fx = x.toFloat() / step
                val i = fx.toInt()
                val tx = fx - i
                val p = j * cw + i
                val top = coarse[p] + (coarse[p + 1] - coarse[p]) * tx
                val bot = coarse[p + cw] + (coarse[p + cw + 1] - coarse[p + cw]) * tx
                out[y * w + x] = top + (bot - top) * ty
            }
        }
        return out
    }

    /** A dusk sky: one diagonal gradient, cool at the top, warm at the bottom, heavy grain. */
    fun dusk(): Pair<Hue, Hue> {
        val ox = rnd.nextFloat() * 50
        val s = field { u, v -> 0.3f * u + 0.7f * v / tall + 0.14f * noise.fbm(u * 1.1f + ox, v * 1.1f, 3) }
        for (i in s.indices) {
            val k = s[i]
            t[i] = smooth(0.15f, 1.05f, k)
            a[i] = (1f - smooth(0f, 0.7f, k))
            b[i] = smooth(0.45f, 1f, k)
        }
        grain = 0.55f
        return Hue.INFO to Hue.WARNING
    }

    /** Domain-warped noise: drifting mist, two hues pooling where the warp folds. */
    fun mist(): Pair<Hue, Hue> {
        val o = rnd.nextFloat() * 100
        val f = 0.8f
        val k = 2.2f
        fun warp(u: Float, v: Float) = noise.fbm(u * f + o, v * f, 3)
        val q = field { u, v -> clamp01(warp(u, v) * 0.5f + 0.5f) }
        val n = field { u, v ->
            val qx = warp(u, v)
            val qy = noise.fbm(u * f + o + 5.2f, v * f + 1.3f, 3)
            val rx = noise.fbm(u * f + k * qx + 1.7f + o, v * f + k * qy + 9.2f, 3)
            val ry = noise.fbm(u * f + k * qx + 8.3f + o, v * f + k * qy + 2.8f, 3)
            noise.fbm(u * f + k * rx + o, v * f + k * ry, 3)
        }
        for (i in n.indices) {
            t[i] = smooth(-0.35f, 0.55f, n[i])
            a[i] = q[i] * q[i]
            b[i] = clamp01(t[i] - q[i]) * 1.4f
        }
        grain = 0.4f
        return Hue.INFO to Hue.ACCENT
    }

    /** A flow field: thousands of particles drifting along noise, their paths pooling into hairlines. */
    fun flow(): Pair<Hue, Hue> {
        val o = rnd.nextFloat() * 100
        val angle = field(6) { u, v -> noise.fbm(u * 1.4f + o, v * 1.4f, 3) * 2.4f * PI.toFloat() }
        val dens = FloatArray(w * h)
        val particles = (w * h) / 900
        val step = 0.9f * unit
        repeat(particles) {
            var x = rnd.nextFloat() * w
            var y = rnd.nextFloat() * h
            val life = 60 + rnd.nextInt(140)
            for (s in 0 until life) {
                val xi = x.toInt()
                val yi = y.toInt()
                if (xi < 0 || yi < 0 || xi >= w - 1 || yi >= h - 1) break
                val fx = x - xi
                val fy = y - yi
                val p = yi * w + xi
                dens[p] += (1 - fx) * (1 - fy)
                dens[p + 1] += fx * (1 - fy)
                dens[p + w] += (1 - fx) * fy
                dens[p + w + 1] += fx * fy
                val ang = angle[p]
                x += cos(ang) * step
                y += sin(ang) * step
            }
        }
        for (i in dens.indices) {
            val d = 1f - exp(-dens[i] * 0.9f)
            t[i] = d
            a[i] = d
            b[i] = 0.35f * (i / w).toFloat() / h
        }
        grain = 0.2f
        return Hue.ACCENT to Hue.WARNING
    }

    /** Stacked ridgelines under a low sun: each ridge hides the ones behind it. */
    fun ridges(): Pair<Hue, Hue> {
        val o = rnd.nextFloat() * 100
        val n = 30
        val y0 = 0.46f * h
        val y1 = 1.02f * h
        val amp = 0.16f * m
        val lw = 1.1f * unit
        // The sun, behind everything.
        val sx = (0.55f + 0.25f * rnd.nextFloat()) * w
        val sy = 0.33f * h
        val sr = 0.16f * m
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val sky = y.toFloat() / h
            b[i] = 0.5f * sky
            val d = hypot(x - sx, y - sy)
            val cov = clamp01(sr - d + 0.5f)
            if (cov > 0f) {
                t[i] = 0.3f * cov
                b[i] = max(b[i], cov)
            }
        }
        val ys = FloatArray(n)
        for (x in 0 until w) {
            val u = x / m
            for (r in 0 until n) {
                val base = y0 + (y1 - y0) * r / (n - 1)
                val env = 0.35f + 0.65f * sin(PI.toFloat() * (u * m / w)).pow(1.5f)
                val hgt = clamp01(noise.fbm(u * 2.2f + o, r * 0.23f, 4) * 0.6f + 0.5f)
                ys[r] = base - amp * env * hgt * hgt
            }
            for (r in 0 until n) {
                val depth = r.toFloat() / (n - 1)
                val line = 0.45f + 0.55f * depth
                val from = max(0, (ys[r] - lw).toInt())
                for (y in from until h) {
                    val i = y * w + x
                    val dy = y - ys[r]
                    if (dy > lw) {
                        // Under this ridge: its own fill hides everything behind it.
                        t[i] = 0.08f * depth
                        a[i] = 0.2f * depth
                        b[i] = 0f
                    } else {
                        val cov = clamp01(lw / 2 + 0.5f - abs(dy))
                        if (cov > 0f) {
                            t[i] = t[i] + (line - t[i]) * cov
                            a[i] = a[i] + (1f - a[i]) * cov
                        }
                    }
                }
            }
        }
        grain = 0.25f
        return Hue.INFO to Hue.WARNING
    }

    /** A rotated halftone screen whose dots swell along a slow noise gradient. */
    fun halftone(): Pair<Hue, Hue> {
        val o = rnd.nextFloat() * 100
        val f = field { u, v -> smooth(0.1f, 0.9f, 0.55f * v / tall + 0.25f * (1 - u) + 0.35f * noise.fbm(u * 1.2f + o, v * 1.2f, 3)) }
        val cell = 9f * unit
        val ang = (15f + 30f * rnd.nextFloat()) * PI.toFloat() / 180f
        val ca = cos(ang)
        val sa = sin(ang)
        for (y in 0 until h) for (x in 0 until w) {
            val qx = x * ca + y * sa
            val qy = -x * sa + y * ca
            val cx = (floor(qx / cell) + 0.5f) * cell
            val cy = (floor(qy / cell) + 0.5f) * cell
            // The dot's centre back in screen space, to read the field there.
            val px = (cx * ca - cy * sa).toInt().coerceIn(0, w - 1)
            val py = (cx * sa + cy * ca).toInt().coerceIn(0, h - 1)
            val fv = f[py * w + px]
            val r = 0.5f * cell * 0.95f * sqrt(fv)
            val d = hypot(qx - cx, qy - cy)
            val i = y * w + x
            val cov = clamp01(r - d + 0.5f)
            t[i] = cov
            a[i] = cov * fv
            b[i] = cov * (1 - fv)
        }
        grain = 0.15f
        return Hue.INFO to Hue.ACCENT
    }

    /** Terraced noise, like a risograph topo map: flat steps, a hairline at each step, hues alternating. */
    fun terraces(): Pair<Hue, Hue> {
        val o = rnd.nextFloat() * 100
        val levels = 7
        val n = field { u, v ->
            val wx = noise.fbm(u * 0.9f + o, v * 0.9f, 3)
            clamp01(noise.fbm(u * 1.1f + 1.8f * wx + o, v * 1.1f + 1.8f * wx, 4) * 0.75f + 0.5f)
        }
        val lvl = IntArray(w * h) { min(levels - 1, (n[it] * levels).toInt()) }
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val l = lvl[i]
            val edge = (x + 1 < w && lvl[i + 1] != l) || (y + 1 < h && lvl[i + w] != l)
            t[i] = if (edge) 1f else 0.62f * l / (levels - 1)
            a[i] = if (l % 2 == 1) 0.55f else 0f
            b[i] = if (l % 2 == 0) 0.15f + 0.45f * l / (levels - 1) else 0f
        }
        grain = 0.45f
        return Hue.ACCENT to Hue.WARNING
    }

    // ── Round 2 (docs/plans/2026-12-06-moss-generative-art-research.md §4, cuts 8A 8D 8B 13A 16A 6A 1A) ──

    /** Grains splatted bilinearly: a count, not a line. */
    fun splat(arr: FloatArray, x: Float, y: Float, v: Float) {
        val xi = floor(x).toInt()
        val yi = floor(y).toInt()
        if (xi < 0 || yi < 0 || xi >= w - 1 || yi >= h - 1) return
        val fx = x - xi
        val fy = y - yi
        val p = yi * w + xi
        arr[p] += (1 - fx) * (1 - fy) * v
        arr[p + 1] += fx * (1 - fy) * v
        arr[p + w] += (1 - fx) * fy * v
        arr[p + w + 1] += fx * fy * v
    }

    /** Screen-space gradient length of a field, for contour edges one pixel soft. */
    fun grad(f: FloatArray, x: Int, y: Int): Float {
        val i = y * w + x
        val gx = f[if (x + 1 < w) i + 1 else i] - f[if (x > 0) i - 1 else i]
        val gy = f[if (y + 1 < h) i + w else i] - f[if (y > 0) i - w else i]
        return hypot(gx, gy) * 0.5f + 1e-9f
    }

    /** Several smooth fields from one function (pixel coordinates), written straight into [into]. */
    fun fieldsInto(step: Int, into: Array<FloatArray>, f: (Float, Float, FloatArray) -> Unit) {
        val k = into.size
        val cw = w / step + 2
        val ch = h / step + 2
        val coarse = Array(k) { FloatArray(cw * ch) }
        val tmp = FloatArray(k)
        for (j in 0 until ch) for (i in 0 until cw) {
            f((i * step).toFloat(), (j * step).toFloat(), tmp)
            for (q in 0 until k) coarse[q][j * cw + i] = tmp[q]
        }
        for (q in 0 until k) {
            val cq = coarse[q]
            val out = into[q]
            for (y in 0 until h) {
                val fy = y.toFloat() / step
                val j = fy.toInt()
                val ty = fy - j
                for (x in 0 until w) {
                    val fx = x.toFloat() / step
                    val i = fx.toInt()
                    val tx = fx - i
                    val p = j * cw + i
                    val top = cq[p] + (cq[p + 1] - cq[p]) * tx
                    val bot = cq[p + cw] + (cq[p + cw + 1] - cq[p + cw]) * tx
                    out[y * w + x] = top + (bot - top) * ty
                }
            }
        }
    }

    private fun range(lo: Float, hi: Float) = lo + (hi - lo) * rnd.nextFloat()
    private fun gauss(): Float = (rnd.nextFloat() + rnd.nextFloat() + rnd.nextFloat() + rnd.nextFloat() - 2f) * 1.732f

    /**
     * 8A / 8D Silt, veils: splines drawn again and again as scattered grains, their wobble growing
     * along the line, so a strand starts as a thread and ends as smoke (after Hoff's sand splines).
     * Dyed: each strand has its own hue and takes on the next as it crosses the page.
     */
    fun silt(dyed: Boolean): List<Hue> {
        val dens = FloatArray(w * h)
        val pl = if (dyed) arrayOf(a, b, plane(2), plane(3)) else null
        if (dyed) {
            sat = 2.4f
            cgrain = 0.35f
        }
        val strands = 5
        val h0 = rnd.nextInt(4)
        val np = 9
        val px = FloatArray(np)
        val py = FloatArray(np)
        val off = FloatArray(np)
        val grains = max(1, (1.5f * w * unit).toInt())
        for (s in 0 until strands) {
            val base = (0.14f + 0.72f * (s + rnd.nextFloat()) / strands) * h
            for (i in 0 until np) {
                px[i] = lerp(-0.4f, 1.4f, i / (np - 1f)) * w
                py[i] = base + range(-0.07f, 0.07f) * m
                off[i] = 0f
            }
            val forward = rnd.nextBoolean()
            repeat(260) {
                for (i in 0 until np) {
                    val along = if (forward) i / (np - 1f) else 1 - i / (np - 1f)
                    off[i] += gauss() * 0.0034f * m * (0.02f + 5 * along * along * along)
                }
                repeat(grains) {
                    val u = rnd.nextFloat() * (np - 3)
                    val i = u.toInt()
                    val f = u - i
                    // Catmull–Rom through the middle points.
                    val y0 = py[i] + off[i]
                    val y1 = py[i + 1] + off[i + 1]
                    val y2 = py[i + 2] + off[i + 2]
                    val y3 = py[i + 3] + off[i + 3]
                    val y = 0.5f * (2 * y1 + (y2 - y0) * f + (2 * y0 - 5 * y1 + 4 * y2 - y3) * f * f + (3 * y1 - y0 - 3 * y2 + y3) * f * f * f)
                    val gx = lerp(px[i + 1], px[i + 2], f)
                    splat(dens, gx, y, 1f)
                    if (pl != null) splat(pl[(h0 + s + (if (rnd.nextFloat() < gx / w * 0.5f) 1 else 0)) % 4], gx, y, 1f)
                }
            }
        }
        for (i in dens.indices) {
            val d = 1 - exp(-dens[i] * 0.11f)
            t[i] = d
            if (pl != null) {
                // The planes hold each dye's share of the count; turn counts into weights.
                val k = if (dens[i] > 0f) min(1f, d * 1.8f) / dens[i] else 0f
                for (q in 0 until 4) pl[q][i] *= k
            } else {
                a[i] = min(1f, d * 1.6f)
                b[i] = 0.3f * (1 - d)
            }
        }
        grain = 0.14f
        return if (dyed) listOf(Hue.INFO, Hue.ERROR, Hue.WARNING, Hue.ACCENT) else listOf(Hue.INFO, Hue.WARNING)
    }

    /**
     * 8B Silt, attractor: dust on a Clifford attractor, visited about a million times and counted,
     * turned a quarter to stand in a portrait screen. Hue by how fast the point was moving.
     */
    fun attractor(): List<Hue> {
        val sets = arrayOf(
            floatArrayOf(-1.4f, 1.6f, 1.0f, 0.7f), floatArrayOf(1.7f, 1.7f, 0.6f, 1.2f), floatArrayOf(-1.7f, 1.3f, -0.1f, -1.21f),
            floatArrayOf(1.5f, -1.8f, 1.6f, 0.9f), floatArrayOf(-1.8f, -2.0f, -0.5f, -0.9f), floatArrayOf(1.6f, -0.6f, -1.2f, 1.6f),
            floatArrayOf(-1.3f, -1.3f, -1.8f, -1.9f),
        )
        val set = sets[rnd.nextInt(sets.size)]
        val pa = set[0] + range(-0.04f, 0.04f)
        val pb = set[1] + range(-0.04f, 0.04f)
        val pc = set[2] + range(-0.04f, 0.04f)
        val pd = set[3] + range(-0.04f, 0.04f)
        val sc = min(w / (2 * (1 + abs(pd))), h / (2 * (1 + abs(pc)))) * 0.94f
        // A third of the sketch's visits (research §4.8: B is 3.7× Mist as sketched), each counted heavier.
        val visits = 0.8f
        val boost = 2.2f / visits
        val iters = (w * h * visits).toInt()
        val dens = FloatArray(w * h)
        val vel = FloatArray(w * h)
        var x = 0.1f
        var y = 0.1f
        for (k in 0 until iters) {
            val nx = sin(pa * y) + pc * cos(pa * x)
            val ny = sin(pb * x) + pd * cos(pb * y)
            val sp = hypot(nx - x, ny - y)
            x = nx
            y = ny
            if (k > 20) {
                val sx = w / 2f + y * sc
                val sy = h / 2f + x * sc
                splat(dens, sx, sy, 1f)
                splat(vel, sx, sy, sp)
            }
        }
        for (i in dens.indices) {
            val d = clamp01(ln(1 + dens[i] * 0.9f * boost) / 3.2f)
            val sp = if (dens[i] > 0.01f) clamp01(vel[i] / dens[i] / 2.4f) else 0f
            t[i] = d
            a[i] = d * (1 - sp)
            b[i] = d * sp
        }
        grain = 0.16f
        return listOf(Hue.INFO, Hue.ACCENT)
    }

    /**
     * 13A Aura: a grainy mesh gradient. Six colour points each own the paper near them; weights raised
     * to a power, so opposite hues meet in a narrow seam instead of a wide grey. Warped, then dusted.
     */
    fun aura(): List<Hue> {
        val o = rnd.nextFloat() * 100
        val nb = 6
        val bx = FloatArray(nb)
        val by = FloatArray(nb)
        val bs = FloatArray(nb)
        val bw = FloatArray(nb)
        for (i in 0 until nb) {
            bx[i] = range(-0.1f, 1.1f) * w
            by[i] = (i + rnd.nextFloat()) / nb * h
            bs[i] = range(0.3f, 0.55f) * m
            bw[i] = 2.4f * ln(range(0.6f, 1.2f))
        }
        val warp = 0.16f
        fieldsInto(4, arrayOf(a, b, plane(2), plane(3))) { x0, y0, into ->
            val u = x0 / m
            val v = y0 / m
            val x = x0 + warp * m * noise.fbm(u * 0.9f + o, v * 0.9f, 3)
            val y = y0 + warp * m * noise.fbm(u * 0.9f + o + 5, v * 0.9f + 3, 3)
            var sum = 0.004f
            into.fill(0f)
            for (q in 0 until nb) {
                val d2 = (x - bx[q]) * (x - bx[q]) + (y - by[q]) * (y - by[q])
                val wq = exp(bw[q] - 2.4f * d2 / (2 * bs[q] * bs[q])) // (weight · gaussian)^2.4
                sum += wq
                into[q % 4] += wq
            }
            for (q in 0 until 4) into[q] /= sum
        }
        val tone = field { u, v -> 0.22f + 0.3f * noise.fbm(u * 0.6f + o + 20, v * 0.6f, 2) }
        for (i in tone.indices) t[i] = clamp01(tone[i])
        grain = 0.5f
        cgrain = 0.45f
        sat = 3f
        return listOf(Hue.INFO, Hue.WARNING, Hue.ACCENT, Hue.ERROR)
    }

    /**
     * 16A Afterglow: a sun going down into its own haze. Blur made of grain: each pixel reads the
     * picture at a point jittered by a radius that grows from 1.5 dp above the sun to 46 dp below.
     */
    fun afterglow(): List<Hue> {
        val table = 4096
        val ox = FloatArray(table)
        val oy = FloatArray(table)
        for (k in 0 until table) {
            val rad = min(2.2f, abs(gauss()))
            val th = rnd.nextFloat() * 2 * PI.toFloat()
            ox[k] = cos(th) * rad
            oy[k] = sin(th) * rad
        }
        val c2 = plane(2)
        val c3 = plane(3)
        val sx = range(0.3f, 0.7f) * w
        val sy = range(0.3f, 0.42f) * h
        val sr = range(0.2f, 0.27f) * m
        val hz = sy + sr * range(0.2f, 0.7f)
        var s = rnd.nextInt() or 1
        for (py in 0 until h) {
            val rr = unit * lerp(1.5f, 46f, smooth(sy - sr, hz + 0.25f * h, py.toFloat()))
            for (px in 0 until w) {
                s = s xor (s shl 13)
                s = s xor (s ushr 17)
                s = s xor (s shl 5)
                val k = s and (table - 1)
                val x = px + ox[k] * rr
                val y = py + oy[k] * rr
                val d = hypot(x - sx, y - sy)
                val disc = clamp01(sr - d + 0.5f)
                val halo = clamp01(1 - (d - sr) / (1.3f * sr))
                val below = y > hz
                val i = py * w + px
                a[i] = disc
                c3[i] = (1 - disc) * halo * halo * 0.9f
                b[i] = (1 - disc) * (0.25f + 0.75f * smooth(hz - 0.1f * h, h.toFloat(), y))
                c2[i] = if (below) 0.35f * (1 - disc) else 0f
                t[i] = 0.3f * disc + (if (below) 0.12f else 0f)
            }
        }
        grain = 0.3f
        cgrain = 0.3f
        sat = 2.6f
        return listOf(Hue.WARNING, Hue.INFO, Hue.ACCENT, Hue.ERROR)
    }

    /**
     * 6A Lichen: crustose colonies racing across a rock; each pixel goes to the colony that reaches it
     * first, and colonies stop where they meet. The month seeds the rock, the day of the month is its
     * age: one growth ring a day, so yesterday's picture is still there, and a new rock each month.
     */
    fun lichen(day: Long, salt: Long): List<Hue> {
        val date = LocalDate.ofEpochDay(day)
        val month = date.year * 12L + date.monthValue + salt * 7919
        val r = Random(month)
        val nz = Noise(month)
        val o = r.nextFloat() * 100
        val age = date.dayOfMonth + 0.5f
        val n = 46
        fun rr(lo: Float, hi: Float) = lo + (hi - lo) * r.nextFloat()
        val cx = FloatArray(n)
        val cy = FloatArray(n)
        val born = FloatArray(n)
        val rate = FloatArray(n)
        val hue = FloatArray(n)
        val tone = FloatArray(n)
        val k1 = FloatArray(n)
        val k2 = FloatArray(n)
        val k3 = FloatArray(n)
        for (i in 0 until n) {
            cx[i] = r.nextFloat() * w
            cy[i] = r.nextFloat() * h
            born[i] = rr(-8f, 20f)
            rate[i] = rr(0.6f, 1.4f) * 0.0105f * m
            hue[i] = r.nextFloat()
            tone[i] = rr(0.12f, 0.4f)
            k1[i] = rr(-0.5f, 0.5f)
            k2[i] = rr(-0.5f, 0.5f)
            k3[i] = rr(0.06f, 0.2f)
        }
        // One pass on a coarse grid gives the first and second arrival and who arrived first
        // (the sketch searched three times at every second pixel: research §4.6, 12× Mist).
        val step = 3
        val cw = w / step + 2
        val ch = h / step + 2
        val who = IntArray(cw * ch)
        val t1 = FloatArray(w * h)
        val t2 = FloatArray(w * h)
        fieldsInto(step, arrayOf(t1, t2)) { x, y, into ->
            // The rock is not even: two slow fields every colony feels differently, and a fine one that scallops the edge.
            val wx = nz.fbm(x / m * 2.4f + o, y / m * 2.4f, 3)
            val wy = nz.fbm(x / m * 2.4f + o + 11, y / m * 2.4f + 4, 3)
            val wf = nz.fbm(x / m * 11 + o, y / m * 11 + 2, 2)
            var a1 = 1e9f
            var a2 = 1e9f
            var first = 0
            for (i in 0 until n) {
                val d = hypot(x - cx[i], y - cy[i])
                val tt = born[i] + d * max(0.35f, 1 + k1[i] * wx + k2[i] * wy + k3[i] * wf) / rate[i]
                if (tt < a1) {
                    a2 = a1
                    a1 = tt
                    first = i
                } else if (tt < a2) {
                    a2 = tt
                }
            }
            who[(y.toInt() / step) * cw + x.toInt() / step] = first
            into[0] = a1
            into[1] = a2
        }
        val lw = 0.55f * unit
        val sporeCell = 3.2f * unit
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val at = t1[i]
            if (at > age) continue // bare rock still
            val q = who[min(ch - 1, (y + step / 2) / step) * cw + min(cw - 1, (x + step / 2) / step)]
            val g = grad(t1, x, y)
            val rimPx = (age - at) / g // pixels in from the growing edge
            val ring = clamp01(lw - abs(fract(at + 0.5f) - 0.5f) / g + 0.5f) // one ring per day of growth
            val meet = if (t2[i] <= age) clamp01(1.1f * unit - (t2[i] - at) / (2 * g) + 0.5f) else 0f // where two colonies meet
            val rim = clamp01(1 - rimPx / (3 * unit))
            val sx = x / sporeCell
            val sy = y / sporeCell
            val spore = if (age - at > 5 && hash2(floor(sx).toInt(), floor(sy).toInt(), month.toInt()) < 0.07f) {
                clamp01(1.1f * unit - hypot(fract(sx) - 0.5f, fract(sy) - 0.5f) * sporeCell + 0.5f)
            } else {
                0f
            }
            t[i] = max(max(tone[q] + 0.25f * rim, 0.6f * ring), max(meet, 0.9f * spore))
            a[i] = if (hue[q] < 0.45f) 0.85f else 0f
            b[i] = if (hue[q] > 0.7f) 0.8f else 0f
        }
        grain = 0.34f
        return listOf(Hue.ACCENT, Hue.WARNING)
    }

    /**
     * 1A Suminagashi, one stone: floating-ink rings. n equal drops on one spot leave ring k between
     * r·√k and r·√(k+1) (area is conserved: Lu, Jaffer et al. 2012), then two tines drag the water
     * (Jaffer, "The Mathematics of Marbling"). Drawn by undoing the strokes per pixel, last first.
     */
    fun suminagashi(): List<Hue> {
        val o = rnd.nextFloat() * 100
        val tines = Array(2) {
            val ang = range(0f, 2 * PI.toFloat())
            floatArrayOf(range(0.15f, 0.85f) * w, range(0.15f, 0.85f) * h, cos(ang), sin(ang), range(0.1f, 0.24f) * m, range(0.1f, 0.22f) * m)
        }
        val cx = range(0.2f, 0.8f) * w
        val cy = range(0.28f, 0.66f) * h
        val far = max(max(hypot(cx, cy), hypot(w - cx, cy)), max(hypot(cx, h - cy), hypot(w - cx, h - cy)))
        val rings = 70
        val r0 = far / sqrt(rings.toFloat())
        val salt = rnd.nextInt(1_000_000)
        val s = field(3) { u, v ->
            // Back through the breath of the water, then the tines, last stroke first.
            var x = u * m + 0.05f * m * noise.fbm(u * 1.3f + o, v * 1.3f, 3)
            var y = v * m + 0.05f * m * noise.fbm(u * 1.3f + o + 7.7f, v * 1.3f + 3.1f, 3)
            for (q in tines.indices.reversed()) {
                val tn = tines[q]
                val d = abs((x - tn[0]) * -tn[3] + (y - tn[1]) * tn[2])
                val push = tn[4] * exp(-d / tn[5])
                x -= push * tn[2]
                y -= push * tn[3]
            }
            ((x - cx) * (x - cx) + (y - cy) * (y - cy)) / (r0 * r0)
        }
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val k = floor(s[i]).toInt()
            val f = s[i] - k
            val g = grad(s, x, y)
            val duty = 0.22f + 0.5f * hash2(k, 1, salt)
            val tone = 0.3f + 0.7f * hash2(k, 2, salt)
            val cov = clamp01(min(f, duty - f) / g + 0.5f) // inked for 0 ≤ f < duty, one pixel soft
            val far01 = clamp01(k.toFloat() / rings)
            t[i] = cov * tone * (0.75f - 0.25f * far01)
            a[i] = cov * (1 - far01) * 0.9f
            b[i] = cov * far01 * 0.9f
        }
        grain = 0.28f
        return listOf(Hue.INFO, Hue.WARNING)
    }

    /**
     * t and the hue planes → colours: mix ground→mark in linear light, add each hue as a zero-luminance
     * offset, grain on both. Past the edge of sRGB the offset is shortened, never clipped: clipping one
     * channel would move the luminance, shortening cannot.
     */
    fun paint(ink: Ink, tints: List<Int>): IntArray {
        val g = lin(ink.ground)
        val mk = lin(ink.mark)
        val ymid = (lum(g) + lum(mk)) / 2
        val planes = tints.indices.map { plane(it) }
        val cs = planes.indices.map { chroma(lin(tints[it])) }
        val k = ink.chroma * ymid * sat
        var s = rnd.nextLong() or 1L
        fun next(): Float {
            s = s xor (s shl 13)
            s = s xor (s ushr 7)
            s = s xor (s shl 17)
            return ((s ushr 40).toInt() and 0xffff) / 65535f - 0.5f
        }
        val out = IntArray(w * h)
        for (i in out.indices) {
            val tt = clamp01(t[i] + next() * grain)
            val cgr = if (cgrain > 0f) 1 + next() * 2 * cgrain else 1f
            var dr = 0f
            var dg = 0f
            var db = 0f
            for (q in planes.indices) {
                val wq = k * clamp01(planes[q][i]) * cgr
                if (wq != 0f) {
                    dr += wq * cs[q][0]
                    dg += wq * cs[q][1]
                    db += wq * cs[q][2]
                }
            }
            val br = g[0] + (mk[0] - g[0]) * tt
            val bg = g[1] + (mk[1] - g[1]) * tt
            val bb = g[2] + (mk[2] - g[2]) * tt
            val sc = min(fit(br, dr), min(fit(bg, dg), fit(bb, db)))
            out[i] = (0xff shl 24) or (srgb(br + dr * sc) shl 16) or (srgb(bg + dg * sc) shl 8) or srgb(bb + db * sc)
        }
        return out
    }
}

/** The largest share (≤ 1) of offset [d] that keeps [base] + d inside 0..1. */
private fun fit(base: Float, d: Float) = when {
    base + d > 1f -> (1f - base) / d
    base + d < 0f -> base / -d
    else -> 1f
}

/** Order-free randomness: the same cell always gets the same value in 0..1. */
private fun hash2(x: Int, y: Int, s: Int): Float {
    var h = x * 374761393 + y * 668265263 + s * 1442695041
    h = (h xor (h ushr 13)) * 1274126177
    h = h xor (h ushr 16)
    return (h.toLong() and 0xffffffffL) / 4294967296f
}

private fun fract(x: Float) = x - floor(x)

/** Seeded 2D gradient noise (Perlin), roughly in −1..1, and its fractal sum. */
class Noise(seed: Long) {
    private val perm = IntArray(512).also { p ->
        val base = (0 until 256).shuffled(Random(seed))
        for (i in 0 until 512) p[i] = base[i and 255]
    }

    fun at(x: Float, y: Float): Float {
        val xf = floor(x)
        val yf = floor(y)
        val xi = xf.toInt() and 255
        val yi = yf.toInt() and 255
        val dx = x - xf
        val dy = y - yf
        val u = fade(dx)
        val v = fade(dy)
        val aa = perm[perm[xi] + yi]
        val ab = perm[perm[xi] + yi + 1]
        val ba = perm[perm[xi + 1] + yi]
        val bb = perm[perm[xi + 1] + yi + 1]
        val x1 = lerp(grad(aa, dx, dy), grad(ba, dx - 1, dy), u)
        val x2 = lerp(grad(ab, dx, dy - 1), grad(bb, dx - 1, dy - 1), u)
        return lerp(x1, x2, v)
    }

    fun fbm(x: Float, y: Float, octaves: Int): Float {
        var sum = 0f
        var amp = 0.5f
        var fx = x
        var fy = y
        repeat(octaves) {
            sum += amp * at(fx, fy)
            fx = fx * 2.03f + 17.1f
            fy = fy * 2.03f + 5.3f
            amp *= 0.5f
        }
        return sum * 1.6f
    }

    private fun fade(t: Float) = t * t * t * (t * (t * 6 - 15) + 10)
    private fun grad(hash: Int, x: Float, y: Float) = when (hash and 7) {
        0 -> x + y
        1 -> -x + y
        2 -> x - y
        3 -> -x - y
        4 -> x
        5 -> -x
        6 -> y
        else -> -y
    }
}

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
private fun clamp01(v: Float) = if (v < 0f) 0f else if (v > 1f) 1f else v
private fun smooth(e0: Float, e1: Float, x: Float): Float {
    val t = clamp01((x - e0) / (e1 - e0))
    return t * t * (3 - 2 * t)
}

private val TO_LIN = FloatArray(256) { val s = it / 255f; if (s <= 0.04045f) s / 12.92f else ((s + 0.055f) / 1.055f).pow(2.4f) }
private const val SRGB_STEPS = 4096
private val TO_SRGB = IntArray(SRGB_STEPS + 1) {
    val l = it.toFloat() / SRGB_STEPS
    val s = if (l <= 0.0031308f) l * 12.92f else 1.055f * l.pow(1 / 2.4f) - 0.055f
    (s * 255f + 0.5f).toInt().coerceIn(0, 255)
}

/** sRGB colour → linear RGB. */
fun lin(c: Int) = floatArrayOf(TO_LIN[(c shr 16) and 0xff], TO_LIN[(c shr 8) and 0xff], TO_LIN[c and 0xff])

/** WCAG relative luminance of a linear RGB triple. */
fun lum(l: FloatArray) = 0.2126f * l[0] + 0.7152f * l[1] + 0.0722f * l[2]

private fun srgb(l: Float): Int {
    // The table's steps are coarser than an 8-bit level below ~0.02 linear (dark paper): exact curve there.
    if (l < 0.02f) {
        val v = if (l <= 0f) 0f else l
        val s = if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1 / 2.4f) - 0.055f
        return (s * 255f + 0.5f).toInt().coerceIn(0, 255)
    }
    return TO_SRGB[(min(l, 1f) * SRGB_STEPS).toInt()]
}

/** A colour's hue as a direction with zero luminance, scaled so its largest channel is 1. */
private fun chroma(l: FloatArray): FloatArray {
    val y = lum(l)
    val c = floatArrayOf(l[0] - y, l[1] - y, l[2] - y)
    val mx = max(abs(c[0]), max(abs(c[1]), abs(c[2])))
    return if (mx < 1e-6f) floatArrayOf(0f, 0f, 0f) else floatArrayOf(c[0] / mx, c[1] / mx, c[2] / mx)
}
