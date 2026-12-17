package app.dokinote.annot

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MarkShapeTest {
    @Test
    fun lineWeightIsTheSameShareOfTheTextAtEveryZoom() {
        for (h in listOf(14f, 20f, 40f, 80f, 160f)) assertEquals(MarkShape.WEIGHT, MarkShape.weight(h) / h, 1e-5f)
    }

    @Test
    fun farZoomedOutALineStaysVisible() {
        assertEquals(MarkShape.MIN_WEIGHT, MarkShape.weight(6f), 1e-6f)
        assertTrue(MarkShape.weight(1f) >= MarkShape.MIN_WEIGHT)
    }

    @Test
    fun theSquiggleScalesWithTheText() {
        val small = MarkShape.squiggle(100f, 20f)
        val big = MarkShape.squiggle(300f, 60f)
        assertEquals(small.size, big.size)
        for (i in small.indices) assertEquals(small[i] * 3f, big[i], 1e-3f)
    }

    @Test
    fun theSquiggleEndsOnItsMiddleAtTheEndOfTheWord() {
        for (len in listOf(5f, 37f, 100f, 211f)) {
            val c = MarkShape.squiggle(len, 24f)
            assertEquals(len, c[c.size - 2], 1e-3f)
            assertEquals(MarkShape.lineOffset(24f), c[c.size - 1], 1e-4f)
        }
    }

    @Test
    fun aShortWordStillGetsAWave() {
        assertEquals(6, MarkShape.squiggle(2f, 24f).size)
    }

    @Test
    fun theCrestIsTheAmplitudeAndWavesAlternate() {
        val h = 30f
        val c = MarkShape.squiggle(90f, h)
        val centre = MarkShape.lineOffset(h)
        // curve 0 and 1 at t = 0.5: y = (0 + 3 c1 + 3 c2 + end) / 8 with c1y = c2y
        fun crest(k: Int) = (3 * c[k * 6 + 1] + 3 * c[k * 6 + 3] + c[k * 6 + 5] + (if (k == 0) centre else c[(k - 1) * 6 + 5])) / 8f
        assertEquals(centre - h * MarkShape.AMPLITUDE, crest(0), 1e-3f)
        assertEquals(centre + h * MarkShape.AMPLITUDE, crest(1), 1e-3f)
    }

    @Test
    fun thereIsNoCornerWhereTwoCurvesMeet() {
        val c = MarkShape.squiggle(200f, 24f)
        val n = c.size / 6
        for (i in 0 until n - 1) {
            // direction the curve arrives with (end - control 2) and the next one leaves with (control 1 - end): one straight line
            val ax = c[i * 6 + 4] - c[i * 6 + 2]
            val ay = c[i * 6 + 5] - c[i * 6 + 3]
            val bx = c[(i + 1) * 6] - c[i * 6 + 4]
            val by = c[(i + 1) * 6 + 1] - c[i * 6 + 5]
            val cross = ax * by - ay * bx
            val dot = ax * bx + ay * by
            assertTrue(dot > 0f, "same direction at $i")
            assertTrue(abs(cross) < 1e-3f * hypot(ax, ay) * hypot(bx, by), "no corner at $i")
        }
    }

    @Test
    fun theCurveFollowsASineClosely() {
        val h = 30f
        val c = MarkShape.squiggle(60f, h)
        val centre = MarkShape.lineOffset(h)
        val amp = h * MarkShape.AMPLITUDE
        val step = 60f / (c.size / 6)
        var worst = 0f
        for (k in 0 until c.size / 6) {
            val x0 = if (k == 0) 0f else c[(k - 1) * 6 + 4]
            val y0 = if (k == 0) centre else c[(k - 1) * 6 + 5]
            for (s in 1..19) {
                val t = s / 20f
                val u = 1 - t
                val x = u * u * u * x0 + 3 * u * u * t * c[k * 6] + 3 * u * t * t * c[k * 6 + 2] + t * t * t * c[k * 6 + 4]
                val y = u * u * u * y0 + 3 * u * u * t * c[k * 6 + 1] + 3 * u * t * t * c[k * 6 + 3] + t * t * t * c[k * 6 + 5]
                val sign = if (k % 2 == 0) -1f else 1f
                val sine = centre + sign * amp * sin(PI * (x - k * step) / step).toFloat()
                worst = maxOf(worst, abs(y - sine))
            }
        }
        assertTrue(worst < 0.03f * amp, "worst deviation from a sine: $worst of $amp")
    }
}
