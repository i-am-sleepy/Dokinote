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
    private val OTHER = Regex("^(?:\\((?:[a-zA-Z]|[ivxlcIVXLC]{1,5}|\\d{1,3})\\)\\s*|(?:[a-z]|[ivx]{1,4})[.)]\\s+|[A-Z]\\)\\s+)")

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

    /**
     * The list in [span], or null when it is not one: at least two lines start with a marker. Lines without a marker that are
     * indented deeper than the item above, or that start in lower case after a line that runs to the edge of the text column,
     * continue that item; others are plain lines. An item is nested one level deeper than the item above when it starts further right.
     */
    fun detect(page: PageText, span: TextSpan): Shape? {
        val segs = page.segmentsOf(span)
        if (segs.size < 2) return null
        val markers = segs.map { markerOf(page.text.substring(it.start, it.end)) }
        if (markers.count { it != null } < 2) return null
        val tol = 0.55f * segs.map { it.height }.sorted()[segs.size / 2]
        val edge = page.textRight()
        class Draft(var marker: Marker?, var left: Float, val start: Int, var contentStart: Int, var end: Int, var right: Float) {
            val parts = ArrayList<Pair<Int, Int>>()
        }
        val drafts = ArrayList<Draft>()
        for ((i, seg) in segs.withIndex()) {
            val marker = markers[i]
            val prev = drafts.lastOrNull()
            val lower = page.text[seg.start].isLowerCase()
            if (marker == null && prev != null && prev.marker != null &&
                (seg.left > prev.left + tol || (prev.right >= edge - 2 * tol && lower))
            ) {
                prev.parts.add(seg.start to seg.end)
                prev.end = seg.end
                prev.right = seg.right
            } else if (marker == null && prev != null && prev.marker == null) {
                prev.parts.add(seg.start to seg.end) // plain lines one after another stay one line of text
                prev.end = seg.end
                prev.right = seg.right
            } else {
                val d = Draft(marker, seg.left, seg.start, if (marker != null) seg.start + marker.length else seg.start, seg.end, seg.right)
                d.parts.add(seg.start to seg.end)
                drafts.add(d)
            }
        }
        // levels: the columns of the markers, left to right
        val columns = ArrayList<Float>()
        for (d in drafts.filter { it.marker != null }.sortedBy { it.left }) if (columns.isEmpty() || d.left - columns.last() > tol) columns.add(d.left)
        val items = ArrayList<Item>()
        var previous = -1
        for (d in drafts) {
            var level = if (d.marker == null) 0 else columns.indexOfLast { it <= d.left + tol / 2 }.coerceAtLeast(0)
            level = level.coerceIn(0, previous + 1).coerceAtLeast(0)
            previous = if (d.marker == null) -1 else level
            val sb = StringBuilder()
            for ((s, e) in d.parts) {
                val seg = page.text.substring(s, e)
                if (sb.isEmpty()) sb.append(seg) else join(sb, seg)
            }
            val text = PageText.tidy(sb.toString())
            // the marker again on the cleaned text, so its length fits the text it is cut from
            items.add(Item(level, if (d.marker != null) markerOf(text) else null, text, d.start, d.contentStart.coerceAtMost(d.end), d.end))
        }
        if (items.size < 2) return null
        return Shape(items)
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
