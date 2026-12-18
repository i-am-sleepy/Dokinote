package app.dokinote.office.slides

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The shapes of PowerPoint's slide-show transitions, as plain geometry (no Android classes, so it is checked on a JVM:
 * tools/slides-tests/TransitionGeometryTest.kt). Coordinates are fractions (0..1) of the slide, x to the right, y down.
 *
 * Two families:
 *  - masks: the new slide is visible only inside some shapes laid over the old one (blinds, checker, circle, wheel, ...);
 *  - scenes: the two slides are flat faces moved and turned in 3-D and seen in perspective (flip, doors, cube, ...).
 */

/** Receives the shapes of a mask; the caller paints the new slide through them. */
interface MaskSink {
    fun rect(l: Float, t: Float, r: Float, b: Float)

    /** [xy] holds x0, y0, x1, y1, ...; [n] is the number of points (the array may be longer and is reused). */
    fun polygon(xy: FloatArray, n: Int)
}

object TransitionMasks {
    val names = setOf(
        "blinds", "checker", "comb", "randomBar", "circle", "diamond", "plus", "wedge", "wheel", "wheelReverse",
        "dissolve", "random", "strips", "honeycomb", "glitter", "ripple",
    )

    private val buf = FloatArray(160)

    /**
     * Gives [out] the part of the slide where the new picture shows at progress [k0] (0..1). [horizontal]: blinds-like
     * effects have horizontal slats; [dx]/[dy]: the direction the effect travels (-1, 0, 1); [aspect]: width / height.
     * Returns false for a name that is not a mask.
     */
    fun reveal(name: String, horizontal: Boolean, dx: Int, dy: Int, spokes: Int, k0: Float, aspect: Float, out: MaskSink): Boolean {
        val k = k0.coerceIn(0f, 1f)
        if (k <= 0f) return name in names
        when (name) {
            "blinds" -> {
                val n = 8
                for (i in 0 until n) {
                    val a = i / n.toFloat()
                    if (horizontal) out.rect(0f, a, 1f, a + k / n) else out.rect(a, 0f, a + k / n, 1f)
                }
            }
            "checker" -> {
                val cols = 8
                val rows = max(2, (cols / aspect).roundToInt())
                val cw = 1f / cols
                val ch = 1f / rows
                for (j in 0 until rows) for (i in 0 until cols) {
                    val p = if ((i + j) % 2 == 0) min(1f, 2f * k) else (2f * k - 1f).coerceIn(0f, 1f)
                    if (p <= 0f) continue
                    if (horizontal) out.rect(i * cw, j * ch, i * cw + cw * p, (j + 1) * ch)
                    else out.rect(i * cw, j * ch, (i + 1) * cw, j * ch + ch * p)
                }
            }
            "comb" -> {
                val n = 8
                for (i in 0 until n) {
                    val a = i / n.toFloat()
                    val b = (i + 1) / n.toFloat()
                    if (horizontal) {
                        if (i % 2 == 0) out.rect(0f, a, k, b) else out.rect(1f - k, a, 1f, b)
                    } else {
                        if (i % 2 == 0) out.rect(a, 0f, b, k) else out.rect(a, 1f - k, b, 1f)
                    }
                }
            }
            "randomBar" -> {
                val n = 20
                for (i in 0 until n) {
                    val a = i / n.toFloat()
                    val b = (i + 1) / n.toFloat()
                    val p = ((k - rnd(i, 1) * 0.5f) / 0.5f).coerceIn(0f, 1f)
                    if (p <= 0f) continue
                    if (horizontal) out.rect(0f, a, p, b) else out.rect(a, 0f, b, p)
                }
            }
            "circle", "ripple" -> {
                val r = k * maxRadius(aspect) * 1.01f
                val steps = 48
                for (i in 0 until steps) {
                    val a = 2.0 * PI * i / steps
                    buf[2 * i] = 0.5f + (r * cos(a)).toFloat() / aspect
                    buf[2 * i + 1] = 0.5f + (r * sin(a)).toFloat()
                }
                out.polygon(buf, steps)
            }
            "diamond" -> {
                val d = k * (aspect / 2f + 0.5f) * 1.01f
                put(0, 0.5f + d / aspect, 0.5f)
                put(1, 0.5f, 0.5f + d)
                put(2, 0.5f - d / aspect, 0.5f)
                put(3, 0.5f, 0.5f - d)
                out.polygon(buf, 4)
            }
            "plus" -> {
                val arm = min(0.5f, k * 1.2f)
                out.rect(0.5f - arm, 0.5f - k * 0.5f, 0.5f + arm, 0.5f + k * 0.5f)
                out.rect(0.5f - k * 0.5f, 0.5f - arm, 0.5f + k * 0.5f, 0.5f + arm)
            }
            "wedge" -> {
                // A fan opening from the top, both ways.
                val theta = k * 180.0
                sector(-90.0 - theta, -90.0 + theta, aspect, out)
            }
            "wheel", "wheelReverse" -> {
                val n = spokes.coerceIn(1, 12)
                val dir = if (name == "wheel") 1.0 else -1.0
                for (s in 0 until n) {
                    val start = -90.0 + dir * s * 360.0 / n
                    sector(start, start + dir * k * 360.0 / n, aspect, out)
                }
            }
            "dissolve", "random" -> {
                val gx = 40
                val gy = max(8, (gx / aspect).roundToInt())
                val cw = 1f / gx
                val ch = 1f / gy
                for (j in 0 until gy) for (i in 0 until gx) {
                    if (rnd(j * gx + i, 7) < k) out.rect(i * cw, j * ch, (i + 1) * cw, (j + 1) * ch)
                }
            }
            "strips" -> {
                // Diagonal wave of growing squares travelling in the direction of the corner.
                val gx = 16
                val gy = max(6, (gx / aspect).roundToInt())
                val cw = 1f / gx
                val ch = 1f / gy
                val ox = if (dx < 0) 1f else 0f
                val oy = if (dy < 0) 1f else 0f
                for (j in 0 until gy) for (i in 0 until gx) {
                    val cx = (i + 0.5f) * cw
                    val cy = (j + 0.5f) * ch
                    val u = (abs(cx - ox) + abs(cy - oy)) / 2f
                    val p = ((k - u * 0.6f) / 0.4f).coerceIn(0f, 1f)
                    if (p <= 0f) continue
                    val hw = cw * 0.5f * p * 1.02f
                    val hh = ch * 0.5f * p * 1.02f
                    out.rect(cx - hw, cy - hh, cx + hw, cy + hh)
                }
            }
            "honeycomb" -> {
                val s = 0.09f // hexagon radius in slide heights
                val sq = sqrt(3f)
                val cols = ceil(aspect / (1.5f * s)).toInt() + 2
                val rows = ceil(1f / (sq * s)).toInt() + 2
                for (c in -1 until cols) for (r in -1 until rows) {
                    val cx = c * 1.5f * s
                    val cy = r * sq * s + (if (c and 1 != 0) sq * s / 2f else 0f)
                    val p = ((k - rnd(c * 131 + r, 3) * 0.6f) / 0.4f).coerceIn(0f, 1f)
                    if (p <= 0f) continue
                    val rad = s * p * 1.03f
                    for (v in 0 until 6) {
                        val a = PI / 3.0 * v
                        put(v, (cx + rad * cos(a).toFloat()) / aspect, cy + rad * sin(a).toFloat())
                    }
                    out.polygon(buf, 6)
                }
            }
            "glitter" -> {
                val s = 0.07f // half diagonal of a diamond in slide heights
                val cols = ceil(aspect / (2f * s)).toInt() + 2
                val rows = ceil(1f / s).toInt() + 2
                for (j in -1 until rows) for (i in -1 until cols) {
                    val cx = i * 2f * s + (if (j and 1 != 0) s else 0f)
                    val cy = j * s
                    val ux = (cx / aspect).coerceIn(0f, 1f)
                    val uy = cy.coerceIn(0f, 1f)
                    val along = if (dx != 0) (if (dx < 0) 1f - ux else ux) else if (dy != 0) (if (dy < 0) 1f - uy else uy) else ux
                    val p = ((k - (0.55f * along + 0.3f * rnd(j * 977 + i, 5))) / 0.15f).coerceIn(0f, 1f)
                    if (p <= 0f) continue
                    val r = s * p * 1.03f
                    put(0, (cx + r) / aspect, cy)
                    put(1, cx / aspect, cy + r)
                    put(2, (cx - r) / aspect, cy)
                    put(3, cx / aspect, cy - r)
                    out.polygon(buf, 4)
                }
            }
            else -> return false
        }
        return true
    }

