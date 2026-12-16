package app.dokinote.annot

/**
 * Page tools, pure part (no MuPDF): what a page grid edit is, how page numbers move because of it, and how the
 * reader's own data (extracts, marks, bookmarks) follows. The engine (`PdfPages`) turns a [PagePlan] into a changed
 * PDF; the grid screen builds the plan with undo / redo.
 */

/** Names of the PDFs Dokinote makes: from pages of another PDF, or as an edited copy of one that came from another app. */
object ExtractName {
    private val BAD = Regex("[\\\\/:*?\"<>|]")

    /** [docName] without its ".pdf" and without characters a file name cannot hold. */
    fun baseName(docName: String): String {
        val t = docName.trim().let { if (it.endsWith(".pdf", ignoreCase = true)) it.dropLast(4) else it }
        return t.replace(BAD, "_").trim().ifEmpty { "document" }
    }

    /** "Name (pages 3-9)" for the PDF made of [pages] (0-based) of [docName]. */
    fun stem(docName: String, pages: List<Int>): String {
        val label = PageRanges.format(pages).let { if (it.length > 40) it.take(37).trimEnd(',', ' ', '-') + "..." else it }
        return "${baseName(docName)} (page${if (pages.size == 1) "" else "s"} $label)"
    }

    /** "[stem].pdf", else "[stem] (2).pdf", "[stem] (3).pdf" ...: the first name that [taken] does not claim. */
    fun free(stem: String, taken: (String) -> Boolean): String {
        var name = "$stem.pdf"
        var i = 2
        while (taken(name)) {
            name = "$stem ($i).pdf"
            i++
        }
        return name
    }
}

/** Page ranges as a person types them: "1-5, 8, 10-" (1-based), or the words all / odd / even. */
object PageRanges {
    /**
     * The pages (0-based, ascending) the text names. Blank text names none. Null when the text is not a range list or
     * names a page that is not in 1..[count].
     */
    fun parse(text: String, count: Int): List<Int>? {
        val t = text.trim().lowercase().replace(Regex("\\s*[-\u2013\u2014]\\s*"), "-")
        if (t.isEmpty()) return emptyList()
        val out = java.util.TreeSet<Int>()
        for (part in t.split(Regex("[,;\\s]+")).filter { it.isNotEmpty() }) {
            when {
                part == "all" -> for (i in 0 until count) out.add(i)
                part == "odd" -> for (i in 0 until count step 2) out.add(i)
                part == "even" -> for (i in 1 until count step 2) out.add(i)
                else -> {
                    val m = Regex("^(\\d*)-(\\d*)$").matchEntire(part)
                    if (m != null) {
                        val a = m.groupValues[1].toIntOrNull()
                        val b = m.groupValues[2].toIntOrNull()
                        if (a == null && b == null) return null
                        val from = a ?: 1
                        val to = b ?: count
                        if (from < 1 || to > count || from > to) return null
                        for (i in from..to) out.add(i - 1)
                    } else {
                        val n = part.toIntOrNull() ?: return null
                        if (n < 1 || n > count) return null
                        out.add(n - 1)
                    }
                }
            }
        }
        return out.toList()
    }

    /** "1-5, 8, 10-12" for pages (0-based). */
    fun format(pages: Collection<Int>): String {
        val sorted = pages.toSortedSet().toList()
        val parts = ArrayList<String>()
        var i = 0
        while (i < sorted.size) {
            var j = i
            while (j + 1 < sorted.size && sorted[j + 1] == sorted[j] + 1) j++
            parts.add(if (j == i) "${sorted[i] + 1}" else if (j == i + 1) "${sorted[i] + 1}, ${sorted[j] + 1}" else "${sorted[i] + 1}-${sorted[j] + 1}")
            i = j + 1
        }
        return parts.joinToString(", ")
    }
}

enum class PageTemplate { BLANK, LINED, GRID }

