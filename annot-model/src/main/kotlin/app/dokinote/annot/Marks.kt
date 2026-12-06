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
