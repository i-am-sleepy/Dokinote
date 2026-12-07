package app.dokinote.annot

import kotlin.math.abs

/**
 * Marks that lie inside an extract are shown inside that extract's text in the note (`==like this==`) instead of as blocks
 * of their own, whichever of the two was made first. A mark stays a block of its own when it is not inside one extract of the
 * same note, when it has a comment (the comment would be lost), when its text cannot be found in the extract, or when it
 * overlaps a mark that already took that place. Pure functions of the records, so notes can always be rebuilt from the sidecar.
 */
object Merge {
    /** A mark shown inside its host: characters [from, to) of the host's quote text. */
    class Piece(val id: String, val from: Int, val to: Int, val type: String)

    private fun isMark(m: Annotation) = m.kind == "extract" && m.mark in Marks.types && m.anchor != null

    private fun mergeable(m: Annotation) = isMark(m) && !m.deleted && m.inNote && m.note.isBlank()

    private fun isHost(h: Annotation) = h.kind == "extract" && h.mark.isEmpty() && !h.deleted && h.anchor != null

    /** Same document, page and note, and [m]'s range lies inside [h]'s. */
    private fun inside(m: Annotation, h: Annotation): Boolean {
        val ma = m.anchor ?: return false
        val ha = h.anchor ?: return false
        return m.id != h.id && m.doc == h.doc && m.topic == h.topic && ma.page == ha.page && ma.start >= ha.start && ma.end <= ha.end
    }

    /** Where [needle] sits in [text]: the occurrence nearest to [hint] (the offset the page positions suggest). */
    private fun locate(text: String, needle: String, hint: Int): Int? {
        if (needle.isEmpty()) return null
        var best = -1
        var at = text.indexOf(needle)
        var n = 0
        while (at >= 0 && n < 64) {
            if (best < 0 || abs(at - hint) < abs(best - hint)) best = at
            at = text.indexOf(needle, at + 1)
            n++
        }
        return if (best >= 0) best else null
    }

    /** The marks shown inside [host]'s text, in text order and without overlaps. Empty when [host] is not a plain extract. */
    fun pieces(host: Annotation, all: Collection<Annotation>): List<Piece> {
        if (!isHost(host)) return emptyList()
        val ha = host.anchor ?: return emptyList()
        val text = ha.quote.exact
        val found = ArrayList<Piece>()
        for (m in all) {
            if (!mergeable(m) || !inside(m, host)) continue
            val ma = m.anchor ?: continue
            val needle = ma.quote.exact.trim()
            val at = locate(text, needle, ma.start - ha.start) ?: continue
            found.add(Piece(m.id, at, at + needle.length, m.mark))
        }
        found.sortWith(compareBy<Piece>({ it.from }, { -it.to }, { it.id }))
        val out = ArrayList<Piece>()
        for (p in found) {
            val last = out.lastOrNull()
            // Overlapping pieces cannot be nested in Markdown (inline code shows its text as it is), so the later one keeps its
            // own block; two touching pieces of one kind would run together (`==a====b==`).
            if (last == null || p.from > last.to || (p.from == last.to && p.type != last.type)) out.add(p)
        }
        return out
    }

    /** The extract that shows [mark] inside its text, or null when the mark has a block of its own. */
    fun hostOf(mark: Annotation, all: Collection<Annotation>): Annotation? {
        if (!mergeable(mark)) return null
        return all.filter { isHost(it) && inside(mark, it) }.sortedBy { it.id }
            .firstOrNull { h -> pieces(h, all).any { it.id == mark.id } }
    }

    /**
     * The records, besides [changed], whose note block can look different now: for a changed mark the extracts around it
     * (and the lists that hold them), for a changed extract the marks inside it (they gain or lose a block of their own).
     * [all] is the sidecar after the change.
     */
    fun affected(changed: Collection<Annotation>, all: Collection<Annotation>): List<Annotation> {
        val have = changed.mapTo(HashSet()) { it.id }
        val out = LinkedHashMap<String, Annotation>()
        fun add(a: Annotation) {
            if (a.id !in have) out.putIfAbsent(a.id, a)
        }
        for (c in changed) {
            if (c.kind != "extract" || c.anchor == null) continue
            if (c.mark in Marks.types) {
                for (h in all) {
                    if (!isHost(h) || !inside(c, h)) continue
                    add(h)
                    if (h.role == "item") all.filter { it.kind == "list" && !it.deleted && it.items.any { i -> i.ref == h.id } }.forEach { add(it) }
                }
            } else {
                for (m in all) if (isMark(m) && !m.deleted && inside(m, c)) add(m)
            }
        }
        return out.values.toList()
    }

    /** The id of the note block that shows [a]: its list for a list item, its host for a mark inside an extract, else [a] itself. */
    fun blockOf(a: Annotation, extracts: Collection<Annotation>, lists: Collection<Annotation>): String {
        val src = if (a.mark.isNotEmpty()) hostOf(a, extracts) ?: a else a
        return lists.firstOrNull { l -> !l.deleted && l.items.any { it.ref == src.id } }?.id ?: src.id
    }
}
