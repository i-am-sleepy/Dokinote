package app.dokinote.annot

/**
 * Text marks: an extract that is also painted on the page and written into the PDF as a real annotation. Each type has
 * a twin in Markdown, so the PDF and the note say the same thing (design section 7, user request 2026-12-06):
 *
 *     highlight  -> ==text==            (other colours: <mark style="background: #rrggbb66;">)
 *     strike     -> ~~text~~
 *     underline  -> <u>text</u>
 *     squiggly   -> <u style="text-decoration-style: wavy;">text</u>
 *
 * The default colour of a type is written without a colour, so it follows the Obsidian theme.
 */
object Marks {
    const val HIGHLIGHT = "highlight"
    const val UNDERLINE = "underline"
    const val STRIKE = "strike"
    const val SQUIGGLY = "squiggly"

    val types = listOf(HIGHLIGHT, UNDERLINE, STRIKE, SQUIGGLY)

    /** The colour chips of the brush ribbon, as `#rrggbb`. */
    val palette = listOf("#ffd600", "#00e676", "#2979ff", "#ff4081", "#ff6d00", "#ff1744")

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
        UNDERLINE -> "#2979ff"
        STRIKE, SQUIGGLY -> "#ff1744"
        else -> "#ffd600"
    }

    /** `#rrggbb` as 0xRRGGBB; yellow when [hex] is not a colour. */
    fun rgb(hex: String): Int = hex.trim().removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16) ?: 0xffd600

    /** How see-through the mark is in the PDF: a marker lets the text show through, a line is solid. */
    fun opacity(type: String) = if (type == HIGHLIGHT) 0.4f else 1f

    private fun same(a: String, b: String) = a.trim().lowercase() == b.trim().lowercase()

    /** [text] (already escaped, on one line) wrapped in the Markdown twin of the mark. */
    fun markdown(type: String, color: String, text: String): String {
        val custom = color.isNotBlank() && !same(color, defaultColor(type))
        val c = color.trim().lowercase()
        return when (type) {
            HIGHLIGHT -> if (custom) "<mark style=\"background: ${c}66;\">$text</mark>" else "==$text=="
            STRIKE -> if (custom) "<s style=\"text-decoration-color: $c;\">$text</s>" else "~~$text~~"
            UNDERLINE -> if (custom) "<u style=\"text-decoration-color: $c;\">$text</u>" else "<u>$text</u>"
            SQUIGGLY -> "<u style=\"text-decoration-style: wavy;" + (if (custom) " text-decoration-color: $c;" else "") + "\">$text</u>"
            else -> text
        }
    }
}