    /** A pie slice from the centre between two angles (degrees, y down so increasing angles turn clockwise). */
    private fun sector(from: Double, to: Double, aspect: Float, out: MaskSink) {
        val r = maxRadius(aspect) * 2f
        val sweep = to - from
        val steps = max(2, ceil(abs(sweep) / 8.0).toInt())
        put(0, 0.5f, 0.5f)
        for (i in 0..steps) {
            val a = Math.toRadians(from + sweep * i / steps)
            put(i + 1, 0.5f + (r * cos(a)).toFloat() / aspect, 0.5f + (r * sin(a)).toFloat())
        }
        out.polygon(buf, steps + 2)
    }

    private fun maxRadius(aspect: Float) = hypot(aspect / 2f, 0.5f)

    private fun put(i: Int, x: Float, y: Float) {
        buf[2 * i] = x
        buf[2 * i + 1] = y
    }

    /** A repeatable pseudo-random number in [0, 1). */
    internal fun rnd(i: Int, seed: Int): Float {
        var h = i * 374761393 + seed * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFFFF) / 16777216f
    }
}

/**
 * One flat piece of a slide in a 3-D scene, already projected to the screen. [slide] 0 = the old slide, 1 = the new one,
 * 2 = plain white, 3 = plain black. [sl]..[sb] is the part of the slide's picture that is shown (fractions), [quad] where
 * its four corners (top-left, top-right, bottom-right, bottom-left) land, as fractions of the slide area. [shade] < 1
 * darkens it.
 */