/** A page to make: size in points (72 per inch), ruling and background colour (`0xRRGGBB`). */
data class BlankPage(val width: Float, val height: Float, val template: PageTemplate = PageTemplate.BLANK, val rgb: Int = 0xFFFFFF) {
    /** The same page turned on its side when [landscape] differs from what it is now. */
    fun oriented(landscape: Boolean): BlankPage {
        val w = minOf(width, height)
        val h = maxOf(width, height)
        return if (landscape) copy(width = h, height = w) else copy(width = w, height = h)
    }

    companion object {
        const val A4_W = 595.28f
        const val A4_H = 841.89f
        const val A5_W = 419.53f
        const val A5_H = 595.28f
        const val LETTER_W = 612f
        const val LETTER_H = 792f
    }
}

/** Where the content of one page of the edited PDF comes from. */
sealed interface PageSource {
    /** A page of the open file (0-based). */
    data class Original(val index: Int) : PageSource

    /** A new page. */
    data class Blank(val spec: BlankPage) : PageSource

    /** A page of another PDF (0-based), copied in. */
    data class FromPdf(val file: String, val index: Int) : PageSource

    /** A picture (file path) on a page of its own. */
    data class FromImage(val file: String) : PageSource

    /** A copy of a page of the open file (0-based): what "duplicate page" makes. It stays when the page it copies is deleted. */
    data class Copy(val index: Int) : PageSource
}

/** One page of the edited PDF. [turn] is the clockwise turn in degrees (0, 90, 180, 270) added to what the page has. */
data class PageSlot(val id: Long, val source: PageSource, val turn: Int = 0)

/**
 * How the pages of a PDF are after an edit: [newIndex] gives for each old page (0-based) its new place, -1 when it was
 * removed; [turn] the clockwise degrees it was turned.
 */
class PageMap(val newIndex: IntArray, val turn: IntArray, val newCount: Int) {
    val oldCount: Int get() = newIndex.size

    /** True when no page moved, went away or was turned (pages may have been added at the end). */
    val identity: Boolean get() = newIndex.indices.all { newIndex[it] == it && turn[it] == 0 }

    /** The new 1-based page of old 1-based page [old], 0 when it was removed or is not in the file. */
    fun page(old: Int): Int = if (old in 1..newIndex.size) newIndex[old - 1] + 1 else 0

    /** The new 0-based page of old page [old] (0-based): the next page that is left when it was removed, never past the end. */
    fun nearest(old: Int): Int {
        if (newCount <= 0) return 0
        val o = old.coerceIn(0, (newIndex.size - 1).coerceAtLeast(0))
        if (newIndex.isEmpty()) return 0
        for (i in o until newIndex.size) if (newIndex[i] >= 0) return newIndex[i]
        for (i in o - 1 downTo 0) if (newIndex[i] >= 0) return newIndex[i]
        return 0
    }

    fun turnOf(old: Int): Int = if (old in 1..turn.size) turn[old - 1] else 0
}

/**
 * The pages of a PDF as the grid editor wants them, in order. Immutable: every edit returns a new plan (that is the
 * undo stack). A plan always has at least one page.
 */
class PagePlan private constructor(val slots: List<PageSlot>, private val nextId: Long) {
    val size: Int get() = slots.size

    fun indexOf(id: Long): Int = slots.indexOfFirst { it.id == id }

    /** Takes the pages out. The last page of a PDF cannot go: then the plan stays as it is. */
    fun delete(ids: Set<Long>): PagePlan {
        val rest = slots.filter { it.id !in ids }
        return if (rest.isEmpty() || rest.size == slots.size) this else PagePlan(rest, nextId)
    }

    /** Turns pages by [quarters] quarter turns clockwise (negative = anticlockwise). */
    fun rotate(ids: Set<Long>, quarters: Int): PagePlan {
        if (ids.isEmpty() || quarters % 4 == 0) return this
        return PagePlan(slots.map { if (it.id in ids) it.copy(turn = Math.floorMod(it.turn + quarters * 90, 360)) else it }, nextId)
    }

