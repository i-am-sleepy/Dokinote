package app.dokinote.annot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val DOC = "11111111-2222-3333-4444-555555555555"
private val Q1 = floatArrayOf(0.1f, 0.9f, 0.5f, 0.9f, 0.1f, 0.92f, 0.5f, 0.92f)
private val Q2 = floatArrayOf(0.1f, 0.05f, 0.4f, 0.05f, 0.1f, 0.07f, 0.4f, 0.07f)

/** An extract that starts at the foot of page 3 and goes on at the top of page 4. */
private fun twoPages(mark: String = "", id: String = "aaaaaaaa-0000-0000-0000-000000000001") = Annotation(
    id = id, doc = DOC, kind = "extract", role = "paragraph",
    anchor = Anchor(3, Q1, Quote("The end of one page and the start of the next.", "a ", " b"), 100, 130, listOf(Span(4, Q2, 0, 18))),
    rev = Rev(1, "2026-12-10T00:00:00Z", "dev"),
    mark = mark, color = if (mark.isEmpty()) "" else "#ffff00", pdf = if (mark.isEmpty()) "" else "pending",
)

class PageSpanTest {
    @Test
    fun anAnchorOverSeveralPagesKeepsAllItsPartsInJson() {
        val a = twoPages("highlight").copy(pdfPages = listOf(3, 4))
        val back = Annotation.fromJsonText(a.toJsonText())
        val an = back.anchor!!
        assertEquals(3, an.page)
        assertEquals(4, an.lastPage)
        assertEquals("3–4", an.pages)
        assertEquals(listOf(3, 4), an.spans.map { it.page })
        assertEquals(listOf(100, 0), an.spans.map { it.start })
        assertEquals(listOf(130, 18), an.spans.map { it.end })
        assertEquals(8, an.more.single().quads.size)
        assertEquals(listOf(3, 4), back.pdfPages)
        // one page: no "more" in the file, and the label is the page
        val one = Annotation.fromJsonText(twoPages().copy(anchor = Anchor(3, Q1, Quote("x"), 1, 2)).toJsonText())
        assertTrue(one.anchor!!.more.isEmpty())
        assertEquals("3", one.anchor!!.pages)
        assertFalse(twoPages().copy(anchor = Anchor(3, Q1, Quote("x"), 1, 2)).toJsonText().contains("\"more\""))
    }

    @Test
    fun theContentHashSeesTheLaterPages() {
        val a = twoPages()
        val b = a.copy(anchor = Anchor(3, Q1, a.anchor!!.quote, 100, 130, listOf(Span(4, Q2, 0, 25))))
        assertTrue(a.contentHash() != b.contentHash())
    }

    @Test
    fun theNoteShowsOneBlockWithAllTheTextAndBothPagesInTheLink() {
        val r = NoteMarkdown.renderExtract(twoPages())
        assertTrue(r.body.contains("The end of one page and the start of the next."))
        assertTrue(r.body.contains("[p.3–4](dokinote://open?doc=$DOC&page=3&ann="))
        assertEquals(3, r.page)
    }

    @Test
    fun resizingCanReachOverAPageBreakAndBack() {
        val one = twoPages().copy(anchor = Anchor(3, Q1, Quote("The end of one page"), 100, 119), mark = "underline", color = "#00ffff", pdf = "written")
        val wider = Anchor(3, Q1, Quote("The end of one page and the start"), 100, 130, listOf(Span(4, Q2, 0, 10)))
        val r = Edits.resize(listOf(one), one.id, "dev", anchor = wider).single()
        assertEquals(listOf(3, 4), r.anchor!!.spans.map { it.page })
        assertEquals("pending", r.pdf) // written again, on both pages
        // the same extent again changes nothing; a different end on the later page does
        assertTrue(Edits.resize(listOf(r), r.id, "dev", anchor = wider).isEmpty())
        val longer = Anchor(3, Q1, Quote("The end of one page and the start of the next"), 100, 130, listOf(Span(4, Q2, 0, 18)))
        assertEquals(18, Edits.resize(listOf(r), r.id, "dev", anchor = longer).single().anchor!!.more.single().end)
        // and back to the first page only
        val back = Edits.resize(listOf(r), r.id, "dev", anchor = Anchor(3, Q1, Quote("The end"), 100, 107)).single()
        assertTrue(back.anchor!!.more.isEmpty())
    }

    @Test
    fun aPassageOverAPageBreakIsNotMergedIntoOthers() {
        val host = twoPages(id = "aaaaaaaa-0000-0000-0000-00000000000a")
        val inner = Annotation(
            id = "bbbbbbbb-0000-0000-0000-00000000000b", doc = DOC, kind = "extract", role = "paragraph",
            anchor = Anchor(3, Q1, Quote("end of one"), 104, 114), rev = Rev(1, "2026-12-10T00:00:00Z", "dev"),
            mark = "highlight", color = "#ffff00", pdf = "pending",
        )
        val all = listOf(host, inner)
        assertFalse(Merge.isAbsorbed(inner, all)) // the host runs over a page break: the mark keeps its block
        assertTrue(Merge.pieces(host, all).isEmpty())
        // a multi-page mark has a block of its own, whatever lies under it
        val big = twoPages("highlight", id = "cccccccc-0000-0000-0000-00000000000c")
        val plain = Annotation(
            id = "dddddddd-0000-0000-0000-00000000000d", doc = DOC, kind = "extract", role = "paragraph",
            anchor = Anchor(3, Q1, Quote("The end of one page and the start"), 90, 140), rev = Rev(1, "2026-12-10T00:00:00Z", "dev"),
        )
        assertFalse(Merge.isAbsorbed(big, listOf(big, plain)))
    }

    @Test
    fun textOverAPageBreakIsJoinedAndAHyphenatedWordMadeWhole() {
        assertEquals("one two", PageText.joinPages(listOf("one", "two")))
        assertEquals("exam" + "ple text", PageText.joinPages(listOf("exam-", "ple text")))
        assertEquals("well- Known", PageText.joinPages(listOf("well-", "Known"))) // not a split word: upper case follows
        assertEquals("a b", PageText.joinPages(listOf("a", "  ", "b")))
        assertEquals("only", PageText.joinPages(listOf("only")))
    }
}