class Face(
    val slide: Int,
    val sl: Float, val st: Float, val sr: Float, val sb: Float,
    val quad: FloatArray,
    val alpha: Float,
    val shade: Float,
    val z: Float,
)

object TransitionScenes {
    val names = setOf(
        "flip", "switch", "doors", "window", "prism", "ferris", "gallery", "conveyor", "newsflash", "vortex",
        "flythrough", "warp", "flash",
    )

    /**
     * The faces to draw (far ones first) at progress [k0]. [horizontal]: doors / window open along the horizontal axis;
     * [dx]/[dy]: the direction the effect travels; [outwards]: for fly-through, travelling out of the slide instead of in.
     * Null for a name that is not a scene.
     */
    fun build(name: String, horizontal: Boolean, dx: Int, dy: Int, outwards: Boolean, k0: Float, aspect: Float): List<Face>? {
        if (name !in names) return null
        val k = k0.coerceIn(0f, 1f)
        val e = k * k * (3f - 2f * k)
        val sc = Scene(aspect)
        val half = (PI / 2).toFloat()
        val mx = if (dx != 0) dx else if (dy != 0) 0 else -1 // travelling left by default
        when (name) {
            "flip" -> {
                sc.black()
                val s = if (mx < 0) 1f else -1f
                if (e < 0.5f) sc.add(0, ry = s * PI.toFloat() * e) else sc.add(1, ry = s * (PI.toFloat() * e - PI.toFloat()))
            }
            "switch" -> {
                sc.black()
                val s = if (mx == 0) 1f else -mx.toFloat()
                val m = mx.toFloat()
                sc.add(0, ry = s * 1.25f * e, tx = m * 0.6f * aspect * e, tz = 0.5f * e, alpha = 1f - ((e - 0.6f) / 0.4f).coerceIn(0f, 1f), shade = 1f - 0.4f * e)
                sc.add(1, ry = -s * 1.25f * (1f - e), tx = -m * 0.6f * aspect * (1f - e), tz = 0.5f * (1f - e), alpha = ((e - 0.4f) / 0.4f).coerceIn(0f, 1f), shade = 1f - 0.4f * (1f - e))
            }
            "doors", "window" -> {
                // The old slide opens in two halves like double doors, towards the viewer, uncovering the new one.
                val horz = if (name == "doors") horizontal else !horizontal
                val a = half * e
                val shade = 1f - 0.5f * e
                sc.add(1)
                if (horz) {
                    sc.add(0, 0f, 0f, 1f, 0.5f, pv = 0f, rx = -a, shade = shade)
                    sc.add(0, 0f, 0.5f, 1f, 1f, pv = 1f, rx = a, shade = shade)
                } else {
                    sc.add(0, 0f, 0f, 0.5f, 1f, pu = 0f, ry = a, shade = shade)
                    sc.add(0, 0.5f, 0f, 1f, 1f, pu = 1f, ry = -a, shade = shade)
                }
            }
            "prism" -> {
                // A cube turning: the old slide is one face, the new one the next.
                sc.black()
                if (mx != 0) {
                    val s = -mx.toFloat()
                    val d = aspect / 2f
                    sc.add(0, pz = d, ry = s * half * e, shade = 1f - 0.45f * e)
                    sc.add(1, pz = d, ry = s * (half * e - half), shade = 1f - 0.45f * (1f - e))
                } else {
                    val s = dy.toFloat()
                    sc.add(0, pz = 0.5f, rx = s * half * e, shade = 1f - 0.45f * e)
                    sc.add(1, pz = 0.5f, rx = s * (half * e - half), shade = 1f - 0.45f * (1f - e))
                }
            }
            "ferris" -> {
                sc.black()
                val m = mx.toFloat()
                val phi = 1.0f
                val r = 1.3f * aspect
                val po = m * phi * e
                val pn = po - m * phi
                for ((slide, p) in listOf(0 to po, 1 to pn)) {
                    val lift = 1f - cos(p)
                    sc.add(slide, tx = r * sin(p), ty = -r * lift * 0.5f, tz = 0.35f * aspect * lift, ry = -0.4f * p)
                }
            }
            "gallery", "conveyor" -> {
                sc.black()
                val m = mx.toFloat()
                val po = m * e
                val pn = po - m
                for ((slide, p) in listOf(0 to po, 1 to pn)) {
                    if (name == "gallery") {
                        sc.add(slide, tx = p * 1.08f * aspect, ry = -0.9f * p.coerceIn(-1f, 1f), tz = 0.3f * abs(p), shade = 1f - 0.3f * min(1f, abs(p)))
                    } else {
                        // Flat at both ends, tilted while it travels.
                        val bend = sin(PI.toFloat() * e)
                        sc.add(slide, tx = p * 1.08f * aspect, ry = -0.6f * m * bend, tz = 0.45f * m * p * bend, shade = 1f - 0.25f * min(1f, abs(p)))
                    }
                }
            }
            "newsflash", "vortex" -> {
                sc.add(0)
                sc.add(1, rz = (1f - e) * 4f * PI.toFloat(), scale = max(0.001f, e), alpha = min(1f, e * 3f))
            }
            "flythrough", "warp" -> {
                if (!outwards) {
                    sc.add(1, scale = 0.5f + 0.5f * e, alpha = (e / 0.6f).coerceIn(0f, 1f))
                    sc.add(0, scale = 1f + 1.2f * e, alpha = 1f - ((e - 0.2f) / 0.6f).coerceIn(0f, 1f))
                } else {
                    sc.add(0, scale = 1f - 0.5f * e, alpha = 1f - (e / 0.6f).coerceIn(0f, 1f))
                    sc.add(1, scale = 2.2f - 1.2f * e, alpha = ((e - 0.2f) / 0.6f).coerceIn(0f, 1f))
                }
            }
            "flash" -> {
                sc.add(if (e < 0.5f) 0 else 1)
                sc.white(0.9f * (1f - abs(2f * e - 1f)))
            }
        }
        sc.faces.sortByDescending { it.z }
        return sc.faces
    }

