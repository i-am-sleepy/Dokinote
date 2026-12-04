package app.dokinote.annot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EditsTest {
    private val doc = "doc-1"
    private fun ex(id: String, role: String = "paragraph", note: String = "") = Annotation(
        id = id, doc = doc, kind = "extract", role = role, note = note,
        anchor = Anchor(1, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f), Quote("t$id"), 0, 3),
        rev = Rev(1, "t", "dev"),
    )
    private fun at(page: Int) = Anchor(page, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f), Quote("t"), 0, 3)
    private fun list(id: String, vararg refs: String) = Annotation(
        id = id, doc = doc, kind = "list", items = refs.map { ListItem(it) }, rev = Rev(1, "t", "dev"),
    )

    @Test
    fun deletingAPlainExtractMarksItGone() {
        val out = Edits.delete(listOf(ex("a"), ex("b")), "a", "me", "t2")
        assertEquals(listOf("a"), out.map { it.id })
        assertTrue(out[0].deleted)
        assertEquals(2, out[0].rev.n)
        assertEquals("me", out[0].rev.by)
    }

    @Test
    fun deletingAListTakesItsItemsAndDeletingTheLastItemTakesTheList() {
        val all = listOf(ex("a", "item"), ex("b", "item"), ex("c"), list("L", "a", "b"))
        val whole = Edits.delete(all, "L", "me").associateBy { it.id }
        assertEquals(setOf("L", "a", "b"), whole.keys)
        assertTrue(whole.values.all { it.deleted })
        val one = Edits.delete(all, "a", "me").associateBy { it.id }
        assertEquals(setOf("a", "L"), one.keys)
        assertTrue(one.getValue("a").deleted)
        assertEquals(listOf("b"), one.getValue("L").items.map { it.ref })
        assertTrue(!one.getValue("L").deleted)
        val both = Edits.delete(listOf(ex("a", "item"), list("L", "a")), "a", "me").associateBy { it.id }
        assertTrue(both.getValue("L").deleted)
    }

    @Test
    fun deletedOrUnknownRecordsAreIgnoredAndClearTakesAllLive() {
        val gone = ex("a").copy(deleted = true)
        assertEquals(emptyList(), Edits.delete(listOf(gone), "a", "me"))
        assertEquals(emptyList(), Edits.delete(listOf(ex("a")), "zzz", "me"))
        val all = listOf(gone, ex("b"), list("L", "c"), ex("c", "item"))
        assertEquals(setOf("b", "L", "c"), Edits.deleteAll(all, "me").map { it.id }.toSet())
    }

    @Test
    fun editChangesCommentRoleAndItemLevel() {
        val all = listOf(ex("a", note = "x"), ex("i", "item"), list("L", "i"))
        val e = Edits.edit(all, "a", "me", note = "y", role = "quote").single()
        assertEquals("y", e.note)
        assertEquals("quote", e.role)
        assertEquals(2, e.rev.n)
        assertEquals(emptyList(), Edits.edit(all, "a", "me", note = "x"))
        assertEquals("paragraph", Edits.edit(all, "a", "me", role = "item", note = "z").single().role) // never becomes an item
        val l = Edits.edit(all, "i", "me", note = "c", level = 2).single()
        assertEquals("L", l.id)
        assertEquals(ListItem("i", 2, "c"), l.items.single())
    }

    @Test
    fun styleAndNoNotesRoundTripThroughJson() {
        val l = list("L", "a").copy(style = "flow", title = "T")
        assertEquals("flow", Annotation.fromJsonText(l.toJsonText()).style)
        assertEquals("", Annotation.fromJsonText(list("M", "a").toJsonText()).style)
        val d = DocRecord("d", "T", "fp", 3, noNotes = true)
        assertTrue(DocRecord.fromJson(Json.parseObject(d.toJsonText())).noNotes)
        assertEquals(false, DocRecord.fromJson(Json.parseObject(DocRecord("d", "T", "fp", 3).toJsonText())).noNotes)
    }

    @Test
    fun topicAssignmentAndTopicRecordRoundTrip() {
        val a = ex("a").copy(topic = "t1")
        assertEquals("t1", Annotation.fromJsonText(a.toJsonText()).topic)
        assertEquals("", Annotation.fromJsonText(ex("b").toJsonText()).topic)
        assertTrue(a.contentHash() != ex("a").contentHash())
        val t = TopicRecord("t1", "Edema", "PDF Notes/Edema.md", extra = mapOf("future" to "x"))
        val back = TopicRecord.fromJson(Json.parseObject(t.toJsonText()))
        assertEquals(t.copy(createdAt = back.createdAt), back)
        assertEquals("x", back.extra["future"])
    }

    @Test
    fun appendModePutsNewBlocksAfterTheLastOne() {
        var note = NoteMarkdown.newTopicNote("T", "t1")
        note = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(ex("late").copy(anchor = at(90))), true).text
        note = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(ex("early").copy(anchor = at(2))), true).text
        assertEquals(listOf("late", "early"), NoteMarkdown.parseBlocks(note).map { it.id })
        val reading = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(ex("mid").copy(anchor = at(50)))).text
        // without append, a block goes before the first block that is later in the PDF
        assertEquals(listOf("mid", "late", "early"), NoteMarkdown.parseBlocks(reading).map { it.id })
    }

    @Test
    fun renameAndMoveChangeAListsTitleAndOrder() {
        val all = listOf(list("L", "a", "b", "c").copy(title = "Old"), ex("a", "item"), ex("b", "item"), ex("c", "item"))
        val r = Edits.rename(all, "L", "  New  ", "me").single()
        assertEquals("New", r.title)
        assertEquals(2, r.rev.n)
        assertEquals(emptyList(), Edits.rename(all, "L", "Old", "me"))
        assertEquals(emptyList(), Edits.rename(all, "a", "x", "me")) // not a list
        assertEquals(listOf("b", "a", "c"), Edits.move(all, "L", "a", 1, "me").single().items.map { it.ref })
        assertEquals(listOf("a", "c", "b"), Edits.move(all, "L", "c", -1, "me").single().items.map { it.ref })
        assertEquals(emptyList(), Edits.move(all, "L", "a", -1, "me")) // already first
        assertEquals(emptyList(), Edits.move(all, "L", "c", 1, "me")) // already last
        assertEquals(emptyList(), Edits.move(all, "L", "zzz", 1, "me"))
    }
}
