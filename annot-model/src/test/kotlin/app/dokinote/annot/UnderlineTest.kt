package app.dokinote.annot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UnderlineTest {
    /** Two lines 0.02 apart whose boxes reach half way into each other, like the fonts of some textbooks. */
    private fun page(baseline: Boolean): PageText {
        val b = PageTextBuilder(0)
        fun line(text: String, base: Float) {
            b.beginLine()
            var x = 0.1f
            for (c in text) {
                b.addChar(
                    c.code, x, base - 0.015f, x + 0.01f, base - 0.015f, x, base + 0.012f, x + 0.01f, base + 0.012f,
                    baseline = if (baseline) base else Float.NaN, em = if (baseline) 0.018f else Float.NaN,
                )
                x += 0.01f
            }
            b.endLine()
        }
        line("first line", 0.20f)
        line("second line", 0.22f)
        return b.build()
    }

    @Test
    fun theDotsFollowTheBaselineNotTheBoxOfTheFont() {
        val text = page(baseline = true)
        val dots = text.underlinesOf(text.quadsOf(TextSpan(0, 5)))
        assertEquals(5, dots.size)
        assertEquals(0.20f + 0.3f * 0.018f, dots[1], 1e-5f)
        assertEquals(dots[1], dots[3], 1e-5f)
        assertEquals(0.018f, dots[4], 1e-5f)
        // above the capitals of the next line, which start about 0.013 over its baseline
        assertTrue(dots[1] < 0.22f - 0.013f)
    }

    @Test
    fun withoutABaselineTheDotsSitJustInsideTheBox() {
        val text = page(baseline = false)
        val quads = text.quadsOf(TextSpan(0, 5))
        val dots = text.underlinesOf(quads)
        assertTrue(dots[1] < quads[5])
        assertTrue(dots[1] > 0.20f)
    }
}
