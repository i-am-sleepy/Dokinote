package app.dokinote.annot

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A range of [PageText.text]: [start] inclusive, [end] exclusive (UTF-16 indices). */
data class TextSpan(val start: Int, val end: Int) {
    val isEmpty: Boolean get() = end <= start
}

/**
 * The text of one page in reading order with a box for every character.
 *
 * Coordinates are page-normalised: 0..1, origin at the top-left. [text] holds a '\n' between lines of a block and
 * "\n\n" between blocks; those separator characters have a degenerate box. Selection, hit-testing and quote
 * extraction live here (not in the viewer) so they can be tested without a device.
 */
class PageText internal constructor(
    val page: Int,
    val text: String,
    /** 8 floats per UTF-16 index: ul.x ul.y ur.x ur.y ll.x ll.y lr.x lr.y. */
    val quads: FloatArray,
    /** Per line: [start, end) in [text], separators excluded. */
    val lineStart: IntArray,
    val lineEnd: IntArray,
    val lineBlock: IntArray,
    /** Per line: left, top, right, bottom. */
    val lineBox: FloatArray,
    /** Per line: the baseline (v) of its largest letters and their font size (em, in page heights); NaN when unknown. */
    private val lineBase: FloatArray,
    private val lineEm: FloatArray,
) {
    val length: Int get() = text.length
    val lineCount: Int get() = lineStart.size
    val hasText: Boolean get() = lineCount > 0

    /** The line that contains [index], or -1 for a separator. */
    fun lineOf(index: Int): Int {
        var lo = 0
        var hi = lineCount - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                index < lineStart[mid] -> hi = mid - 1
                index >= lineEnd[mid] -> lo = mid + 1
                else -> return mid
            }
        }
        return -1
    }

    private fun charLeft(i: Int) = min(min(quads[i * 8], quads[i * 8 + 2]), min(quads[i * 8 + 4], quads[i * 8 + 6]))
    private fun charRight(i: Int) = max(max(quads[i * 8], quads[i * 8 + 2]), max(quads[i * 8 + 4], quads[i * 8 + 6]))

    /**
     * The line under the point: lines are chosen by height first (the middle 80% of each line, so tight leading does
     * not make neighbours compete), then by horizontal distance, which also separates columns.
     */
    private fun lineAt(u: Float, v: Float): Int {
        var best = -1
        var bestDy = Float.MAX_VALUE
        var bestDx = Float.MAX_VALUE
        for (i in 0 until lineCount) {
            val l = lineBox[i * 4]
            val t = lineBox[i * 4 + 1]
            val r = lineBox[i * 4 + 2]
            val b = lineBox[i * 4 + 3]
            val cy = (t + b) / 2
            val half = (b - t) * 0.4f
            val dy = max(0f, abs(v - cy) - half)
            val dx = if (u < l) l - u else if (u > r) u - r else 0f
            if (dy < bestDy - 1e-6f || (abs(dy - bestDy) <= 1e-6f && dx < bestDx)) {
                best = i
                bestDy = dy
                bestDx = dx
            }
        }
        return best
    }

    /** The character nearest to the point, or -1 when the page has no text. */
    fun charAt(u: Float, v: Float): Int {
        val line = lineAt(u, v)
        if (line < 0) return -1
        return nearestChar(line, u)
    }

    /** Like [charAt], but -1 when the point is farther than the slack (page-normalised) from every line of text. */
    fun charNear(u: Float, v: Float, slackU: Float, slackV: Float): Int {
        val line = lineAt(u, v)
        if (line < 0) return -1
        val l = lineBox[line * 4]
        val t = lineBox[line * 4 + 1]
        val r = lineBox[line * 4 + 2]
        val b = lineBox[line * 4 + 3]
        val dy = max(0f, abs(v - (t + b) / 2) - (b - t) / 2)
        val dx = if (u < l) l - u else if (u > r) u - r else 0f
        return if (dy > slackV || dx > slackU) -1 else nearestChar(line, u)
    }

    private fun nearestChar(line: Int, u: Float): Int {
        var best = lineStart[line]
        var bestD = Float.MAX_VALUE
        for (i in lineStart[line] until lineEnd[line]) {
            val l = charLeft(i)
            val r = charRight(i)
            val d = if (u < l) l - u else if (u > r) u - r else 0f
            if (d < bestD) {
                best = i
                bestD = d
                if (d == 0f) break
            }
        }
        return best
    }

    /** The insertion position (0..length) nearest to the point: before or after the nearest character. */
    fun caretAt(u: Float, v: Float): Int {
        val line = lineAt(u, v)
        if (line < 0) return -1
        val i = nearestChar(line, u)
        val mid = (charLeft(i) + charRight(i)) / 2
        return if (u > mid) i + 1 else i
    }

    private fun isWordAt(index: Int, s: Int, e: Int): Boolean {
        val cp = text.codePointAt(index)
        if (isWordCodePoint(cp)) return true
        // "don't" and "3.14": an apostrophe, dot or comma between letters/digits belongs to the word.
        if (cp == '\''.code || cp == 0x2019 || cp == '.'.code || cp == ','.code) {
            if (index <= s || index + 1 >= e) return false
            val before = text.codePointBefore(index)
            val after = text.codePointAt(index + 1)
            val digits = Character.isDigit(before) && Character.isDigit(after)
            val letters = Character.isLetter(before) && Character.isLetter(after)
            return if (cp == '.'.code || cp == ','.code) digits else letters || digits
        }
        return false
    }

    /** The word at the character [index]; punctuation counts as a one-character word; null on blank space. */
    fun wordAt(index: Int): TextSpan? {
        if (index !in 0 until length) return null
        val line = lineOf(index)
        if (line < 0) return null
        val s = lineStart[line]
        val e = lineEnd[line]
        var i = if (Character.isLowSurrogate(text[index]) && index > s) index - 1 else index
        if (!isWordAt(i, s, e)) {
            if (!text[i].isWhitespace()) return TextSpan(i, i + Character.charCount(text.codePointAt(i)))
            // Blank space: take the word that touches it, preferring the one before.
            i = when {
                i > s && isWordAt(text.offsetByCodePoints(i, -1), s, e) -> text.offsetByCodePoints(i, -1)
                i + 1 < e && isWordAt(i + 1, s, e) -> i + 1
                else -> return null
            }
        }
        var a = i
        while (a > s) {
            val p = text.offsetByCodePoints(a, -1)
            if (!isWordAt(p, s, e)) break
            a = p
        }
        var b = i + Character.charCount(text.codePointAt(i))
        while (b < e && isWordAt(b, s, e)) b += Character.charCount(text.codePointAt(b))
        return TextSpan(a, b)
    }

    /** All lines of the text block that contains [index] (a paragraph or a column block). */
    fun blockAt(index: Int): TextSpan? {
        val line = lineOf(index)
        if (line < 0) return null
        val block = lineBlock[line]
        var first = line
        var last = line
        while (first > 0 && lineBlock[first - 1] == block) first--
        while (last < lineCount - 1 && lineBlock[last + 1] == block) last++
        return TextSpan(lineStart[first], lineEnd[last])
    }

    /** The id of the text block that holds [index] (as in [lineBlock]), or -1. */
    fun blockIdAt(index: Int): Int {
        val line = lineOf(index)
        return if (line < 0) -1 else lineBlock[line]
    }

    /**
     * The text blocks [span] touches, in reading order: each block's id and the part of it inside [span] (surrounding blanks
     * trimmed).
     */
    fun blocksOf(span: TextSpan): List<Pair<Int, TextSpan>> {
        val out = ArrayList<Pair<Int, TextSpan>>()
        forEachSegment(span) { ln, s, e ->
            val id = lineBlock[ln]
            val last = out.lastOrNull()
            if (last != null && last.first == id) out[out.size - 1] = id to TextSpan(last.second.start, e) else out.add(id to TextSpan(s, e))
        }
        return out
    }

    /**
     * [span] with the blocks whose ids are in [dropped] taken out: what is left, in reading order, as spans (neighbouring
     * blocks that are kept stay one span; a dropped block between two kept ones splits them). [span] itself when nothing
     * is dropped.
     */
    fun without(span: TextSpan, dropped: Set<Int>): List<TextSpan> {
        if (dropped.isEmpty()) return listOf(span)
        val out = ArrayList<TextSpan>()
        var open: TextSpan? = null
        for ((id, part) in blocksOf(span)) {
            if (id in dropped) {
                open?.let { out.add(it) }
                open = null
            } else {
                open = if (open == null) part else TextSpan(open.start, part.end)
            }
        }
        open?.let { out.add(it) }
        return out
    }

    /** All the text of the page. */
    fun all(): TextSpan? = if (hasText) TextSpan(lineStart[0], lineEnd[lineCount - 1]) else null

    /** One piece of [span] per line it touches, with surrounding blanks trimmed: ln, start, end. */
    private inline fun forEachSegment(span: TextSpan, action: (line: Int, s: Int, e: Int) -> Unit) {
        for (ln in 0 until lineCount) {
            if (lineEnd[ln] <= span.start) continue
            if (lineStart[ln] >= span.end) break
            var s = max(span.start, lineStart[ln])
            var e = min(span.end, lineEnd[ln])
            while (s < e && text[s].isWhitespace()) s++
            while (e > s && text[e - 1].isWhitespace()) e--
            if (s < e) action(ln, s, e)
        }
    }

    /** The right edge of the widest line of the page (page-normalised): about where the text column ends. */
    fun textRight(): Float {
        var r = 0f
        for (i in 0 until lineCount) r = max(r, lineBox[i * 4 + 2])
        return r
    }

    /** Where the character at [index] starts (page-normalised). */
    fun leftOf(index: Int): Float = charLeft(index)

    /** The right edge of the widest line of a text block. */
    fun blockRight(block: Int): Float {
        var r = 0f
        for (i in 0 until lineCount) if (lineBlock[i] == block) r = max(r, lineBox[i * 4 + 2])
        return r
    }

    /** One line (or the part of it inside a span): its text range, left, right and top edge and height (page-normalised). */
    class Segment(val start: Int, val end: Int, val left: Float, val right: Float, val height: Float, val block: Int, val top: Float)

    /** The lines [span] touches, trimmed to it, in reading order. */
    fun segmentsOf(span: TextSpan): List<Segment> {
        val out = ArrayList<Segment>()
        forEachSegment(span) { ln, s, e ->
            out.add(Segment(s, e, charLeft(s), charRight(e - 1), lineBox[ln * 4 + 3] - lineBox[ln * 4 + 1], lineBlock[ln], lineBox[ln * 4 + 1]))
        }
        return out
    }

    /** Highlight shapes: 8 floats (ul, ur, ll, lr) for each line the span touches. */
    fun quadsOf(span: TextSpan): FloatArray {
        val out = ArrayList<Float>()
        forEachSegment(span) { _, s, e ->
            val f = s * 8
            val l = (e - 1) * 8
            out.add(quads[f]); out.add(quads[f + 1])         // ul of the first character
            out.add(quads[l + 2]); out.add(quads[l + 3])     // ur of the last
            out.add(quads[f + 4]); out.add(quads[f + 5])     // ll of the first
            out.add(quads[l + 6]); out.add(quads[l + 7])     // lr of the last
        }
        return out.toFloatArray()
    }

    /**
     * Where to draw the dotted mark under each quad of [quads] (as [quadsOf] gives them), 5 numbers per quad: the two ends
     * (x, y, x, y) and the font size. The quads reach down as far as the font says its lowest glyph goes, which in some
     * books is into the next line, so the line goes just below the baseline of the text where that is known.
     */
    fun underlinesOf(quads: FloatArray): FloatArray {
        val out = FloatArray(quads.size / 8 * 5)
        for (q in 0 until quads.size / 8) {
            val k = q * 8
            val ulx = quads[k]; val uly = quads[k + 1]; val urx = quads[k + 2]; val ury = quads[k + 3]
            val llx = quads[k + 4]; val lly = quads[k + 5]; val lrx = quads[k + 6]; val lry = quads[k + 7]
            val height = hypot(llx - ulx, lly - uly)
            // upright text only: turned text gets the plain rule below
            val upright = lly > uly && abs(ury - uly) < 0.25f * (lly - uly)
            var line = -1
            if (upright) {
                val mid = (uly + lly) / 2
                var nearest = Float.MAX_VALUE
                for (i in 0 until lineCount) {
                    if (min(lineBox[i * 4 + 2], lrx) <= max(lineBox[i * 4], llx)) continue
                    val d = abs((lineBox[i * 4 + 1] + lineBox[i * 4 + 3]) / 2 - mid)
                    if (d < nearest && d < height / 2) {
                        nearest = d
                        line = i
                    }
                }
            }
            val o = q * 5
            if (line >= 0 && !lineBase[line].isNaN() && !lineEm[line].isNaN()) {
                val y = min(lineBase[line] + BELOW_BASELINE * lineEm[line], lly)
                out[o] = llx; out[o + 1] = y; out[o + 2] = lrx; out[o + 3] = y; out[o + 4] = lineEm[line]
            } else {
                out[o] = llx + (ulx - llx) * 0.14f
                out[o + 1] = lly + (uly - lly) * 0.14f
                out[o + 2] = lrx + (urx - lrx) * 0.14f
                out[o + 3] = lry + (ury - lry) * 0.14f
                out[o + 4] = height / 1.3f
            }
        }
        return out
    }

    /** The text of [span] as running prose: lines joined, hyphenation repaired, blocks separated by a blank line. */
    fun proseOf(span: TextSpan): String {
        val sb = StringBuilder()
        var prevBlock = -1
        forEachSegment(span) { ln, s, e ->
            val seg = text.substring(s, e)
            when {
                sb.isEmpty() -> sb.append(seg)
                lineBlock[ln] != prevBlock -> sb.append("\n\n").append(seg)
                else -> joinLine(sb, seg)
            }
            prevBlock = lineBlock[ln]
        }
        return tidy(sb.toString())
    }

    /** The text of [span] with its line breaks kept (verse, code, lists, tables). */
    fun linesOf(span: TextSpan): String {
        val sb = StringBuilder()
        var prevBlock = -1
        forEachSegment(span) { ln, s, e ->
            if (sb.isNotEmpty()) sb.append(if (lineBlock[ln] != prevBlock) "\n\n" else "\n")
            sb.append(text, s, e)
            prevBlock = lineBlock[ln]
        }
        return tidy(sb.toString())
    }

    /** Page text just before and after [span], whitespace collapsed (used to re-find a quote later). */
    fun contextOf(span: TextSpan, chars: Int = 32): Pair<String, String> {
        val before = text.substring(max(0, span.start - chars), span.start)
        val after = text.substring(min(length, span.end), min(length, span.end + chars))
        return collapse(before) to collapse(after)
    }

    private fun joinLine(sb: StringBuilder, seg: String) {
        val last = sb.last()
        val hyphen = last == '-' || last == '­' || last == '‐'
        if (hyphen && sb.length >= 2 && Character.isLetter(sb[sb.length - 2]) && Character.isLowerCase(seg.first())) {
            sb.setLength(sb.length - 1)
            sb.append(seg)
        } else {
            sb.append(' ').append(seg)
        }
    }

    companion object {
        /** How far under the baseline the dotted mark runs, in font sizes: below most descenders, above the next line. */
        private const val BELOW_BASELINE = 0.3f

        /**
         * Joins the texts of a passage that runs over page breaks, one text per page: a word hyphenated at the break is made
         * whole, else one space. Blank texts are left out.
         */
        fun joinPages(parts: List<String>): String {
            val sb = StringBuilder()
            for (p in parts) {
                if (p.isBlank()) continue
                if (sb.isEmpty()) {
                    sb.append(p)
                    continue
                }
                val last = sb.last()
                val hyphen = last == '-' || last == '\u00AD' || last == '\u2010'
                if (hyphen && sb.length >= 2 && Character.isLetter(sb[sb.length - 2]) && Character.isLowerCase(p.first())) {
                    sb.setLength(sb.length - 1)
                    sb.append(p)
                } else {
                    sb.append(' ').append(p)
                }
            }
            return sb.toString()
        }

        fun isWordCodePoint(cp: Int): Boolean {
            if (Character.isLetterOrDigit(cp) || cp == '_'.code) return true
            return when (Character.getType(cp).toByte()) {
                Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
                else -> false
            }
        }

        private val LIGATURES = mapOf(
            'ﬀ' to "ff", 'ﬁ' to "fi", 'ﬂ' to "fl", 'ﬃ' to "ffi", 'ﬄ' to "ffl",
            'ﬅ' to "st", 'ﬆ' to "st",
        )
        private val BLANKS = Regex("[ \\t\\u00A0\\u2009\\u202F]+")

        fun collapse(s: String): String = s.replace(Regex("\\s+"), " ")

        /** Ligatures to letters, NFC, runs of blanks to one space. Line structure is kept. */
        fun tidy(s: String): String {
            val sb = StringBuilder(s.length)
            for (c in s) {
                val lig = LIGATURES[c]
                if (lig != null) sb.append(lig) else sb.append(c)
            }
            return Normalizer.normalize(sb, Normalizer.Form.NFC).replace(BLANKS, " ")
        }
    }
}

