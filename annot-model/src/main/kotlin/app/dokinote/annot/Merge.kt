package app.dokinote.annot

import kotlin.math.abs

/**
 * Marks that lie inside an extract are shown inside that extract's text in the note (`==like this==`) instead of as blocks
 * of their own, whichever of the two was made first; marks that overlap each other are nested (`==a <u>b</u>==`). Marks that
 * are in no extract but share text with each other (an underline over a highlight) form a [Group]: one block with the
 * combined text, held by the first of them. A mark stays a block of its own when it is not inside one extract of the same note,
 * when it has a comment (the comment would be lost), or when its text cannot be found. Pure functions of the records, so notes
 * can always be rebuilt from the sidecar.
 */
object Merge {
    /** A mark shown inside its host: characters [from, to) of the host's quote text. */
    class Piece(val id: String, val from: Int, val to: Int, val type: String)

    // A passage over a page break is never merged (the offsets here are those of one page): it keeps its own block.
    private fun isMark(m: Annotation) = m.kind == "extract" && m.mark in Marks.types && m.anchor != null && m.anchor.more.isEmpty()

    private fun mergeable(m: Annotation) = isMark(m) && !m.deleted && m.inNote && m.note.isBlank()

    private fun isHost(h: Annotation) = h.kind == "extract" && h.mark.isEmpty() && !h.deleted && h.anchor != null && h.anchor.more.isEmpty()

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

    /** Marks of [marks] found in [text], which begins at page offset [base]: in text order; they may overlap (the note nests them). */
    private fun piecesIn(text: String, base: Int, marks: Collection<Annotation>): List<Piece> {
        val found = ArrayList<Piece>()
        for (m in marks) {
            val ma = m.anchor ?: continue
            val needle = ma.quote.exact.trim()
            val at = locate(text, needle, ma.start - base) ?: continue
            found.add(Piece(m.id, at, at + needle.length, m.mark))
        }
        found.sortWith(compareBy<Piece>({ it.from }, { -it.to }, { it.id }))
        return found
    }

    /** The marks shown inside [host]'s text, in text order (overlapping ones nest). Empty when [host] is not a plain extract. */
    fun pieces(host: Annotation, all: Collection<Annotation>): List<Piece> {
        if (!isHost(host)) return emptyList()
        val ha = host.anchor ?: return emptyList()
        return piecesIn(ha.quote.exact, ha.start, all.filter { mergeable(it) && inside(it, host) })
    }

    /** Marks that share text with each other and lie in no extract: shown as one block, [head]'s, with [text] combined from all of them. */
    class Group(val head: Annotation, val members: List<Annotation>, val text: String, val pieces: List<Piece>)

    private fun overlaps(a: Annotation, b: Annotation): Boolean {
        val x = a.anchor ?: return false
        val y = b.anchor ?: return false
        return x.start < y.end && y.start < x.end
    }

    private fun sameSpot(a: Annotation, b: Annotation) = a.doc == b.doc && a.topic == b.topic && a.anchor?.page == b.anchor?.page

    /**
     * How many characters the end of [text] and the start of [next] share, judged by where the page offsets say they should
     * overlap ([expect]); null when they do not line up (the prose of the two differs).
     */
    private fun shared(text: String, next: String, expect: Int): Int? {
        var best = -1
        for (k in 1..minOf(text.length, next.length)) {
            if (!text.endsWith(next.substring(0, k))) continue
            if (best < 0 || abs(k - expect) < abs(best - expect)) best = k
        }
        return if (best >= 0 && abs(best - expect) <= 3 + expect / 4) best else null
    }

    /**
     * The group that shows [mark], or null when [mark] is not in one (it is alone, in an extract, or cannot be combined).
     * The group is the marks overlapping [mark] (and each other, transitively) that are not in an extract either; they are
     * combined from the first one on, a mark whose text does not line up with the combined text keeps a block of its own.
     */
    fun groupOf(mark: Annotation, all: Collection<Annotation>): Group? {
        if (!mergeable(mark) || hostOf(mark, all) != null) return null
        val pool = all.filter { mergeable(it) && sameSpot(it, mark) && hostOf(it, all) == null }
        val cluster = LinkedHashMap<String, Annotation>()
        cluster[mark.id] = pool.firstOrNull { it.id == mark.id } ?: mark
        var grew = true
        while (grew) {
            grew = false
            for (m in pool) if (m.id !in cluster && cluster.values.any { overlaps(it, m) }) {
                cluster[m.id] = m
                grew = true
            }
        }
        if (cluster.size < 2) return null
        val sorted = cluster.values.sortedWith(compareBy({ it.anchor?.start ?: 0 }, { it.id }))
        val base = sorted.first()
        val ba = base.anchor ?: return null
        var text = ba.quote.exact.trim()
        var end = ba.end
        val members = arrayListOf(base)
        for (m in sorted.drop(1)) {
            val ma = m.anchor ?: continue
            val t = ma.quote.exact.trim()
            if (t.isEmpty() || ma.start >= end) continue // shares nothing with the combined text
            var next = text
            if (ma.end > end) {
                val k = shared(text, t, end - ma.start) ?: continue
                next = text + t.substring(k)
            }
            if (locate(next, t, ma.start - ba.start) == null) continue
            text = next
            end = maxOf(end, ma.end)
            members.add(m)
        }
        if (members.size < 2 || members.none { it.id == mark.id }) return null
        return Group(base, members, text, piecesIn(text, ba.start, members))
    }

    /** Whether [m] is shown inside another block: an extract's, or the head of its group. */
    fun isAbsorbed(m: Annotation, all: Collection<Annotation>): Boolean =
        hostOf(m, all) != null || groupOf(m, all)?.let { it.head.id != m.id } == true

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
                // the marks it shares text with (their group, and which of them holds it, can change)
                for (m in all) if (isMark(m) && !m.deleted && sameSpot(m, c) && overlaps(m, c)) add(m)
            } else {
                for (m in all) if (isMark(m) && !m.deleted && inside(m, c)) {
                    add(m)
                    for (o in all) if (isMark(o) && !o.deleted && sameSpot(o, m) && overlaps(o, m)) add(o)
                }
            }
        }
        return out.values.toList()
    }

    /** The id of the note block that shows [a]: its list for a list item, its host (or group head) for a mark shown inside another block, else [a] itself. */
    fun blockOf(a: Annotation, extracts: Collection<Annotation>, lists: Collection<Annotation>): String {
        val src = if (a.mark.isNotEmpty()) hostOf(a, extracts) ?: groupOf(a, extracts)?.head ?: a else a
        return lists.firstOrNull { l -> !l.deleted && l.items.any { it.ref == src.id } }?.id ?: src.id
    }
}
