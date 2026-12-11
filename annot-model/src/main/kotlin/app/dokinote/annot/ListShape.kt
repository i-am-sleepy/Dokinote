package app.dokinote.annot


/**
 * Lists as printed in a PDF: "1.This / 2.That", bullets, "(a)" items, nested by indentation. Finds the items in a selection,
 * so an extract can keep its lines and levels instead of becoming one flat line, and a selection can be split into the
 * items of a list.
 */
object ListShape {
    enum class Kind { ORDERED, BULLET, OTHER }

    /** The mark that starts an item as printed ([text], e.g. "1." or "•" or "(a)"); [length] counts the blanks after it too. */
    class Marker(val text: String, val kind: Kind, val length: Int, val number: Int = 0)

    private val ORDERED = Regex("^(\\d{1,3})([.)])(?!\\d)\\s*")
    private val BULLET = Regex("^(?:[•◦▪▫●○■□‣⁃∙·]\\s*|[-–—*]\\s+)")
    private val OTHER = Regex("^(?:\\((?:[a-zA-Z]|[ivxlcIVXLC]{1,5}|\\d{1,3})\\)\\s*|(?:[a-z]|[ivx]{1,4})[.)]\\s+|(?:[A-Z]|[IVXL]{2,5})[.)]\\s+)")

    /** A lone capital with a full stop ("A. Cancer", but also "E. coli"): taken for a marker only with other evidence. */
    private val WEAK = Regex("^[A-Z]\\.$")

    /** The marker that [line] starts with, or null. A decimal ("3.14") and a section number ("3.4.1") are not markers. */
    fun markerOf(line: String): Marker? {
        ORDERED.find(line)?.let { return Marker(it.groupValues[1] + it.groupValues[2], Kind.ORDERED, it.value.length, it.groupValues[1].toInt()) }
        BULLET.find(line)?.let { return Marker(it.value.trim(), Kind.BULLET, it.value.length) }
        OTHER.find(line)?.let { return Marker(it.value.trim(), Kind.OTHER, it.value.length) }
        return null
    }

    /**
     * One item. [text] is what was printed, marker included, wrapped lines joined; [start]..[end] is its range in the page
     * text, and [contentStart] where the text after the marker begins. [marker] is null for a plain line (no marker).
     */
    class Item(val level: Int, val marker: Marker?, val text: String, val start: Int, val contentStart: Int, val end: Int) {
        /** The text without its marker. */
        val content: String get() = if (marker == null) text else text.substring(marker.length.coerceAtMost(text.length))
    }

    class Shape(val items: List<Item>) {
        /** The items as running text: one space between them. */
        val prose: String get() = items.joinToString(" ") { it.text }

        /** The items one per line, a tab for each level of nesting (what [Quote.layout] holds). */
        val layout: String get() = items.joinToString("\n") { "\t".repeat(it.level) + it.text }
    }

    /** The list in [span], or null when it is not one (see [detectAll]). */
    fun detect(page: PageText, span: TextSpan): Shape? = detectAll(listOf(page to span))?.first()

    private class Draft(
        var marker: Marker?, val left: Float, val contentLeft: Float, val column: Int, val start: Int, val contentStart: Int,
        var end: Int, var right: Float,
    ) {
        val parts = ArrayList<Pair<Int, Int>>()
        var style = ""
        var level = 0
    }

