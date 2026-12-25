package app.dokinote.office.slides

import app.dokinote.office.slides.anim.FilterState

/**
 * The shapes of the reveal effects an object can enter or leave with (PowerPoint's Blinds, Box, Checkerboard, Circle,
 * Diamond, Dissolve, Plus, Random Bars, Split, Strips, Wedge, Wheel, Peek). The engine names them as transition filters
 * ("BlindWipe", "IrisWipe", ...); the shapes are the ones the slide transitions use ([TransitionMasks]). Plain Kotlin.
 */
object FilterMasks {
    /** NONE: not a shape (a fade). MASK: only the shape is visible. INVERSE: everything but the shape is visible. */
    enum class Kind { NONE, MASK, INVERSE }

    /**
     * Puts the visible part of the object at the filter's moment into [out] (fractions of the object's picture).
     * [aspect] is the picture's width / height.
     */
    fun build(f: FilterState, aspect: Float, out: MaskSink): Kind {
        val shown = (if (f.out) 1.0 - f.progress else f.progress).coerceIn(0.0, 1.0).toFloat()
        val forward = !f.reverse
        val sub = f.sub.orEmpty()

        fun mask(name: String, horizontal: Boolean = false, dx: Int = 0, dy: Int = 0, spokes: Int = 4, inverse: Boolean = false): Kind {
            val k = if (inverse) 1f - shown else shown
            if (!TransitionMasks.reveal(name, horizontal, dx, dy, spokes, k, aspect, out)) return Kind.NONE
            return if (inverse) Kind.INVERSE else Kind.MASK
        }

        fun box(inverse: Boolean, rectFor: (Float) -> FloatArray): Kind {
            val k = if (inverse) 1f - shown else shown
            if (k > 0f) rectFor(k).let { out.rect(it[0], it[1], it[2], it[3]) }
            return if (inverse) Kind.INVERSE else Kind.MASK
        }

        return when (f.type) {
            "BlindWipe" -> mask("blinds", horizontal = sub == "Horizontal")
            "CheckerBoardWipe" -> mask("checker", horizontal = sub == "Across")
            "RandomBarWipe" -> mask("randomBar", horizontal = sub == "Horizontal")
            "EllipseWipe" -> mask("circle", inverse = !forward)
            "IrisWipe" -> when (sub) {
                "Diamond" -> mask("diamond", inverse = !forward)
                else -> box(!forward) { k -> floatArrayOf(0.5f - k / 2, 0.5f - k / 2, 0.5f + k / 2, 0.5f + k / 2) }
            }
            // "CornersIn" run forward is the plus coming in from the corners; reversed it grows from the centre.
            "FourBoxWipe" -> mask("plus", inverse = forward)
            "FanWipe" -> mask("wedge")
            "PineWheelWipe" -> mask(
                "wheel",
                spokes = when (sub) { "1Blade" -> 1; "2BladeVertical" -> 2; "3Blade" -> 3; "8Blade" -> 8; else -> 4 },
            )
            "WaterfallWipe" -> {
                val right = sub == "HorizontalRight"
                // down-left, up-left, down-right, up-right as the file names them
                val dx = if (right == forward) -1 else 1
                val dy = if (forward) 1 else -1
                mask("strips", dx = dx, dy = dy)
            }
            "BarnDoorWipe" -> box(!forward) { k ->
                if (sub == "Horizontal") floatArrayOf(0f, 0.5f - k / 2, 1f, 0.5f + k / 2) else floatArrayOf(0.5f - k / 2, 0f, 0.5f + k / 2, 1f)
            }
            "Dissolve" -> mask("dissolve")
            // Peek: the object slides out of the named edge; drawn as a wipe from that edge.
            "SlideWipe" -> box(false) { k ->
                when (sub) {
                    "FromRight" -> floatArrayOf(1f - k, 0f, 1f, 1f)
                    "FromTop" -> floatArrayOf(0f, 0f, 1f, k)
                    "FromBottom" -> floatArrayOf(0f, 1f - k, 1f, 1f)
                    else -> floatArrayOf(0f, 0f, k, 1f)
                }
            }
            else -> Kind.NONE
        }
    }
}
