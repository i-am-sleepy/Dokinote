package app.dokinote.annot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val DOC2 = "11111111-2222-3333-4444-555555555555"

private fun mark(type: String, color: String, text: String = "the *key* idea", note: String = "", pdf: String = "pending") = Annotation(
    id = "aaaaaaaa-0000-0000-0000-000000000001", doc = DOC2, kind = "extract", role = "paragraph", note = note,
    anchor = Anchor(3, floatArrayOf(0.1f, 0.1f, 0.2f, 0.1f, 0.1f, 0.12f, 0.2f, 0.12f), Quote(text, "a ", " b"), 10, 10 + text.length),
    rev = Rev(1, "2026-12-06T00:00:00Z", "dev"), mark = type, color = color, pdf = pdf,
)

class MarksTest {
    @Test
    fun markdownTwinOfEachType() {
        assertEquals("==x==", Marks.markdown("highlight", "#ffd600", "x"))
        assertEquals("<mark style=\"background: #00e67666;\">x</mark>", Marks.markdown("highlight", "#00E676", "x"))
        assertEquals("~~x~~", Marks.markdown("strike", Marks.defaultColor("strike"), "x"))
        assertEquals("<s style=\"text-decoration-color: #2979ff;\">x</s>", Marks.markdown("strike", "#2979ff", "x"))
        assertEquals("<u>x</u>", Marks.markdown("underline", "#2979ff", "x"))
        assertEquals("<u style=\"text-decoration-color: #ff4081;\">x</u>", Marks.markdown("underline", "#ff4081", "x"))
        assertEquals("<u style=\"text-decoration-style: wavy;\">x</u>", Marks.markdown("squiggly", "#ff1744", "x"))
        assertEquals("<u style=\"text-decoration-style: wavy; text-decoration-color: #00e676;\">x</u>", Marks.markdown("squiggly", "#00e676", "x"))
        assertEquals("x", Marks.markdown("note", "#00e676", "x"))
    }

    @Test
    fun colourParsing() {
        assertEquals(0x2979ff, Marks.rgb("#2979ff"))
        assertEquals(0xffd600, Marks.rgb("nonsense"))
        assertEquals(0.4f, Marks.opacity("highlight"))
        assertEquals(1f, Marks.opacity("strike"))
    }

    @Test
    fun recordRoundTripKeepsTheMark() {
        val a = mark("squiggly", "#ff1744", note = "check this")
        val b = Annotation.fromJsonText(a.toJsonText())
        assertEquals("squiggly", b.mark)
        assertEquals("#ff1744", b.color)
        assertEquals("pending", b.pdf)
        assertEquals(a.toJsonText(), b.toJsonText())
    }

    @Test
    fun plainExtractsAreUnchanged() {
        val plain = mark("", "", pdf = "")
        assertFalse(plain.toJsonText().contains("\"mark\""))
        assertEquals(plain.contentHash(), plain.copy(mark = "", color = "#ffffff").contentHash())
        // The colour and the type are what the user sees, so they change the hash; the write state does not.
        val m = mark("highlight", "#ffd600")
        assertTrue(m.contentHash() != m.copy(color = "#00e676").contentHash())
        assertTrue(m.contentHash() != m.copy(mark = "underline").contentHash())
        assertEquals(m.contentHash(), m.copy(pdf = "written").contentHash())
    }

    @Test
    fun markBlocksCarryTheTwinAndTheLink() {
        val hl = NoteMarkdown.renderExtract(mark("highlight", "#ffd600"))
        assertTrue(hl.body.startsWith("==the \\*key\\* idea== [p.3](dokinote://open?doc=$DOC2&page=3&ann="), hl.body)
        assertTrue(hl.body.endsWith(" ^dk-aaaaaaaa"), hl.body)
        val un = NoteMarkdown.renderExtract(mark("underline", "#2979ff", text = "two\nlines  here"))
        assertTrue(un.body.startsWith("<u>two lines here</u> [p.3]"), un.body)
        val withNote = NoteMarkdown.renderExtract(mark("strike", "#ff1744", note = "wrong"))
        assertTrue(withNote.body.startsWith("~~the \\*key\\* idea~~ [p.3]"), withNote.body)
        assertTrue(withNote.body.contains("\n\nwrong ^dk-aaaaaaaa"), withNote.body)
        // The same text without a mark is the plain paragraph it always was.
        val plain = NoteMarkdown.renderExtract(mark("", ""))
        assertTrue(plain.body.startsWith("the \\*key\\* idea [p.3]"), plain.body)
    }

    @Test
    fun previewDropsTheHtmlOfMarks() {
        val b = NoteMarkdown.renderExtract(mark("squiggly", "#00e676")).body
        val p = NoteMarkdown.preview(b)
        assertEquals("the \\*key\\* idea [p.3]", p)
        assertEquals("a b [p.3]", NoteMarkdown.preview("<mark style=\"background: #00e67666;\">a</mark> <s>b</s> [p.3](dokinote://open?doc=x&page=3)"))
    }

    @Test
    fun editingKeepsAMarkAParagraphAndDeleteKeepsTheWriteState() {
        val m = mark("highlight", "#ffd600", pdf = "written")
        val ed = Edits.edit(listOf(m), m.id, "dev", role = "quote", note = "why")
        assertEquals(1, ed.size)
        assertEquals("paragraph", ed[0].role)
        assertEquals("why", ed[0].note)
        assertEquals("pending", ed[0].pdf) // the changed comment is written into the PDF again
        val del = Edits.delete(listOf(m), m.id, "dev")
        assertEquals(1, del.size)
        assertTrue(del[0].deleted)
        assertEquals("written", del[0].pdf) // the PDF still holds it until the writer takes it out
        assertEquals("highlight", del[0].mark)
    }
}
