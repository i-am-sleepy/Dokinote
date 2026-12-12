package app.dokinote.annot

/**
 * One entry of a PDF outline (table of contents). An outline is kept as a flat, depth-first list of rows with levels
 * (0 = top): a row's children are the rows after it that have a higher level, up to the next row of its own level or lower.
 *
 * [key] identifies a row while it is being edited (it never reaches the file). [num] is the PDF object number of the entry
 * when it comes from the file (0 = made here); [origPage] is the page it pointed to in the file, so that an entry whose page
 * was not touched keeps its exact destination (position on the page, zoom) when the outline is written back.
 */
data class OutlineRow(
    val key: Long,
    val title: String,
    /** 0-based page, -1 when the file's destination could not be resolved. */
    val page: Int,
    /** Position on the page, 0 (top) .. 1. */
    val y: Float,
    val level: Int,
    val num: Int = 0,
    val origPage: Int = page,
) {
    /** True when the file's own destination can be kept as it is. */
    val keepsDestination: Boolean get() = num > 0 && page == origPage
}

/** Where a new row goes relative to the selected one. */
enum class Place { AFTER, INSIDE }

/** Editing an outline: every function returns a new list and leaves its input alone. */
object OutlineOps {
    const val MAX_LEVEL = 12

    /** The index after the last descendant of the row at [i] (the end of its subtree). */
    fun end(rows: List<OutlineRow>, i: Int): Int {
        var j = i + 1
        while (j < rows.size && rows[j].level > rows[i].level) j++
        return j
    }

    fun hasChildren(rows: List<OutlineRow>, i: Int): Boolean = i + 1 < rows.size && rows[i + 1].level > rows[i].level

    /** The index of the row that holds the row at [i], or -1 for a top-level row. */
    fun parent(rows: List<OutlineRow>, i: Int): Int {
        var j = i - 1
        while (j >= 0 && rows[j].level >= rows[i].level) j--
        return j
    }

    /** Indexes of the rows to show when the rows in [collapsed] hide their children; [held] hides its children too (a row being dragged). */
    fun visible(rows: List<OutlineRow>, collapsed: Set<Long>, held: Long? = null): List<Int> {
        val out = ArrayList<Int>(rows.size)
        var hideBelow = Int.MAX_VALUE
        for (i in rows.indices) {
            val r = rows[i]
            if (r.level > hideBelow) continue
            hideBelow = Int.MAX_VALUE
            out.add(i)
            if (r.key in collapsed || r.key == held) hideBelow = r.level
        }
        return out
    }