    /** Moves the pages [ids] (keeping their order) so that they stand at [to] in the list of the other pages. */
    fun moveTo(ids: Set<Long>, to: Int): PagePlan {
        val moving = slots.filter { it.id in ids }
        if (moving.isEmpty()) return this
        val rest = slots.filter { it.id !in ids }
        val at = to.coerceIn(0, rest.size)
        val next = rest.subList(0, at) + moving + rest.subList(at, rest.size)
        return if (next.map { it.id } == slots.map { it.id }) this else PagePlan(next, nextId)
    }

    /** New pages at [at] (0 = first; [size] = after the last). */
    fun insert(at: Int, sources: List<PageSource>): PagePlan {
        if (sources.isEmpty()) return this
        val made = sources.mapIndexed { i, s -> PageSlot(nextId + i, s) }
        val p = at.coerceIn(0, slots.size)
        return PagePlan(slots.subList(0, p) + made + slots.subList(p, slots.size), nextId + sources.size)
    }

    /**
     * A copy of each page in [ids], right after it and turned as it is. A copy of a page of the file is a [PageSource.Copy]
     * (a copy of a copy copies the same page); a new page (blank, from another PDF, a picture) is repeated as it is.
     * Marks, extracts and bookmarks stay with the original page.
     */
    fun duplicate(ids: Set<Long>): PagePlan {
        if (slots.none { it.id in ids }) return this
        var next = nextId
        val out = ArrayList<PageSlot>(slots.size + ids.size)
        for (s in slots) {
            out.add(s)
            if (s.id in ids) {
                val src = when (val o = s.source) {
                    is PageSource.Original -> PageSource.Copy(o.index)
                    else -> o
                }
                out.add(PageSlot(next++, src, s.turn))
            }
        }
        return PagePlan(out, next)
    }

    /** True when the plan is the file as it is. */
    fun isUntouched(count: Int): Boolean =
        slots.size == count && slots.withIndex().all { (i, s) -> s.turn == 0 && s.source == PageSource.Original(i) }

    /** The pages (0-based) of the file this plan no longer has. */
    fun removed(count: Int): Set<Int> {
        val kept = slots.mapNotNull { (it.source as? PageSource.Original)?.index }.toSet()
        return (0 until count).filter { it !in kept }.toSet()
    }

    /** True when the kept pages of the file stay in their order (then deleting and adding need no re-ordering). */
    fun keepsOrder(): Boolean {
        val idx = slots.mapNotNull { (it.source as? PageSource.Original)?.index }
        return idx.zipWithNext().all { (a, b) -> a < b }
    }

    fun map(count: Int): PageMap {
        val ni = IntArray(count) { -1 }
        val tn = IntArray(count)
        for ((pos, s) in slots.withIndex()) {
            val o = (s.source as? PageSource.Original)?.index ?: continue
            if (o in 0 until count) {
                ni[o] = pos
                tn[o] = s.turn
            }
        }
        return PageMap(ni, tn, slots.size)
    }

    /** One line for the confirm box: "Delete 3 pages, turn 2 pages, add 1 page". */
    fun describe(count: Int): String {
        val removed = removed(count).size
        val copies = slots.count { it.source is PageSource.Copy }
        val added = slots.count { it.source !is PageSource.Original && it.source !is PageSource.Copy }
        val turned = slots.count { it.turn != 0 && it.source !is PageSource.Copy }
        val moved = if (keepsOrder()) 0 else 1
        val parts = ArrayList<String>()
        if (removed > 0) parts.add("delete $removed page${if (removed == 1) "" else "s"}")
        if (turned > 0) parts.add("turn $turned page${if (turned == 1) "" else "s"}")
        if (added > 0) parts.add("add $added page${if (added == 1) "" else "s"}")
        if (copies > 0) parts.add("duplicate $copies page${if (copies == 1) "" else "s"}")
        if (moved > 0) parts.add("change the order")
        return parts.joinToString(", ").replaceFirstChar { it.uppercase() }
    }

    companion object {
        fun of(count: Int): PagePlan = PagePlan(List(count) { PageSlot(it.toLong(), PageSource.Original(it)) }, count.toLong())
    }
}

