package app.dokinote.annot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Two annotations on one text must both show in the note (reported 2026-12-10: the latest one hid the other). */
class OverlapTest {
    private fun mark(id: String, type: String, text: String, layout: String = "", start: Int = 10) = Annotation(
        id = id, doc = "d", kind = "extract", mark = type, inNote = true,
        anchor = Anchor(1, FloatArray(8), Quote(text, "", "", layout), start, start + text.length), rev = Rev(1, "t", "dev"),
    )

    private fun body(head: Annotation, vararg others: Annotation) = NoteMarkdown.renderExtract(head, listOf(head) + others).body

    @Test
    fun bothOrdersGiveTheSameNestedHtml() {
        val hl = mark("a", "highlight", "brown fox")
        val ul = mark("b", "underline", "brown fox")
        assertTrue(body(hl, ul).startsWith("<mark><u>brown fox</u></mark> [p.1]("), body(hl, ul))
        val ul2 = mark("a", "underline", "brown fox")
        val hl2 = mark("b", "highlight", "brown fox")
        assertTrue(body(ul2, hl2).startsWith("<mark><u>brown fox</u></mark> [p.1]("), body(ul2, hl2))
    }

    @Test
    fun aSquigglyOnAHighlightShowsBoth() {
        val b = body(mark("a", "highlight", "x*y"), mark("b", "squiggly", "x*y"))
        assertTrue(b.startsWith("<mark><code><mark>x&#42;y</mark></code></mark> [p.1]("), b)
        assertEquals("x*y [p.1]", NoteMarkdown.preview(b.replace(Regex("\\(dokinote[^)]*\\)"), "(dokinote://x)")))
    }

    @Test
    fun oneKindStaysPlainMarkdown() {
        assertTrue(body(mark("a", "highlight", "brown fox")).startsWith("==brown fox== [p.1]("))
    }

    @Test
    fun markingPartOfAHighlightedListKeepsItsLines() {
        val list = mark("a", "highlight", "1. one 2. two", "1. one\n2. two")
        val ul = mark("b", "underline", "two", start = 20)
        val b = body(list, ul)
        assertTrue(b.startsWith("1. ==one==\n2. <mark><u>two</u></mark>\n\n[p.1]("), b)
    }
}
