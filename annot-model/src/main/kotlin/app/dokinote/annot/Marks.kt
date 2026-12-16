package app.dokinote.annot

/**
 * Text marks: an extract that is also painted on the page and written into the PDF as a real annotation. Each type has
 * a twin in Markdown made only of syntax Obsidian already renders (user request 2026-12-06: no custom colours or styles,
 * "use things already existing in Obsidian"), so the PDF and the note say the same thing (design section 7):
 *
 *     highlight  -> ==text==
 *     underline  -> <u>text</u>
 *     squiggly   -> `text`         (inline code; the user's idea, easy to change here)
 *     strike     -> ~~text~~       (not written to notes unless the user switches it on)
 *
 * The colour lives in the PDF and in the vault record only; the note shows Obsidian's own look of each mark.
 */
object Marks {
    const val HIGHLIGHT = "highlight"
    const val UNDERLINE = "underline"
    const val STRIKE = "strike"
    const val SQUIGGLY = "squiggly"

    val types = listOf(HIGHLIGHT, UNDERLINE, STRIKE, SQUIGGLY)

    /** The colour dots of the annotate ribbon, as `#rrggbb`: strong, pure colours (green, cyan and red as in Xodo). */
    val palette = listOf("#ffd600", "#00ff00", "#00ffff", "#ff4081", "#ff6d00", "#ff0000")

    fun isMark(a: Annotation) = a.mark in types

    fun label(type: String) = when (type) {
        HIGHLIGHT -> "Highlight"
        UNDERLINE -> "Underline"
        STRIKE -> "Strikethrough"
        SQUIGGLY -> "Squiggly underline"
        else -> ""
    }

    /** The colour a type starts with. */
    fun defaultColor(type: String) = when (type) {
        UNDERLINE -> "#ff6d00"
        STRIKE, SQUIGGLY -> "#ff0000"
        else -> "#ffd600"
    }

    private val hexColor = Regex("#[0-9a-f]{6}")

    /** 0xRRGGBB as `#rrggbb`. */
    fun hex(rgb: Int): String = "#" + (rgb and 0xFFFFFF).toString(16).padStart(6, '0')

    /** A name for the dot of the palette (shown as its hint); other colours show their code. */
    fun colorName(hex: String) = when (hex.lowercase()) {
        "#ffd600" -> "Yellow"
        "#00ff00" -> "Green"
        "#00ffff" -> "Cyan"
        "#ff4081" -> "Pink"
        "#ff6d00" -> "Orange"
        "#ff0000" -> "Red"
        else -> hex.uppercase()
    }

    /** The colours in a comma separated list (Recent / Favourites in the colour window), valid ones only, no repeats. */
    fun colorList(csv: String): List<String> = csv.split(',').map { it.trim().lowercase() }.filter { hexColor.matches(it) }.distinct()

    /** [csv] with [hex] first (a colour just used), at most [max] colours. */
    fun addRecentColor(csv: String, hex: String, max: Int = 12): String {
        val h = hex.trim().lowercase()
        if (!hexColor.matches(h)) return csv
        return (listOf(h) + colorList(csv).filter { it != h }).take(max).joinToString(",")
    }

    /** [csv] with [hex] added at the end, or removed when it is already in the list. */
    fun toggleColor(csv: String, hex: String): String {
        val h = hex.trim().lowercase()
        if (!hexColor.matches(h)) return csv
        val l = colorList(csv)
        return (if (h in l) l - h else l + h).joinToString(",")
    }

    /** `#rrggbb` as 0xRRGGBB; yellow when [hex] is not a colour. */
    fun rgb(hex: String): Int = hex.trim().removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16) ?: 0xffd600

    /** How see-through a mark made before opacity was recorded is: a marker lets the text show through, a line is solid. */
    fun opacity(type: String) = if (type == HIGHLIGHT) 0.4f else 1f

    /** The strength (percent) a new mark of [type] starts with. */
    fun defaultOpacity(type: String) = if (type == HIGHLIGHT) 65 else 100

    /** The opacity (0..1) a mark is painted and written with: its own, or the old default for records without one. */
    fun opacityOf(a: Annotation): Float = if (a.opacity > 0) a.opacity.coerceIn(5, 100) / 100f else opacity(a.mark)

    // Line boxes are taller than the line spacing, so boxes of marks on neighbouring lines would overlap: each quad
    // gives up a tenth of its height at the top and 7 % at the bottom (measured on a textbook: box 43 px, spacing 38 px).
    private const val TRIM_TOP = 0.10f
    private const val TRIM_BOTTOM = 0.07f

    /**
     * [quads] (8 numbers per quad: upper-left, upper-right, lower-left, lower-right as x, y) with every quad shortened
     * along its own height, so it also works for rotated text. The anchor in the record is left as it was.
     */
    fun tight(quads: FloatArray): FloatArray {
        val out = quads.copyOf()
        var k = 0
        while (k + 7 < out.size) {
            for (side in 0..1) { // 0: left edge (ul -> ll), 1: right edge (ur -> lr)
                val ux = k + side * 2
                val lx = k + 4 + side * 2
                val dx = out[lx] - out[ux]
                val dy = out[lx + 1] - out[ux + 1]
                out[ux] += dx * TRIM_TOP
                out[ux + 1] += dy * TRIM_TOP
                out[lx] -= dx * TRIM_BOTTOM
                out[lx + 1] -= dy * TRIM_BOTTOM
            }
            k += 8
        }
        return out
    }

    /**
     * The opposite of [tight]: the quads an annotation of another app has become the anchor of a mark, so that painting and
     * writing the mark (both use [tight]) give the quads the other app drew. Each quad is lengthened along its own height.
     */
    fun loosen(quads: FloatArray): FloatArray {
        val out = quads.copyOf()
        val up = TRIM_TOP / (1f - TRIM_TOP - TRIM_BOTTOM)
        val down = TRIM_BOTTOM / (1f - TRIM_TOP - TRIM_BOTTOM)
        var k = 0
        while (k + 7 < out.size) {
            for (side in 0..1) {
                val ux = k + side * 2
                val lx = k + 4 + side * 2
                val dx = out[lx] - out[ux]
                val dy = out[lx + 1] - out[ux + 1]
                out[ux] -= dx * up
                out[ux + 1] -= dy * up
                out[lx] += dx * down
                out[lx + 1] += dy * down
            }
            k += 8
        }
        return out
    }

    /** Whether a mark of [type] goes into the note when the user has not said otherwise: a strikethrough does not. */
    fun inNoteByDefault(type: String) = type != STRIKE

    /** [text] (one line, NOT escaped) wrapped in the Markdown twin of the mark; [escape] escapes text for Markdown. */
    fun markdown(type: String, text: String, escape: (String) -> String): String = when (type) {
        HIGHLIGHT -> "==" + escape(text) + "=="
        STRIKE -> "~~" + escape(text) + "~~"
        UNDERLINE -> "<u>" + escape(text) + "</u>"
        // Inline code shows its text as it is, so it needs no escaping; a `%%` would read as an Obsidian comment, so that text
        // takes the underline instead, and a backtick in the text needs a longer fence.
        SQUIGGLY -> if ("%%" in text) "<u>" + escape(text) + "</u>" else code(text)
        else -> escape(text)
    }

    private fun code(text: String): String {
        val longest = Regex("`+").findAll(text).maxOfOrNull { it.value.length } ?: 0
        if (longest == 0) return "`$text`"
        val fence = "`".repeat(longest + 1)
        return "$fence $text $fence"
    }
}