    /** Builds faces; the camera looks at the slide area from [cam] slide heights away. */
    private class Scene(val aspect: Float, val cam: Float = 1.8f) {
        val faces = ArrayList<Face>(4)

        /** Black behind everything. */
        fun black() = solid(3, 1f, 1000f)

        /** A white veil in front of everything. */
        fun white(alpha: Float) = solid(2, alpha, -1000f)

        private fun solid(slide: Int, alpha: Float, z: Float) {
            faces.add(Face(slide, 0f, 0f, 1f, 1f, floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f), alpha, 1f, z))
        }

        /**
         * A rectangle ([l], [t], [r], [b] as fractions of slide [slide]) turned by [rx], [ry], [rz] radians about the
         * point ([pu], [pv]) of the slide, lying [pz] slide heights behind the slide's plane, then moved by [tx], [ty],
         * [tz] (slide heights; z grows away from the viewer) and scaled about the middle of the slide.
         */
        fun add(
            slide: Int, l: Float = 0f, t: Float = 0f, r: Float = 1f, b: Float = 1f,
            pu: Float = 0.5f, pv: Float = 0.5f, pz: Float = 0f,
            rx: Float = 0f, ry: Float = 0f, rz: Float = 0f,
            tx: Float = 0f, ty: Float = 0f, tz: Float = 0f,
            scale: Float = 1f, alpha: Float = 1f, shade: Float = 1f,
        ) {
            val us = floatArrayOf(l, r, r, l)
            val vs = floatArrayOf(t, t, b, b)
            val q = FloatArray(8)
            var zSum = 0f
            val cz = cos(rz); val sz = sin(rz)
            val cx = cos(rx); val sx = sin(rx)
            val cy = cos(ry); val sy = sin(ry)
            for (i in 0 until 4) {
                var x = (us[i] - pu) * aspect
                var y = vs[i] - pv
                var z = -pz
                val x1 = x * cz - y * sz
                val y1 = x * sz + y * cz
                x = x1; y = y1
                val y2 = y * cx - z * sx
                val z2 = y * sx + z * cx
                y = y2; z = z2
                val x3 = x * cy + z * sy
                val z3 = -x * sy + z * cy
                x = x3; z = z3
                x += (pu - 0.5f) * aspect
                y += pv - 0.5f
                z += pz
                x = x * scale + tx
                y = y * scale + ty
                z = z * scale + tz
                val f = cam / max(0.05f, cam + z)
                q[2 * i] = 0.5f + x * f / aspect
                q[2 * i + 1] = 0.5f + y * f
                zSum += z
            }
            faces.add(Face(slide, l, t, r, b, q, alpha.coerceIn(0f, 1f), shade.coerceIn(0f, 1f), zSum / 4f))
        }
    }
}
