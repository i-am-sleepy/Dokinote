package app.dokinote.annot

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Marks that other PDF apps put into a PDF (highlight, underline, strikeout, squiggly annotations), turned into Dokinote marks
 * that can be tapped, recoloured, resized, commented and deleted like its own (user request 2026-12-16). This part is pure
 * (page text in, anchor out) so it is tested on the JVM; the engine side reads and replaces the annotations in the file.
 */
object External {
    /** The mark type of a PDF text-markup annotation subtype (`Highlight`, `Underline`, `StrikeOut`, `Squiggly`); null for any other. */
    fun typeOf(subtype: String): String? = when (subtype) {
        "Highlight" -> Marks.HIGHLIGHT
        "Underline" -> Marks.UNDERLINE
        "StrikeOut" -> Marks.STRIKE
        "Squiggly" -> Marks.SQUIGGLY
        else -> null
    }

    /** The strength (percent, 5..100) of an annotation whose `/CA` is [ca] (0..1). */
    fun strength(ca: Float): Int = (ca * 100f).roundToInt().coerceIn(5, 100)

    /**
     * Whether an imported mark of [type] is in the note: only when the user switched importing into notes on, notes are on for
     * this PDF, and (for a strikethrough) strikethroughs are allowed in notes at all.
     */
    fun inNote(type: String, importToNotes: Boolean, strikeInNotes: Boolean, notesOn: Boolean): Boolean =
        notesOn && importToNotes && (Marks.inNoteByDefault(type) || strikeInNotes)

    /**
     * The quads of one annotation, 8 numbers per quad as the four corners in any order, page-normalised, put in the order the
     * rest of Dokinote uses: upper-left, upper-right, lower-left, lower-right (the two higher corners first, each pair left to
     * right). Quads that are not four finite points are dropped.
     */
    fun orderQuads(raw: FloatArray): FloatArray {
        val out = ArrayList<Float>()
        var k = 0
        while (k + 7 < raw.size) {
            val pts = (0 until 4).map { raw[k + it * 2] to raw[k + it * 2 + 1] }
            k += 8
            if (pts.any { !it.first.isFinite() || !it.second.isFinite() }) continue
            val byY = pts.sortedBy { it.second }
            val top = byY.take(2).sortedBy { it.first }
            val bottom = byY.drop(2).sortedBy { it.first }
            for (p in top + bottom) { out.add(p.first); out.add(p.second) }
        }
        return out.toFloatArray()
    }

    /**
     * Where a mark with [quads] (as [orderQuads] gives them) on page [page] (1-based) stands in [text]: the passage under it
     * (first to last character covered), its quote, and the quads themselves loosened (see [Marks.loosen]) so the mark looks
     * as the other app drew it. Null when no text lies under the quads (a scanned page, a mark on a picture): such a mark cannot
     * be moved by its ends, so it is left to the PDF as it is.
     */
    fun anchor(text: PageText, page: Int, quads: FloatArray): Anchor? {
        if (!text.hasText || quads.size < 8) return null
        val spans = ArrayList<TextSpan>()
        for (k in 0 until quads.size / 8) {
            var l = Float.MAX_VALUE
            var t = Float.MAX_VALUE
            var r = -Float.MAX_VALUE
            var b = -Float.MAX_VALUE
            for (i in 0 until 4) {
                l = min(l, quads[k * 8 + i * 2]); r = max(r, quads[k * 8 + i * 2])
                t = min(t, quads[k * 8 + i * 2 + 1]); b = max(b, quads[k * 8 + i * 2 + 1])
            }
            if (r - l <= 0f || b - t <= 0f) continue
            val mid = (t + b) / 2
            val eps = min(0.0005f, (r - l) / 4)
            // The ends must be near some text (a mark on a drawing or a blank is not a mark on words).
            if (text.charNear(l + eps, mid, SLACK_U, SLACK_V) < 0 || text.charNear(r - eps, mid, SLACK_U, SLACK_V) < 0) continue
            val from = text.caretAt(l + eps, mid)
            val to = text.caretAt(r - eps, mid)
            if (from < 0 || to <= from) continue
            spans.add(TextSpan(from, to))
        }
        if (spans.isEmpty()) return null
        // Quads that follow each other (the lines of one passage) are one piece; a gap in the text is a second piece.
        val pieces = ArrayList<TextSpan>()
        for (s in spans.sortedBy { it.start }) {
            val last = pieces.lastOrNull()
            if (last != null && s.start - last.end <= 2) pieces[pieces.lastIndex] = TextSpan(last.start, max(last.end, s.end)) else pieces.add(s)
        }
        val start = pieces.first().start
        val end = pieces.maxOf { it.end }
        val exact = pieces.map { text.proseOf(it) }.filter { it.isNotBlank() }.joinToString(" … ")
        if (exact.isBlank()) return null
        val (prefix, suffix) = text.contextOf(TextSpan(start, end))
        return Anchor(page, Marks.loosen(quads), Quote(exact, prefix, suffix), start, end)
    }

    // How far (page-normalised) from a line of text an end of the mark may be and still count as on it.
    private const val SLACK_U = 0.03f
    private const val SLACK_V = 0.02f

    /** True when two quad lists are the same places (within [tol], page-normalised): the other app's mark and a record of it. */
    fun sameQuads(a: FloatArray, b: FloatArray, tol: Float = 0.002f): Boolean =
        a.size == b.size && a.indices.all { abs(a[it] - b[it]) <= tol }
}
