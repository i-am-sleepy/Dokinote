package app.dokinote.annot

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * How the line marks (underline, strikethrough, squiggly) are drawn (user request 2026-12-17: thicker when zoomed out, thin when
 * zoomed in, and a squiggly that is pointy instead of smooth like Xodo's). Everything is a share of the text height, so a mark
 * looks the same at every zoom: it is drawn in page proportions, the way a PDF reader shows the annotation. Pure maths, tested
 * on the JVM; the viewer maps the local coordinates onto the screen.
 */
object MarkShape {
    /** Line weight as a share of the text height. */
    const val WEIGHT = 0.075f

    /** Far zoomed out a line stays at least this many pixels thick, or it would vanish. */
    const val MIN_WEIGHT = 0.9f

    /** Height of the wave (middle to crest) and length of half a wave, as shares of the text height. */
    const val AMPLITUDE = 0.085f
    const val HALF_WAVE = 0.26f

    /** Where the cubic control points of one half wave sit (a share of its length) and how high (a share of the crest): fits a sine. */
    private const val HANDLE = 0.4244f
    private const val LIFT = 4f / 3f

    fun weight(textHeight: Float): Float = max(MIN_WEIGHT, textHeight * WEIGHT)

    /** The line of an underline / squiggly sits this far above the bottom of the text box (negative = up). */
    fun lineOffset(textHeight: Float): Float = -weight(textHeight)

    /**
     * A squiggly line of [length] under text of height [textHeight] as cubic curves, one per half wave, so there is no corner
     * anywhere. Local coordinates: x runs along the line from 0 to [length], y across it (up is negative) around
     * [lineOffset]; the path starts at (0, [lineOffset]) and every curve is six numbers: control 1, control 2, end point.
     * The half wave is stretched a little so that the line ends on its middle, and a short word gets at least one half wave.
     */
    fun squiggle(length: Float, textHeight: Float): FloatArray {
        val centre = lineOffset(textHeight)
        val half = max(textHeight * HALF_WAVE, 0.5f)
        val n = max((length / half).roundToInt(), 1)
        val step = length / n
        val crest = textHeight * AMPLITUDE * LIFT
        val out = FloatArray(n * 6)
        for (i in 0 until n) {
            val x0 = step * i
            val y = centre + (if (i % 2 == 0) -crest else crest) // the first half wave goes up
            out[i * 6] = x0 + step * HANDLE
            out[i * 6 + 1] = y
            out[i * 6 + 2] = x0 + step * (1f - HANDLE)
            out[i * 6 + 3] = y
            out[i * 6 + 4] = x0 + step
            out[i * 6 + 5] = centre
        }
        return out
    }
}