    /** Indexes of the rows whose title holds [query] (case ignored, blanks at the ends ignored); none for an empty query. */
    fun search(rows: List<OutlineRow>, query: String): List<Int> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return rows.indices.filter { rows[it].title.contains(q, ignoreCase = true) }
    }

    /** The keys of the rows that have children (what "collapse all" collapses). */
    fun parents(rows: List<OutlineRow>): Set<Long> = rows.indices.filter { hasChildren(rows, it) }.mapTo(HashSet()) { rows[it].key }

    /** [rows] without the rows in [keys] and everything below them. */
    fun delete(rows: List<OutlineRow>, keys: Set<Long>): List<OutlineRow> {
        val out = ArrayList<OutlineRow>(rows.size)
        var i = 0
        while (i < rows.size) {
            if (rows[i].key in keys) i = end(rows, i) else out.add(rows[i++])
        }
        return out
    }

    /** Gives the row [key] a new title and page (the position on the page restarts at the top when the page changes). */
    fun edit(rows: List<OutlineRow>, key: Long, title: String, page: Int): List<OutlineRow> = rows.map {
        if (it.key != key) it else it.copy(title = title, page = page, y = if (page == it.page) it.y else 0f)
    }

    /**
     * A new row with [newKey]. With nothing selected ([selected] null) it goes to the end at the top level; otherwise after the
     * selected row's subtree on its level ([Place.AFTER]) or as the last child of the selected row ([Place.INSIDE]).
     */
    fun add(rows: List<OutlineRow>, selected: Long?, place: Place, newKey: Long, title: String, page: Int): List<OutlineRow> {
        val i = if (selected == null) -1 else rows.indexOfFirst { it.key == selected }
        val level = when {
            i < 0 -> 0
            place == Place.INSIDE -> (rows[i].level + 1).coerceAtMost(MAX_LEVEL)
            else -> rows[i].level
        }
        val at = if (i < 0) rows.size else end(rows, i)
        val made = OutlineRow(newKey, title, page, 0f, level)
        return rows.subList(0, at) + made + rows.subList(at, rows.size)
    }

    /** True when [target] is one of [keys] or lies below one of them (a row cannot move into itself). */
    fun insideOneOf(rows: List<OutlineRow>, keys: Set<Long>, target: Long): Boolean {
        var i = 0
        while (i < rows.size) {
            if (rows[i].key in keys) {
                val e = end(rows, i)
                if ((i until e).any { rows[it].key == target }) return true
                i = e
            } else i++
        }
        return false
    }

    /**
     * Moves the selected rows (each with what is below it) to the end of the children of [target], or to the end of the
     * outline when [target] is null; they keep their order and their shape. Unchanged when [target] is inside the selection.
     */
    fun moveInto(rows: List<OutlineRow>, keys: Set<Long>, target: Long?): List<OutlineRow> {
        if (keys.isEmpty()) return rows
        if (target != null && insideOneOf(rows, keys, target)) return rows
        val moved = ArrayList<List<OutlineRow>>()
        val rest = ArrayList<OutlineRow>(rows.size)
        var i = 0
        while (i < rows.size) {
            if (rows[i].key in keys) {
                val e = end(rows, i)
                moved.add(rows.subList(i, e))
                i = e
            } else rest.add(rows[i++])
        }
        if (moved.isEmpty()) return rows
        val t = if (target == null) -1 else rest.indexOfFirst { it.key == target }
        val base = if (t < 0) 0 else (rest[t].level + 1).coerceAtMost(MAX_LEVEL)
        val at = if (t < 0) rest.size else end(rest, t)
        val shifted = moved.flatMap { part ->
            val by = base - part[0].level
            part.map { it.copy(level = (it.level + by).coerceIn(0, MAX_LEVEL)) }
        }
        return rest.subList(0, at) + shifted + rest.subList(at, rest.size)
    }

    /** The key of the row next to [key] on its own level (the next one when [down], else the previous one), or null. */
    fun sibling(rows: List<OutlineRow>, key: Long, down: Boolean): Long? {
        val i = rows.indexOfFirst { it.key == key }
        if (i < 0) return null
        return if (down) {
            val e = end(rows, i)
            if (e < rows.size && rows[e].level == rows[i].level) rows[e].key else null
        } else {
            var j = i - 1
            while (j >= 0 && rows[j].level > rows[i].level) j--
            if (j >= 0 && rows[j].level == rows[i].level) rows[j].key else null
        }
    }

    /** Swaps the row [key] (with its subtree) with its neighbour on the same level. Unchanged when there is none. */
    fun swap(rows: List<OutlineRow>, key: Long, down: Boolean): List<OutlineRow> {
        val other = sibling(rows, key, down) ?: return rows
        val a = rows.indexOfFirst { it.key == key }
        val b = rows.indexOfFirst { it.key == other }
        val (first, second) = if (down) a to b else b to a
        val firstEnd = end(rows, first)
        val secondEnd = end(rows, second)
        return rows.subList(0, first) + rows.subList(second, secondEnd) + rows.subList(first, firstEnd) + rows.subList(secondEnd, rows.size)
    }

    /** The keys of the selection that no other selected row holds (moving or deleting them takes the rest along). */
    fun topmost(rows: List<OutlineRow>, keys: Set<Long>): List<Long> {
        val out = ArrayList<Long>()
        var i = 0
        while (i < rows.size) {
            if (rows[i].key in keys) {
                out.add(rows[i].key)
                i = end(rows, i)
            } else i++
        }
        return out
    }

    /** True when the levels form a proper outline: the first row is on level 0 and a level never jumps by more than one on the way down. */
    fun wellFormed(rows: List<OutlineRow>): Boolean {
        var prev = -1
        for (r in rows) {
            if (r.level < 0 || r.level > prev + 1) return false
            prev = r.level
        }
        return true
    }

    /** The row to show as "you are here" for a reader on [page]: the last row at or before it, deepest wins on a tie. */
    fun current(rows: List<OutlineRow>, page: Int): Int {
        var best = -1
        for (i in rows.indices) if (rows[i].page in 0..page) best = i
        return best
    }
}

/** A place the reader saved in a PDF. [page] is 0-based. [title] is blank until the reader names it. */
data class Bookmark(val id: String, val title: String, val page: Int, val created: Long = 0L) {
    /** What the list shows: the reader's name for it, else the page. */
    fun label(): String = title.ifBlank { "Page ${page + 1}" }
}

/** Editing a list of bookmarks. */
object BookmarkOps {
    /** The bookmark on [page], if any. */
    fun at(list: List<Bookmark>, page: Int): Bookmark? = list.firstOrNull { it.page == page }

    /** [b] added in page order (after the bookmarks of the same page). */
    fun add(list: List<Bookmark>, b: Bookmark): List<Bookmark> {
        val at = list.indexOfLast { it.page <= b.page } + 1
        return list.subList(0, at) + b + list.subList(at, list.size)
    }

    fun rename(list: List<Bookmark>, id: String, title: String): List<Bookmark> =
        list.map { if (it.id == id) it.copy(title = title.trim()) else it }

    fun remove(list: List<Bookmark>, ids: Set<String>): List<Bookmark> = list.filter { it.id !in ids }

    /** Moves the bookmark one place down (or up). */
    fun swap(list: List<Bookmark>, id: String, down: Boolean): List<Bookmark> {
        val i = list.indexOfFirst { it.id == id }
        val j = if (down) i + 1 else i - 1
        if (i < 0 || j !in list.indices) return list
        val out = list.toMutableList()
        out[i] = list[j]
        out[j] = list[i]
        return out
    }

    /** The key of the bookmark next to [id] (below it when [down]). */
    fun neighbour(list: List<Bookmark>, id: String, down: Boolean): String? {
        val i = list.indexOfFirst { it.id == id }
        return list.getOrNull(if (down) i + 1 else i - 1)?.id?.takeIf { i >= 0 }
    }
}