/**
 * Collects the characters of a page as the PDF engine reports them. Coordinates must already be page-normalised.
 * Call order: (beginBlock (beginLine addChar* endLine)* )*  then [build].
 */
class PageTextBuilder(private val page: Int) {
    private val sb = StringBuilder()
    private var quads = FloatArray(4096)
    private var quadCount = 0 // floats
    private val lineStart = ArrayList<Int>()
    private val lineEnd = ArrayList<Int>()
    private val lineBlock = ArrayList<Int>()
    private val lineBox = ArrayList<Float>()
    private val lineBase = ArrayList<Float>()
    private val lineEm = ArrayList<Float>()
    private var curBase = Float.NaN
    private var curEm = Float.NaN

    private var block = -1
    private var blockHasLine = false
    private var sepStart = 0
    private var sepQuads = 0
    private var curStart = 0
    private var l = 0f
    private var t = 0f
    private var r = 0f
    private var b = 0f

    fun beginBlock() {
        block++
        blockHasLine = false
    }

    fun beginLine() {
        sepStart = sb.length
        sepQuads = quadCount
        if (sb.isNotEmpty()) {
            val sep = if (blockHasLine) "\n" else "\n\n"
            for (ch in sep) {
                sb.append(ch)
                // A degenerate box at the end of the previous character.
                val x = quads[quadCount - 2]
                val y = quads[quadCount - 1]
                push(x, y, x, y, x, y, x, y)
            }
        }
        curStart = sb.length
        l = Float.MAX_VALUE; t = Float.MAX_VALUE; r = -Float.MAX_VALUE; b = -Float.MAX_VALUE
        curBase = Float.NaN; curEm = Float.NaN
    }

