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

    /**
     * The records a note block shows: its own, the marks inside it or sharing its text, and for a list those of its items.
     */
    fun shownIn(all: List<Annotation>, blockId: String): List<String> {
        val live = all.filter { !it.deleted }
        val a = live.firstOrNull { it.id == blockId } ?: return emptyList()
        val ids = LinkedHashSet<String>()
        ids.add(a.id)
        val hosts = if (a.kind == "list") live.filter { x -> a.items.any { it.ref == x.id } } else listOf(a)
        for (h in hosts) Merge.pieces(h, live).forEach { ids.add(it.id) }
        if (a.mark.isNotEmpty()) Merge.groupOf(a, live)?.takeIf { it.head.id == a.id }?.members?.forEach { ids.add(it.id) }
        return ids.toList()
    }

    /**
     * Deletes everything a note block shows (see [shownIn]): "delete this" on a row of the note must not bring the same text
     * back as the block of a mark that was inside it.
     */
    fun deleteBlock(all: List<Annotation>, blockId: String, by: String, at: String = Ids.now()): List<Annotation> {
        var current = all
        val changed = LinkedHashMap<String, Annotation>()
        for (id in shownIn(all, blockId)) {
            for (c in delete(current, id, by, at)) changed[c.id] = c
            current = current.map { changed[it.id] ?: it }
        }
        return changed.values.toList()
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
     * Changes the colour (`#rrggbb`), the strength (percent) and / or the [type] of a mark. Null leaves a field alone; a
     * colour that is not `#rrggbb` or a type that is not a mark type is ignored. A new type keeps colour and strength, except
     * that a strength still at the default of the old type moves to the default of the new one (a 65 % highlight becomes a
     * solid underline). [inNote] says whether the new type goes into the note (default: as the type does by default).
     * The mark is written into the PDF again. Returns nothing when nothing would change.
     */
    fun style(
        all: List<Annotation>, id: String, by: String, at: String = Ids.now(),
        color: String? = null, opacity: Int? = null, type: String? = null, inNote: Boolean? = null,
    ): List<Annotation> {
        val a = all.firstOrNull { it.id == id && !it.deleted && it.kind == "extract" && it.mark in Marks.types } ?: return emptyList()
        val newType = type?.takeIf { it in Marks.types } ?: a.mark
        val typeChanged = newType != a.mark
        val newColor = color?.trim()?.lowercase()?.takeIf { Marks.colorList(it).isNotEmpty() } ?: a.color
        var newOpacity = opacity?.coerceIn(5, 100) ?: a.opacity
        if (typeChanged && opacity == null && a.opacity > 0 && a.opacity == Marks.defaultOpacity(a.mark)) {
            newOpacity = Marks.defaultOpacity(newType)
        }
        val newInNote = if (typeChanged) inNote ?: Marks.inNoteByDefault(newType) else a.inNote
        if (newColor == a.color && newOpacity == a.opacity && !typeChanged && newInNote == a.inNote) return emptyList()
        return listOf(a.copy(mark = newType, color = newColor, opacity = newOpacity, inNote = newInNote, pdf = "pending", rev = a.next(by, at)))
    }

    /**
     * Moves the ends of a mark or an extract: [anchor] is its new extent, on one page or over several (a handle was dragged).
     * Type, colour, strength, role and comment stay; a mark is written into the PDF again; the lists that hold an item come
     * along so their block is written anew. Returns nothing when the extent is unchanged, the new text is blank, or [id]
     * is not a live extract or mark.
     */
    fun resize(all: List<Annotation>, id: String, by: String, at: String = Ids.now(), anchor: Anchor): List<Annotation> {
        val live = all.filter { !it.deleted }
        val a = live.firstOrNull { it.id == id && it.kind == "extract" } ?: return emptyList()
        val old = a.anchor ?: return emptyList()
        if (anchor.quote.exact.isBlank() || anchor.quads.size < 8) return emptyList()
        if (anchor.sameSpot(old)) return emptyList()
        val out = arrayListOf(a.copy(anchor = anchor, pdf = if (a.mark in Marks.types) "pending" else a.pdf, rev = a.next(by, at)))
        if (a.role == "item") live.filter { it.kind == "list" && it.items.any { i -> i.ref == id } }.forEach { out.add(it.copy(rev = it.next(by, at))) }
        return out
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
