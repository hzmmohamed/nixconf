package nixconf.moss.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Colours a generative background may use (research §0, §3): [ground] and [mark] bound the
 * legibility band, the other three only lend hue. Hue is added at constant WCAG luminance, so
 * every pixel's contrast against text stays inside the band whatever the art does.
 */
data class Ink(val ground: Int, val mark: Int, val accent: Int, val info: Int, val warning: Int, val chroma: Float = LIGHT_CHROMA)

/** How much hue, relative to the band's luminance: dark paper needs more to show any. */
const val LIGHT_CHROMA = 0.09f
const val DARK_CHROMA = 0.35f

/** The backgrounds drawn by [renderArt]: grain, gradients and line art inside the paper band. */
val Background.generative: Boolean
    get() = this in setOf(Background.DUSK, Background.MIST, Background.FLOW, Background.RIDGES, Background.HALFTONE, Background.TERRACES)

/**
 * Renders one generative background as ARGB pixels, row-major. Pure and deterministic: the same
 * [seed] draws the same picture (home seeds it by the date, so it changes once a day).
 * [unit] is pixels per dp, for line widths and dot spacing.
 */
fun renderArt(kind: Background, w: Int, h: Int, ink: Ink, seed: Long, unit: Float = 2.75f): IntArray {
    require(w > 0 && h > 0)
    val c = Canvas(w, h, unit, seed * 31 + kind.ordinal)
    val (ha, hb) = when (kind) {
        Background.DUSK -> c.dusk()
        Background.MIST -> c.mist()
        Background.FLOW -> c.flow()
        Background.RIDGES -> c.ridges()
        Background.HALFTONE -> c.halftone()
        Background.TERRACES -> c.terraces()
        else -> Hue.INFO to Hue.WARNING // not generative: flat ground
    }
    return c.paint(ink, pick(ink, ha), pick(ink, hb))
}

private enum class Hue { ACCENT, INFO, WARNING }

private fun pick(ink: Ink, h: Hue) = when (h) {
    Hue.ACCENT -> ink.accent
    Hue.INFO -> ink.info
    Hue.WARNING -> ink.warning
}

/**
 * Per pixel: t in 0..1 (ground → mark) and two hue weights a, b in 0..1. Arts write these; [paint]
 * turns them into colours, with film grain on t.
 */
private class Canvas(val w: Int, val h: Int, val unit: Float, seed: Long) {
    val t = FloatArray(w * h)
    val a = FloatArray(w * h)
    val b = FloatArray(w * h)
    var grain = 0.3f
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

    /** t, a, b → colours: mix ground→mark in linear light, add hue at zero luminance, then grain. */
    fun paint(ink: Ink, tintA: Int, tintB: Int): IntArray {
        val g = lin(ink.ground)
        val mk = lin(ink.mark)
        val ymid = (lum(g) + lum(mk)) / 2
        val ca = chroma(lin(tintA))
        val cb = chroma(lin(tintB))
        val k = ink.chroma * ymid
        var s = rnd.nextLong() or 1L
        val out = IntArray(w * h)
        for (i in out.indices) {
            s = s xor (s shl 13)
            s = s xor (s ushr 7)
            s = s xor (s shl 17)
            val r = ((s ushr 40).toInt() and 0xffff) / 65535f - 0.5f
            val tt = clamp01(t[i] + r * grain)
            val wa = k * a[i]
            val wb = k * b[i]
            val cr = g[0] + (mk[0] - g[0]) * tt + wa * ca[0] + wb * cb[0]
            val cg = g[1] + (mk[1] - g[1]) * tt + wa * ca[1] + wb * cb[1]
            val cbl = g[2] + (mk[2] - g[2]) * tt + wa * ca[2] + wb * cb[2]
            out[i] = (0xff shl 24) or (srgb(cr) shl 16) or (srgb(cg) shl 8) or srgb(cbl)
        }
        return out
    }
}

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
