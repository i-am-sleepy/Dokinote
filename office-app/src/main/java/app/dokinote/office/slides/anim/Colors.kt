package app.dokinote.office.slides.anim

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Colours of the animations ("#ff0000", "rgb(255,0,0)", "hsl(180,50%,50%)") and how they blend. Plain Kotlin. */
object Colors {
    /** An opaque ARGB colour, or null when [s] is not a colour. */
    fun parse(s: String?): Int? {
        val t = s?.trim()?.lowercase() ?: return null
        if (t.startsWith("#")) {
            val hex = t.substring(1)
            val v = hex.toLongOrNull(16) ?: return null
            return when (hex.length) {
                6 -> (0xFF000000L or v).toInt()
                8 -> v.toInt()
                3 -> {
                    val r = ((v shr 8) and 0xF).toInt() * 17
                    val g = ((v shr 4) and 0xF).toInt() * 17
                    val b = (v and 0xF).toInt() * 17
                    argb(r, g, b)
                }
                else -> null
            }
        }
        val nums = numbers(t) ?: return null
        if (t.startsWith("rgb") && nums.size >= 3) return argb(nums[0].roundToInt(), nums[1].roundToInt(), nums[2].roundToInt())
        if (t.startsWith("hsl") && nums.size >= 3) return fromHsl(nums[0], nums[1] / 100.0, nums[2] / 100.0)
        return null
    }

    /** "hsl(108,0%,0%)" as a change to add to a colour: hue in degrees, saturation and lightness as fractions. */
    fun parseHslDelta(s: String?): DoubleArray? {
        val t = s?.trim()?.lowercase() ?: return null
        if (!t.startsWith("hsl")) return null
        val n = numbers(t) ?: return null
        if (n.size < 3) return null
        return doubleArrayOf(n[0], n[1] / 100.0, n[2] / 100.0)
    }

    private fun numbers(t: String): List<Double>? {
        val open = t.indexOf('(')
        val close = t.lastIndexOf(')')
        if (open < 0 || close < open) return null
        return t.substring(open + 1, close).split(',').map { it.trim().removeSuffix("%").toDoubleOrNull() ?: return null }
    }

    fun argb(r: Int, g: Int, b: Int, a: Int = 255): Int =
        (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    fun red(c: Int) = (c shr 16) and 0xFF
    fun green(c: Int) = (c shr 8) and 0xFF
    fun blue(c: Int) = c and 0xFF

    /** Hue in degrees (0..360), saturation and lightness 0..1. */
    fun toHsl(c: Int): DoubleArray {
        val r = red(c) / 255.0
        val g = green(c) / 255.0
        val b = blue(c) / 255.0
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val l = (mx + mn) / 2
        if (mx == mn) return doubleArrayOf(0.0, 0.0, l)
        val d = mx - mn
        val s = if (l > 0.5) d / (2 - mx - mn) else d / (mx + mn)
        val h = when (mx) {
            r -> ((g - b) / d + (if (g < b) 6 else 0)) * 60
            g -> ((b - r) / d + 2) * 60
            else -> ((r - g) / d + 4) * 60
        }
        return doubleArrayOf(h, s, l)
    }

    fun fromHsl(h: Double, s: Double, l: Double): Int {
        val hh = ((h % 360) + 360) % 360 / 360.0
        val ss = s.coerceIn(0.0, 1.0)
        val ll = l.coerceIn(0.0, 1.0)
        if (ss == 0.0) {
            val v = (ll * 255).roundToInt()
            return argb(v, v, v)
        }
        val q = if (ll < 0.5) ll * (1 + ss) else ll + ss - ll * ss
        val p = 2 * ll - q
        fun ch(tt: Double): Double {
            var t = tt
            if (t < 0) t += 1
            if (t > 1) t -= 1
            return when {
                t < 1.0 / 6 -> p + (q - p) * 6 * t
                t < 0.5 -> q
                t < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - t) * 6
                else -> p
            }
        }
        return argb((ch(hh + 1.0 / 3) * 255).roundToInt(), (ch(hh) * 255).roundToInt(), (ch(hh - 1.0 / 3) * 255).roundToInt())
    }

    /** [a] moved [k] (0..1) of the way to [b], through rgb or, with [hsl], hue / saturation / lightness. */
    fun mix(a: Int, b: Int, k: Double, hsl: Boolean = false, counterClockwise: Boolean = false): Int {
        val f = k.coerceIn(0.0, 1.0)
        if (!hsl) {
            return argb(
                (red(a) + (red(b) - red(a)) * f).roundToInt(),
                (green(a) + (green(b) - green(a)) * f).roundToInt(),
                (blue(a) + (blue(b) - blue(a)) * f).roundToInt(),
            )
        }
        val x = toHsl(a)
        val y = toHsl(b)
        var h1 = y[0]
        if (!counterClockwise && h1 < x[0]) h1 += 360.0
        if (counterClockwise && h1 > x[0]) h1 -= 360.0
        return fromHsl(x[0] + (h1 - x[0]) * f, x[1] + (y[1] - x[1]) * f, x[2] + (y[2] - x[2]) * f)
    }

    /** [c] with its hue turned, and saturation and lightness moved, by [d] (see [parseHslDelta]). */
    fun shift(c: Int, d: DoubleArray): Int {
        val x = toHsl(c)
        return fromHsl(x[0] + d[0], x[1] + d[1], x[2] + d[2])
    }

    /** How far apart two colours are, 0..441 (the length of the difference in rgb). */
    fun distance(a: Int, b: Int): Double {
        val dr = (red(a) - red(b)).toDouble()
        val dg = (green(a) - green(b)).toDouble()
        val db = (blue(a) - blue(b)).toDouble()
        return Math.sqrt(dr * dr + dg * dg + db * db)
    }
}

/**
 * A colour animation at one moment: the colour goes from [from] (null: whatever the object had, or what the animation
 * before this one left) to [to] or, when only [by] is given, to that colour turned in hue / saturation / lightness.
 * [progress] is 0..1.
 */
class ColorChange(
    val from: Int?,
    val to: Int?,
    val by: DoubleArray?,
    val hsl: Boolean,
    val counterClockwise: Boolean,
    val progress: Double,
    val before: ColorChange?,
) {
    /** The same change, run after [earlier] (what an earlier animation left is where this one starts from, unless it names a start). */
    fun chain(earlier: ColorChange?): ColorChange = ColorChange(from, to, by, hsl, counterClockwise, progress, earlier)

    fun atProgress(p: Double): ColorChange = ColorChange(from, to, by, hsl, counterClockwise, p, before)

    /** The colour at this moment, for an object that was [base] before any animation. */
    fun resolve(base: Int): Int {
        val start = from ?: before?.resolve(base) ?: base
        val end = to ?: by?.let { Colors.shift(start, it) } ?: start
        return Colors.mix(start, end, progress, hsl, counterClockwise)
    }
}