    fun addChar(
        codePoint: Int,
        ulx: Float, uly: Float, urx: Float, ury: Float,
        llx: Float, lly: Float, lrx: Float, lry: Float,
        baseline: Float = Float.NaN, em: Float = Float.NaN,
    ) {
        if (codePoint < 0x20 || codePoint == 0x7F || codePoint in 0xD800..0xDFFF || codePoint > 0x10FFFF) return
        sb.appendCodePoint(codePoint)
        // the largest letters of the line say where it stands (superscripts and subscripts are smaller)
        if (!baseline.isNaN() && !em.isNaN() && (curEm.isNaN() || em > curEm)) {
            curBase = baseline
            curEm = em
        }
        repeat(Character.charCount(codePoint)) { push(ulx, uly, urx, ury, llx, lly, lrx, lry) }
        l = min(l, min(min(ulx, urx), min(llx, lrx)))
        r = max(r, max(max(ulx, urx), max(llx, lrx)))
        t = min(t, min(min(uly, ury), min(lly, lry)))
        b = max(b, max(max(uly, ury), max(lly, lry)))
    }

    fun endLine() {
        if (sb.length == curStart) { // no characters: drop the separator written for it
            sb.setLength(sepStart)
            quadCount = sepQuads
            return
        }
        lineStart.add(curStart)
        lineEnd.add(sb.length)
        lineBlock.add(block)
        lineBox.add(l); lineBox.add(t); lineBox.add(r); lineBox.add(b)
        lineBase.add(curBase); lineEm.add(curEm)
        blockHasLine = true
    }

    fun build(): PageText = PageText(
        page, sb.toString(), quads.copyOf(quadCount),
        lineStart.toIntArray(), lineEnd.toIntArray(), lineBlock.toIntArray(), lineBox.toFloatArray(),
        lineBase.toFloatArray(), lineEm.toFloatArray(),
    )

    private fun push(vararg v: Float) {
        if (quadCount + 8 > quads.size) quads = quads.copyOf(quads.size * 2)
        for (x in v) quads[quadCount++] = x
    }
}
