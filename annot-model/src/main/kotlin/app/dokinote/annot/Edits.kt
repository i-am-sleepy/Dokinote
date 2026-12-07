package app.dokinote.annot

/**
 * Changes to the records of one document, as the list of records to write. Nothing is removed from the vault: a deleted
 * record gets `deleted = true` and a new revision, so the history keeps it.
 */
object Edits {
    private fun gone(a: Annotation, by: String, at: String) = a.copy(deleted = true, rev = a.next(by, at))

    /** Makes [id] disappear: a list takes its items with it; an item leaves its list (an emptied list goes too). */
    fun delete(all: List<Annotation>, id: String, by: String, at: String = Ids.now()): List<Annotation> {
        val live = all.filter { !it.deleted }
        val target = live.firstOrNull { it.id == id } ?: return emptyList()
        val out = ArrayList<Annotation>()
        out.add(gone(target, by, at))
        if (target.kind == "list") {
            val refs = target.items.map { it.ref }.toSet()
            live.filter { it.kind == "extract" && it.id in refs }.forEach { out.add(gone(it, by, at)) }
        } else if (target.role == "item") {
            for (l in live) {
                if (l.kind != "list" || l.items.none { it.ref == id }) continue
                val rest = l.items.filter { it.ref != id }
                out.add(if (rest.isEmpty()) gone(l, by, at) else l.copy(items = rest, rev = l.next(by, at)))
            }
        }
        return out
    }

    /** Everything live in the document. */
    fun deleteAll(all: List<Annotation>, by: String, at: String = Ids.now()): List<Annotation> =
        all.filter { !it.deleted }.map { gone(it, by, at) }

    /**
     * Changes the comment (and the role of a plain extract, or the nesting level of a list item). Null leaves a field
     * alone. Returns nothing when nothing would change.
     */
    fun edit(
        all: List<Annotation>, id: String, by: String, at: String = Ids.now(),
        role: String? = null, note: String? = null, level: Int? = null,
    ): List<Annotation> {
        val live = all.filter { !it.deleted }
        val a = live.firstOrNull { it.id == id && it.kind == "extract" } ?: return emptyList()
        if (a.role == "item") {
            val out = ArrayList<Annotation>()
            for (l in live) {
                if (l.kind != "list" || l.items.none { it.ref == id }) continue
                val items = l.items.map { i ->
                    if (i.ref == id) i.copy(note = note ?: i.note, level = (level ?: i.level).coerceIn(0, 8)) else i
                }
                if (items != l.items) out.add(l.copy(items = items, rev = l.next(by, at)))
            }
            return out
        }
        val newRole = if (a.mark.isNotEmpty()) a.role else role?.takeIf { it != "item" } ?: a.role // a mark stays a paragraph
        val newNote = note ?: a.note
        if (newRole == a.role && newNote == a.note) return emptyList()
        // A mark carries its comment into the PDF, so a changed comment has to be written there again.
        return listOf(a.copy(role = newRole, note = newNote, pdf = if (a.mark.isNotEmpty()) "pending" else a.pdf, rev = a.next(by, at)))
    }

    /**
     * Changes the colour (`#rrggbb`) and / or the strength (percent) of a mark. Null leaves a field alone; a colour that is
     * not `#rrggbb` is ignored. The mark is written into the PDF again. Returns nothing when nothing would change.
     */
    fun style(
        all: List<Annotation>, id: String, by: String, at: String = Ids.now(),
        color: String? = null, opacity: Int? = null,
    ): List<Annotation> {
        val a = all.firstOrNull { it.id == id && !it.deleted && it.kind == "extract" && it.mark in Marks.types } ?: return emptyList()
        val newColor = color?.trim()?.lowercase()?.takeIf { Marks.colorList(it).isNotEmpty() } ?: a.color
        val newOpacity = opacity?.coerceIn(5, 100) ?: a.opacity
        if (newColor == a.color && newOpacity == a.opacity) return emptyList()
        return listOf(a.copy(color = newColor, opacity = newOpacity, pdf = "pending", rev = a.next(by, at)))
    }

    /** Gives a list, line or flow a new title. Returns nothing when it is unchanged or [id] is not a live list. */
    fun rename(all: List<Annotation>, id: String, title: String, by: String, at: String = Ids.now()): List<Annotation> {
        val l = all.firstOrNull { it.id == id && it.kind == "list" && !it.deleted } ?: return emptyList()
        val t = title.trim()
        if (t == l.title) return emptyList()
        return listOf(l.copy(title = t, rev = l.next(by, at)))
    }

    /** Moves the text [ref] of list [listId] by [delta] places (-1 = up). Nothing happens at either end. */
    fun move(all: List<Annotation>, listId: String, ref: String, delta: Int, by: String, at: String = Ids.now()): List<Annotation> {
        val l = all.firstOrNull { it.id == listId && it.kind == "list" && !it.deleted } ?: return emptyList()
        val from = l.items.indexOfFirst { it.ref == ref }
        val to = from + delta
        if (from < 0 || to < 0 || to >= l.items.size || delta == 0) return emptyList()
        val items = l.items.toMutableList()
        items.add(to, items.removeAt(from))
        return listOf(l.copy(items = items, rev = l.next(by, at)))
    }
}