    /**
     * The list in a selection, one [Shape] for each of its [pieces] (one per page), or null when it is not a list: at least
     * two lines start with a marker. Lines without a marker that are indented deeper than the item above, or that start in
     * lower case after a line that runs to the edge of the text column, continue that item; others are plain lines.
     * Nesting comes from the indentation within a column, and is carried from one column or page to the next by the kind of
     * marker (I. then A. then 1. then a)), so a page break or a running header in between does not flatten the list.
     */
    fun detectAll(pieces: List<Pair<PageText, TextSpan>>): List<Shape>? {
        val segs = pieces.map { (page, span) -> page.segmentsOf(span) }
        if (segs.sumOf { it.size } < 2) return null
        val markers = pieces.mapIndexed { k, (page, _) -> segs[k].map { markerOf(page.text.substring(it.start, it.end)) }.toMutableList() }
        val heights = segs.flatten().map { it.height }.sorted()
        val tol = 0.55f * heights[heights.size / 2]
        dropDoubtful(pieces, segs, markers, tol)
        if (markers.sumOf { list -> list.count { it != null } } < 2) return null

        var column = 0
        val drafts = pieces.mapIndexed { k, (page, _) ->
            if (k > 0) column++
            val edge = page.textRight()
            val out = ArrayList<Draft>()
            var before: PageText.Segment? = null
            for ((i, seg) in segs[k].withIndex()) {
                // a new column of the same page: the lines go back up, or jump far to the side
                before?.let { if (seg.top < it.top - it.height || seg.left - it.left > 0.3f) column++ }
                before = seg
                val marker = markers[k][i]
                val prev = out.lastOrNull()?.takeIf { it.column == column }
                val lower = page.text[seg.start].isLowerCase()
                val continues = marker == null && prev != null &&
                    (prev.marker == null || seg.left > prev.left + tol || (prev.right >= edge - 2 * tol && lower))
                if (continues && prev != null) {
                    prev.parts.add(seg.start to seg.end)
                    prev.end = seg.end
                    prev.right = seg.right
                } else {
                    val contentStart = if (marker != null) (seg.start + marker.length).coerceAtMost(seg.end) else seg.start
                    val contentLeft = if (contentStart < seg.end) page.leftOf(contentStart) else seg.left
                    val d = Draft(marker, seg.left, contentLeft, column, seg.start, contentStart, seg.end, seg.right)
                    d.parts.add(seg.start to seg.end)
                    out.add(d)
                }
            }
            out
        }
        assignLevels(drafts.flatten(), tol)

        val shapes = pieces.mapIndexed { k, (page, _) ->
            Shape(drafts[k].map { d ->
                val sb = StringBuilder()
                for ((s, e) in d.parts) {
                    val seg = page.text.substring(s, e)
                    if (sb.isEmpty()) sb.append(seg) else join(sb, seg)
                }
                val text = PageText.tidy(sb.toString())
                // the marker again on the cleaned text, so its length fits the text it is cut from
                Item(d.level, if (d.marker != null) markerOf(text) else null, text, d.start, d.contentStart.coerceAtMost(d.end), d.end)
            })
        }
        if (shapes.sumOf { it.items.size } < 2) return null
        return shapes
    }

    /** Takes away the lone capitals that are not markers: no neighbouring letter, and the line above runs on into them. */
    private fun dropDoubtful(
        pieces: List<Pair<PageText, TextSpan>>, segs: List<List<PageText.Segment>>, markers: List<MutableList<Marker?>>, tol: Float,
    ) {
        val capitals = markers.flatten().mapNotNull { m -> m?.text?.takeIf { it.length == 2 && it[0] in 'A'..'Z' }?.get(0) }.toSet()
        for ((k, list) in markers.withIndex()) {
            val page = pieces[k].first
            for (i in list.indices) {
                val m = list[i] ?: continue
                if (!WEAK.matches(m.text)) continue
                val c = m.text[0]
                if ((c - 1) in capitals || (c + 1) in capitals) continue
                val above = segs[k].getOrNull(i - 1) ?: continue
                val last = page.text[above.end - 1]
                if (last !in ".:;!?" && above.right >= page.blockRight(above.block) - 2 * tol && list[i - 1] == null) list[i] = null
            }
        }
    }

