package app.dokinote.annot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class PageEditTest {
    private val q = floatArrayOf(0.1f, 0.2f, 0.3f, 0.2f, 0.1f, 0.25f, 0.3f, 0.25f)

    private fun ids(p: PagePlan) = p.slots.map { (it.source as PageSource.Original).index }

    @Test
    fun rangesParseAndFormat() {
        assertEquals(listOf(0, 1, 2, 3, 4, 7, 9, 10), PageRanges.parse("1-5, 8, 10-11", 12))
        assertEquals(listOf(9, 10, 11), PageRanges.parse("10-", 12))
        assertEquals(listOf(0, 1, 2), PageRanges.parse("-3", 12))
        assertEquals(listOf(0, 1, 2), PageRanges.parse("1 - 3", 12))
        assertEquals(listOf(0, 2, 4), PageRanges.parse("odd", 5))
        assertEquals(listOf(1, 3), PageRanges.parse("even", 5))
        assertEquals(listOf(0, 1, 2), PageRanges.parse("all", 3))
        assertEquals(emptyList(), PageRanges.parse("  ", 5))
        assertNull(PageRanges.parse("0", 5))
        assertNull(PageRanges.parse("6", 5))
        assertNull(PageRanges.parse("4-2", 5))
        assertNull(PageRanges.parse("a", 5))
        assertNull(PageRanges.parse("-", 5))
        assertEquals("1-5, 8, 10, 11", PageRanges.format(listOf(0, 1, 2, 3, 4, 7, 9, 10)))
        assertEquals("1-3", PageRanges.format(setOf(2, 0, 1)))
        assertEquals("", PageRanges.format(emptyList<Int>()))
    }

    @Test
    fun deleteRotateMoveAndInsert() {
        var p = PagePlan.of(6)
        assertTrue(p.isUntouched(6))
        p = p.delete(setOf(1L, 4L))
        assertEquals(listOf(0, 2, 3, 5), ids(p))
        assertEquals(setOf(1, 4), p.removed(6))
        assertTrue(p.keepsOrder())
        p = p.rotate(setOf(2L), 1).rotate(setOf(2L), 1)
        assertEquals(180, p.slots.first { it.id == 2L }.turn)
        p = p.rotate(setOf(2L), -3) // 180 - 270 = -90 -> 270
        assertEquals(270, p.slots.first { it.id == 2L }.turn)
        // 5 goes to the front, then 0 after 3
        p = p.moveTo(setOf(5L), 0)
        assertEquals(listOf(5, 0, 2, 3), ids(p))
        assertFalse(p.keepsOrder())
        p = p.moveTo(setOf(0L), 3)
        assertEquals(listOf(5, 2, 3, 0), ids(p))
        p = p.insert(1, listOf(PageSource.Blank(BlankPage(100f, 200f))))
        assertEquals(5, p.size)
        assertTrue(p.slots[1].source is PageSource.Blank)
        assertEquals(setOf(1, 4), p.removed(6))
    }

    @Test
    fun theLastPageCannotBeDeletedAndUnchangedPlansAreNotSteps() {
        val p = PagePlan.of(2)
        assertTrue(p.delete(setOf(0L, 1L)) === p)
        val h = PageHistory(p)
        h.push(p.moveTo(setOf(0L), 0)) // same order: nothing
        assertFalse(h.canUndo)
        h.push(p.delete(setOf(0L)))
        assertEquals(1, h.plan.size)
        assertTrue(h.canUndo)
        h.undo()
        assertEquals(2, h.plan.size)
        assertTrue(h.canRedo)
        h.redo()
        assertEquals(1, h.plan.size)
        h.undo()
        h.push(p.rotate(setOf(1L), 1))
        assertFalse(h.canRedo)
    }

    @Test
    fun theMapTellsWhereOldPagesWent() {
        val p = PagePlan.of(5).delete(setOf(1L)).moveTo(setOf(4L), 0).rotate(setOf(0L), 1)
        val m = p.map(5)
        assertEquals(listOf(1, -1, 2, 3, 0), m.newIndex.toList())
        assertEquals(90, m.turnOf(1))
        assertEquals(0, m.turnOf(2))
        assertEquals(2, m.page(1))
        assertEquals(0, m.page(2))
        assertEquals(1, m.page(5))
        assertEquals(0, m.page(9))
        assertEquals(2, m.nearest(1)) // page 2 (index 1) is gone: the one after it, now at index 2
        assertEquals(4, m.newCount)
        assertFalse(m.identity)
        assertTrue(PagePlan.of(3).map(3).identity)
        // added pages at the end do not change old pages
        assertTrue(PagePlan.of(3).insert(3, listOf(PageSource.Blank(BlankPage(1f, 1f)))).map(3).identity)
        assertEquals("Delete 1 page, turn 1 page, change the order", p.describe(5))
    }

    @Test
    fun nearestWhenTheTailWasRemoved() {
        val m = PagePlan.of(5).delete(setOf(3L, 4L)).map(5)
        assertEquals(2, m.nearest(4))
        assertEquals(2, m.nearest(3))
    }

    @Test
    fun quadsTurnWithThePage() {
        // a point at the top left goes to the top right after a clockwise quarter turn
        val one = PageRemap.turnQuads(floatArrayOf(0f, 0f, 0.5f, 0.25f), 90)
        assertEquals(1f, one[0]); assertEquals(0f, one[1])
        assertEquals(0.75f, one[2]); assertEquals(0.5f, one[3])
        val half = PageRemap.turnQuads(floatArrayOf(0.2f, 0.3f), 180)
        assertEquals(0.8f, half[0], 0.0001f); assertEquals(0.7f, half[1], 0.0001f)
        val back = PageRemap.turnQuads(PageRemap.turnQuads(floatArrayOf(0.2f, 0.3f), 90), 270)
        assertEquals(0.2f, back[0], 0.0001f); assertEquals(0.3f, back[1], 0.0001f)
    }

    private fun ex(id: String, page: Int, more: List<Span> = emptyList(), role: String = "paragraph") = Annotation(
        id = id, doc = "d", kind = "extract", role = role, anchor = Anchor(page, q, Quote("t$id"), 0, 3, more),
        rev = Rev(1, "t", "dev"), pdfPages = listOf(page),
    )

    @Test
    fun annotationsFollowTheirPages() {
        val all = listOf(
            ex("a", 1), ex("b", 2), ex("c", 3), ex("i", 1, role = "item"),
            ex("span", 3, listOf(Span(4, q, 0, 3))),
            Annotation(id = "L", doc = "d", kind = "list", items = listOf(ListItem("i")), rev = Rev(1, "t", "dev")),
        )
        // page 2 deleted, page 4 to the front
        val m = PagePlan.of(4).delete(setOf(1L)).moveTo(setOf(3L), 0).map(4)
        val out = PageRemap.annotations(all, m, "me", "t2")
        assertEquals(listOf("b"), out.gone.map { it.id })
        val moved = out.moved.associateBy { it.id }
        assertEquals(setOf("a", "i", "span", "L"), moved.keys) // c stays on page 3
        assertEquals(2, moved.getValue("a").anchor!!.page)
        assertEquals(listOf(2), moved.getValue("a").pdfPages)
        assertEquals(2, moved.getValue("i").anchor!!.page)
        assertEquals(2, moved.getValue("a").rev.n)
        // a passage over a page break keeps a part on each page, now on pages 3 and 1
        assertEquals(listOf(3, 1), moved.getValue("span").anchor!!.spans.map { it.page })
        assertEquals(2, moved.getValue("L").rev.n)
    }

    @Test
    fun aPassageWithARemovedPageIsGone() {
        val a = ex("span", 2, listOf(Span(3, q, 0, 3)))
        val out = PageRemap.annotations(listOf(a), PagePlan.of(3).delete(setOf(2L)).map(3), "me")
        assertEquals(listOf("span"), out.gone.map { it.id })
        assertTrue(out.moved.isEmpty())
    }

    @Test
    fun nothingMovesWhenNothingChanged() {
        val out = PageRemap.annotations(listOf(ex("a", 1), ex("b", 2)), PagePlan.of(2).map(2), "me")
        assertTrue(out.moved.isEmpty() && out.gone.isEmpty())
    }

    @Test
    fun turnedPagesMoveTheirQuads() {
        val out = PageRemap.annotations(listOf(ex("a", 1)), PagePlan.of(1).rotate(setOf(0L), 2).map(1), "me")
        val a = out.moved.single()
        assertEquals(0.9f, a.anchor!!.quads[0], 0.0001f)
        assertEquals(0.8f, a.anchor!!.quads[1], 0.0001f)
    }

    @Test
    fun bookmarksFollow() {
        val list = listOf(Bookmark("1", "", 0), Bookmark("2", "x", 1), Bookmark("3", "", 3))
        val m = PagePlan.of(4).delete(setOf(1L)).moveTo(setOf(3L), 0).map(4)
        val out = PageRemap.bookmarks(list, m)
        assertEquals(listOf("3", "1"), out.map { it.id })
        assertEquals(listOf(0, 1), out.map { it.page })
    }

    @Test
    fun detachKeepsTheTextAndCutsTheLink() {
        val ann = ex("a", 3).copy(anchor = Anchor(3, q, Quote("Some text"), 0, 9))
        val note = NoteMarkdown.upsert("# T\n", NoteMarkdown.renderExtract(ann, listOf(ann)), false).text
        assertTrue(note.contains("dokinote://open"))
        val cut = NoteMarkdown.detach(note, "a")!!
        assertFalse(cut.contains("dokinote://open"))
        assertTrue(cut.contains("p.3 (page removed)"))
        assertTrue(cut.contains("Some text"))
        // still a managed block, not counted as edited by the user
        val b = NoteMarkdown.parseBlocks(cut).single()
        assertEquals(NoteMarkdown.bodyHash(b.body), b.hash)
        assertNull(NoteMarkdown.detach(cut.replace("Some text", "My own words"), "a")) // an edit is left alone
        assertNull(NoteMarkdown.detach(note, "zzz"))
    }

    @Test
    fun namesOfMadePdfs() {
        assertEquals("Anatomy (pages 3-9)", ExtractName.stem("Anatomy.pdf", (2..8).toList()))
        assertEquals("Anatomy (page 4)", ExtractName.stem("Anatomy.PDF", listOf(3)))
        assertEquals("a_b (pages 1, 2)", ExtractName.stem("a/b.pdf", listOf(0, 1)))
        assertEquals("document (page 1)", ExtractName.stem("  .pdf", listOf(0)))
        assertEquals("Notes", ExtractName.baseName("Notes.pdf"))
        assertEquals("Notes.v2", ExtractName.baseName("Notes.v2"))
        val taken = setOf("X.pdf", "X (2).pdf")
        assertEquals("X (3).pdf", ExtractName.free("X") { it in taken })
        assertEquals("Y.pdf", ExtractName.free("Y") { it in taken })
        val long = ExtractName.stem("Book.pdf", (0 until 200 step 2).toList())
        assertTrue(long.length < 70, long)
    }

    @Test
    fun duplicateMakesACopyRightAfterThePage() {
        val plan = PagePlan.of(4).rotate(setOf(1L), 1).duplicate(setOf(1L, 3L))
        assertEquals(6, plan.size)
        assertEquals(listOf<PageSource>(
            PageSource.Original(0), PageSource.Original(1), PageSource.Copy(1),
            PageSource.Original(2), PageSource.Original(3), PageSource.Copy(3),
        ), plan.slots.map { it.source })
        assertEquals(90, plan.slots[2].turn) // the copy shows as the page does
        assertEquals(6, plan.slots.map { it.id }.toSet().size) // every slot has its own id
        assertTrue(plan.keepsOrder())
        assertTrue(plan.removed(4).isEmpty())
        // marks and bookmarks stay with the original pages
        val map = plan.map(4)
        assertEquals(listOf(0, 1, 3, 4), (0 until 4).map { map.newIndex[it] })
        assertEquals("Turn 1 page, duplicate 2 pages", plan.describe(4))
    }

    @Test
    fun duplicateOfCopiesAndNewPagesRepeatsTheSource() {
        val blank = PageSource.Blank(BlankPage(BlankPage.A4_W, BlankPage.A4_H, PageTemplate.LINED, 0xFFFFFF))
        var plan = PagePlan.of(2).insert(1, listOf(blank))
        val blankId = plan.slots[1].id
        plan = plan.duplicate(setOf(blankId))
        assertEquals(listOf<PageSource>(PageSource.Original(0), blank, blank, PageSource.Original(1)), plan.slots.map { it.source })
        plan = plan.duplicate(setOf(plan.slots[0].id))
        val copyId = plan.slots[1].id
        plan = plan.duplicate(setOf(copyId))
        assertEquals(listOf(PageSource.Original(0), PageSource.Copy(0), PageSource.Copy(0)), plan.slots.take(3).map { it.source })
        assertEquals("Add 2 pages, duplicate 2 pages", plan.describe(2))
        // nothing selected, nothing happens
        assertTrue(plan === plan.duplicate(emptySet()))
    }

    @Test
    fun aCopyStaysWhenItsPageIsDeletedAndDuplicateUndoes() {
        val h = PageHistory(PagePlan.of(3))
        h.push(h.plan.duplicate(setOf(1L)))
        assertEquals(4, h.plan.size)
        val id = h.plan.slots[1].id
        h.push(h.plan.delete(setOf(id)))
        assertEquals(listOf<PageSource>(PageSource.Original(0), PageSource.Copy(1), PageSource.Original(2)), h.plan.slots.map { it.source })
        assertEquals(setOf(1), h.plan.removed(3))
        h.undo(); h.undo()
        assertEquals(3, h.plan.size)
        assertTrue(h.plan.isUntouched(3))
    }
}