/** The plan with its undo and redo stacks. Plain state holder for the grid screen. */
class PageHistory(start: PagePlan, private val limit: Int = 100) {
    var plan: PagePlan = start
        private set
    private val undone = ArrayList<PagePlan>()
    private val redone = ArrayList<PagePlan>()

    val canUndo: Boolean get() = undone.isNotEmpty()
    val canRedo: Boolean get() = redone.isNotEmpty()

    /** Makes [next] the plan; a plan equal to the old one (same pages, same turns) is not a step. */
    fun push(next: PagePlan) {
        if (next === plan || next.slots == plan.slots) return
        undone.add(plan)
        if (undone.size > limit) undone.removeAt(0)
        redone.clear()
        plan = next
    }

    fun undo() {
        if (undone.isEmpty()) return
        redone.add(plan)
        plan = undone.removeAt(undone.lastIndex)
    }

    fun redo() {
        if (redone.isEmpty()) return
        undone.add(plan)
        plan = redone.removeAt(redone.lastIndex)
    }
}

/** What the reader's own data does when the pages of its PDF change. */
object PageRemap {
    /** One normalised point turned clockwise by [turn] degrees (the page's box turns with it). */
    private fun turnXY(x: Float, y: Float, turn: Int): Pair<Float, Float> = when (Math.floorMod(turn, 360)) {
        90 -> (1f - y) to x
        180 -> (1f - x) to (1f - y)
        270 -> y to (1f - x)
        else -> x to y
    }

    /** Page-normalised quads moved with a page turned clockwise by [turn] degrees. */
    fun turnQuads(quads: FloatArray, turn: Int): FloatArray {
        if (Math.floorMod(turn, 360) == 0) return quads
        val out = FloatArray(quads.size)
        var i = 0
        while (i + 1 < quads.size) {
            val (x, y) = turnXY(quads[i], quads[i + 1], turn)
            out[i] = x
            out[i + 1] = y
            i += 2
        }
        return out
    }

    /** The anchor on the new pages, or null when one of its pages was removed. */
    fun anchor(a: Anchor, m: PageMap): Anchor? {
        val spans = a.spans.map { s ->
            val p = m.page(s.page)
            if (p == 0) return null
            Span(p, turnQuads(s.quads, m.turnOf(s.page)), s.start, s.end)
        }
        val head = spans.first()
        return Anchor(head.page, head.quads, a.quote, head.start, head.end, spans.drop(1))
    }

    /** [moved]: records with their new pages (written again); [gone]: extracts and marks with a page that was removed. */
    class Outcome(val moved: List<Annotation>, val gone: List<Annotation>)

    fun annotations(all: List<Annotation>, m: PageMap, by: String, at: String = Ids.now()): Outcome {
        val live = all.filter { !it.deleted }
        val moved = LinkedHashMap<String, Annotation>()
        val gone = ArrayList<Annotation>()
        for (a in live) {
            val old = a.anchor ?: continue
            if (a.kind != "extract") continue
            val now = anchor(old, m)
            if (now == null) {
                gone.add(a)
                continue
            }
            val pdfPages = a.pdfPages.map { m.page(it) }.filter { it > 0 }
            val same = old.spans.map { it.page } == now.spans.map { it.page } &&
                old.spans.indices.all { old.spans[it].quads === now.spans[it].quads } && pdfPages == a.pdfPages
            if (same) continue
            moved[a.id] = a.copy(anchor = now, pdfPages = pdfPages, rev = a.next(by, at))
        }
        // A list shows the page link of its first item: when an item moves, its list is written again.
        for (l in live) {
            if (l.kind != "list" || l.id in moved) continue
            if (l.items.any { it.ref in moved }) moved[l.id] = l.copy(rev = l.next(by, at))
        }
        return Outcome(moved.values.toList(), gone)
    }

    /** Bookmarks (0-based pages) on the new pages; those on removed pages go. */
    fun bookmarks(list: List<Bookmark>, m: PageMap): List<Bookmark> =
        list.mapNotNull { b ->
            val p = m.page(b.page + 1)
            if (p == 0) null else if (p - 1 == b.page) b else b.copy(page = p - 1)
        }.sortedBy { it.page }
}