    /** The kind of a marker, which tells the items of one level apart from those of another. */
    private fun styleOf(m: Marker, capitals: Set<String>): String {
        val t = m.text
        if (m.kind == Kind.BULLET) return "bullet$t"
        if (m.kind == Kind.ORDERED) return "number${t.last()}"
        val core = t.trim('(', ')', '.')
        val wrap = if (t.startsWith("(")) "(" else t.takeLast(1)
        val type = when {
            core.all { it.isDigit() } -> "number"
            // "I.", "V." and "X." are numerals unless the letter before them is in the list too
            core.all { it in "IVXL" } && (core.length > 1 || (core[0] in "IVX" && (core[0] - 1).toString() !in capitals)) -> "ROMAN"
            core.all { it in "ivxl" } && (core.length > 1 || (core[0] in "ivx" && (core[0] - 1).toString() !in capitals)) -> "roman"
            core.first().isUpperCase() -> "LETTER"
            else -> "letter"
        }
        return type + wrap
    }

    /** The usual order of outline levels, for a column that shares no kind of marker with what came before. */
    private fun usualDepth(style: String): Int = when {
        style.startsWith("ROMAN") -> 0
        style.startsWith("LETTER") -> 1
        style.startsWith("number") -> if (style.endsWith("(")) 5 else 2
        style.startsWith("letter") -> if (style.endsWith("(")) 6 else 3
        style.startsWith("roman") -> 4
        else -> 7
    }

    private fun assignLevels(drafts: List<Draft>, tol: Float) {
        val items = drafts.filter { it.marker != null }
        val capitals = items.mapNotNull { d -> d.marker?.text?.trim('(', ')', '.')?.takeIf { it.length == 1 } }.toSet()
        for (d in items) d.style = styleOf(d.marker!!, capitals)
        val depth = HashMap<String, Int>() // the level each kind of marker had last
        var lastLevel = -1
        var shallowest = Int.MAX_VALUE // the usual depth of the outermost kind seen
        for (group in items.groupBy { it.column }.values) {
            // columns of indentation: items line up at their markers (bullets) or at their text (right-aligned numerals)
            val stops = ArrayList<MutableList<Draft>>()
            for (d in group.sortedBy { it.contentLeft }) {
                val stop = stops.firstOrNull { s ->
                    s.any { kotlin.math.abs(it.left - d.left) <= tol || kotlin.math.abs(it.contentLeft - d.contentLeft) <= tol }
                }
                if (stop != null) stop.add(d) else stops.add(arrayListOf(d))
            }
            for ((rank, stop) in stops.withIndex()) for (d in stop) d.level = rank
            if (lastLevel >= 0 || depth.isNotEmpty()) {
                val shifts = group.mapNotNull { d -> depth[d.style]?.let { it - d.level } }
                val first = group.first()
                val shift = shifts.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                    ?: if (usualDepth(first.style) < shallowest) depth.values.min() - 1 - first.level else lastLevel + 1 - first.level
                for (d in group) d.level += shift
            }
            for (d in group) {
                depth[d.style] = d.level
                lastLevel = d.level
                shallowest = minOf(shallowest, usualDepth(d.style))
            }
        }
        // Markdown cannot start deep or jump two levels: squeeze the levels while siblings stay siblings.
        val open = ArrayList<Pair<Int, Int>>() // (level found, level shown)
        for (d in items) {
            val raw = d.level
            while (open.isNotEmpty() && open.last().first > raw) open.removeAt(open.size - 1)
            val shown = when {
                open.isEmpty() -> 0
                open.last().first == raw -> open.last().second
                else -> open.last().second + 1
            }
            if (open.isNotEmpty() && open.last().first == raw) open.removeAt(open.size - 1)
            open.add(raw to shown)
            d.level = shown
        }
        // a plain line goes with the item after it, so that it does not flatten what follows
        var next = 0
        for (d in drafts.asReversed()) if (d.marker != null) next = d.level else d.level = next
    }

    private fun join(sb: StringBuilder, seg: String) {
        val last = sb.last()
        val hyphen = last == '-' || last == '­' || last == '‐'
        if (hyphen && sb.length >= 2 && Character.isLetter(sb[sb.length - 2]) && seg.isNotEmpty() && Character.isLowerCase(seg.first())) {
            sb.setLength(sb.length - 1)
            sb.append(seg)
        } else {
            sb.append(' ').append(seg)
        }
    }
}
