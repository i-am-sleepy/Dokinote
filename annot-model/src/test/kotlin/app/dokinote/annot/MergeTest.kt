package app.dokinote.annot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val DOC = "11111111-2222-3333-4444-555555555555"
private const val TEXT = "The quick brown fox jumps over the lazy dog"

private fun ann(
    text: String, start: Int, page: Int = 1, role: String = "paragraph", mark: String = "", topic: String = "",
    note: String = "", id: String = Ids.newId(), inNote: Boolean = true,
) = Annotation(
    id = id, doc = DOC, kind = "extract", role = role, topic = topic, note = note, mark = mark, inNote = inNote,
    color = if (mark.isEmpty()) "" else "#ffd600",
    anchor = Anchor(page, floatArrayOf(0.1f, 0.1f, 0.2f, 0.1f, 0.1f, 0.12f, 0.2f, 0.12f), Quote(text), start, start + text.length),
    rev = Rev(1, "t", "dev"),
)

class MergeTest {
    private val host = ann(TEXT, 100, id = "host")

    @Test
    fun aMarkInsideAnExtractIsShownInsideItsText() {
        val hl = ann("brown fox", 110, mark = "highlight", id = "m1")
        val all = listOf(host, hl)
        assertEquals("host", Merge.hostOf(hl, all)?.id)
        val body = NoteMarkdown.renderExtract(host, all).body
        assertTrue(body.startsWith("The quick ==brown fox== jumps over the lazy dog [p.1]("), body)
        // without the mark the block is the plain one
        assertTrue(NoteMarkdown.renderExtract(host, listOf(host)).body.startsWith("The quick brown fox jumps over the lazy dog [p.1]("))
    }

    @Test
    fun everyTwinWorksInsideAText() {
        val u = ann("quick", 104, mark = "underline", id = "u")
        val s = ann("lazy", 135, mark = "squiggly", id = "s")
        val body = NoteMarkdown.renderExtract(host, listOf(host, u, s)).body
        assertTrue(body.startsWith("The <u>quick</u> brown fox jumps over the `lazy` dog [p.1]("), body)
    }

    @Test
    fun theSameHoldsInHeadingsQuotesAndLists() {
        val hl = ann("brown fox", 110, mark = "highlight", id = "m1")
        val h = ann(TEXT, 100, role = "heading:2", id = "h")
        assertTrue(NoteMarkdown.renderExtract(h, listOf(h, hl)).body.startsWith("## The quick ==brown fox== jumps over the lazy dog\n[p.1]("))
        val q = ann(TEXT, 100, role = "quote", id = "q")
        assertTrue(NoteMarkdown.renderExtract(q, listOf(q, hl)).body.contains("> The quick ==brown fox== jumps over the lazy dog"))
        val item = ann(TEXT, 100, role = "item", id = "i")
        val list = Annotation(id = "l", doc = DOC, kind = "list", items = listOf(ListItem("i")), rev = Rev(1, "t", "dev"))
        val body = NoteMarkdown.renderList(list, mapOf("i" to item, "m1" to hl)).body
        assertTrue(body.startsWith("- The quick ==brown fox== jumps over the lazy dog [p.1]("), body)
        assertEquals("l", Merge.blockOf(hl, listOf(item, hl), listOf(list)))
        assertEquals("l", Merge.blockOf(item, listOf(item, hl), listOf(list)))
    }

    @Test
    fun aMarkKeepsItsOwnBlockWhenItCannotBeShownInside() {
        val all = { m: Annotation -> listOf(host, m) }
        // partly outside the extract
        val over = ann("lazy dog and more", 135, mark = "highlight")
        assertNull(Merge.hostOf(over, all(over)))
        // another page, another note
        assertNull(Merge.hostOf(ann("brown fox", 110, page = 2, mark = "highlight"), listOf(host)))
        val other = ann("brown fox", 110, mark = "highlight", topic = "t1")
        assertNull(Merge.hostOf(other, all(other)))
        // with a comment (it would be lost), kept out of notes (strike by default), or deleted
        val noted = ann("brown fox", 110, mark = "highlight", note = "check this")
        assertNull(Merge.hostOf(noted, all(noted)))
        val strike = ann("brown fox", 110, mark = "strike", inNote = false)
        assertNull(Merge.hostOf(strike, all(strike)))
        val gone = ann("brown fox", 110, mark = "highlight").copy(deleted = true)
        assertNull(Merge.hostOf(gone, all(gone)))
        // text that is not in the extract (the page text differs from the prose)
        val odd = ann("red fox", 110, mark = "highlight")
        assertNull(Merge.hostOf(odd, all(odd)))
        // a deleted or marked "host" hosts nothing
        val hl = ann("brown fox", 110, mark = "highlight")
        assertNull(Merge.hostOf(hl, listOf(host.copy(deleted = true), hl)))
        assertNull(Merge.hostOf(hl, listOf(ann(TEXT, 100, mark = "underline"), hl)))
    }

    @Test
    fun overlappingMarksInsideAnExtractAreNestedNotExtractedTwice() {
        val a = ann("quick brown", 104, mark = "highlight", id = "a")
        val b = ann("brown fox", 110, mark = "underline", id = "b")
        val all = listOf(host, a, b)
        assertEquals("host", Merge.hostOf(a, all)?.id)
        assertEquals("host", Merge.hostOf(b, all)?.id)
        val body = NoteMarkdown.renderExtract(host, all).body
        assertTrue(body.startsWith("The <mark>quick <u>brown</u></mark> <u>fox</u> jumps"), body)
        // the same text with two kinds: the outer one wraps the inner one
        val c = ann("lazy", 135, mark = "highlight", id = "c")
        val d = ann("lazy", 135, mark = "underline", id = "d")
        assertTrue(NoteMarkdown.renderExtract(host, listOf(host, c, d)).body.contains("the <mark><u>lazy</u></mark> dog"))
        // two marks of one kind that overlap or touch run together
        val e = ann("quick brown", 104, mark = "highlight", id = "e")
        val f = ann("brown fox", 110, mark = "highlight", id = "f")
        assertTrue(NoteMarkdown.renderExtract(host, listOf(host, e, f)).body.startsWith("The ==quick brown fox== jumps"))
        val g = ann("fox", 116, mark = "highlight", id = "g")
        val h = ann("jumps", 120, mark = "highlight", id = "h") // a space apart: two marks
        assertTrue(NoteMarkdown.renderExtract(host, listOf(host, g, h)).body.contains("==fox== ==jumps=="))
    }

    @Test
    fun aSquigglyMarkIsAlwaysTheInnermost() {
        val h = ann("quick brown", 104, mark = "highlight", id = "h")
        val s = ann("brown", 110, mark = "squiggly", id = "s")
        assertTrue(NoteMarkdown.renderExtract(host, listOf(host, h, s)).body.startsWith("The <mark>quick <code><mark>brown</mark></code></mark> fox"))
    }

    @Test
    fun marksOutsideAnyExtractThatShareTextAreOneBlockWithTheCombinedText() {
        val a = ann("quick brown", 104, mark = "highlight", id = "a")
        val b = ann("brown fox", 110, mark = "underline", id = "b")
        val far = ann("lazy dog", 135, mark = "highlight", id = "far")
        val all = listOf(a, b, far)
        val g = Merge.groupOf(b, all)!!
        assertEquals("a", g.head.id)
        assertEquals("quick brown fox", g.text)
        assertEquals(listOf("a", "b"), g.members.map { it.id })
        assertEquals(g.head.id, Merge.groupOf(a, all)!!.head.id)
        assertNull(Merge.groupOf(far, all))
        assertTrue(Merge.isAbsorbed(b, all))
        assertFalse(Merge.isAbsorbed(a, all))
        assertFalse(Merge.isAbsorbed(far, all))
        assertEquals("a", Merge.blockOf(b, all, emptyList()))
        assertEquals("far", Merge.blockOf(far, all, emptyList()))
        val body = NoteMarkdown.renderExtract(a, all).body
        assertTrue(body.startsWith("<mark>quick <u>brown</u></mark> <u>fox</u> [p.1]("), body)
        // the one shown on its own is unchanged
        assertTrue(NoteMarkdown.renderExtract(far, all).body.startsWith("==lazy dog== [p.1]("))
    }

    @Test
    fun theSameTextMarkedTwiceAndChainsOfOverlapsAreCombined() {
        val a = ann("brown fox", 110, mark = "highlight", id = "a")
        val b = ann("brown fox", 110, mark = "underline", id = "b")
        assertEquals("brown fox", Merge.groupOf(b, listOf(a, b))!!.text)
        assertTrue(NoteMarkdown.renderExtract(a, listOf(a, b)).body.startsWith("<mark><u>brown fox</u></mark> [p.1]("))
        // a chain: a overlaps b, b overlaps c, a and c share nothing
        val x = ann("The quick brown", 100, mark = "highlight", id = "x")
        val y = ann("brown fox jumps", 110, mark = "underline", id = "y")
        val z = ann("jumps over the", 120, mark = "squiggly", id = "z")
        val g = Merge.groupOf(z, listOf(x, y, z))!!
        assertEquals("The quick brown fox jumps over the", g.text)
        assertEquals(3, g.members.size)
    }

    @Test
    fun marksTouchingOrWithACommentOrInAnExtractAreNotGrouped() {
        val a = ann("brown", 110, mark = "highlight", id = "a")
        val b = ann("fox", 116, mark = "underline", id = "b") // a space apart: nothing shared
        assertNull(Merge.groupOf(a, listOf(a, b)))
        val noted = ann("brown fox", 110, mark = "underline", note = "check", id = "n")
        assertNull(Merge.groupOf(a, listOf(a, noted)))
        // inside an extract they belong to that extract instead
        val h = ann("brown fox", 110, mark = "underline", id = "h")
        assertNull(Merge.groupOf(a, listOf(host, a, h)))
        // text that does not line up is not forced together
        val odd = ann("red fox jumps", 112, mark = "underline", id = "odd")
        assertNull(Merge.groupOf(a, listOf(a, odd)))
    }

    @Test
    fun aChangedMarkBringsTheMarksItSharesTextWithAlong() {
        val a = ann("quick brown", 104, mark = "highlight", id = "a")
        val b = ann("brown fox", 110, mark = "underline", id = "b")
        assertEquals(listOf("a"), Merge.affected(listOf(b), listOf(a, b)).map { it.id })
        assertEquals(listOf("b"), Merge.affected(listOf(a), listOf(a, b)).map { it.id })
    }

    @Test
    fun aRepeatedWordIsFoundWhereThePagePositionPointsEvenWhenTheProseIsAFewCharactersOff() {
        val twice = ann("one two one two one", 0, id = "t")
        val hl = ann("two", 11, mark = "highlight", id = "m") // the second "two" sits at 12; the prose lost a character before it
        val body = NoteMarkdown.renderExtract(twice, listOf(twice, hl)).body
        assertTrue(body.startsWith("one two one ==two== one"), body)
    }

    @Test
    fun markedTextIsEscapedLikeAnyOtherText() {
        val t = ann("a*b and c_d", 0, id = "t")
        val hl = ann("c_d", 8, mark = "highlight", id = "m")
        val body = NoteMarkdown.renderExtract(t, listOf(t, hl)).body
        assertTrue(body.startsWith("a\\*b and ==c\\_d=="), body)
        // text in the middle of a line is not taken for a list or quote start
        val dash = ann("x - y", 0, id = "t2")
        val hl2 = ann("y", 4, mark = "highlight", id = "m2")
        assertTrue(NoteMarkdown.renderExtract(dash, listOf(dash, hl2)).body.startsWith("x - ==y=="))
    }

    @Test
    fun affectedAreTheOtherSideOfAMergeAndTheListsAroundIt() {
        val hl = ann("brown fox", 110, mark = "highlight", id = "m1")
        val far = ann("elsewhere", 900, id = "far")
        val all = listOf(host, hl, far)
        assertEquals(listOf("host"), Merge.affected(listOf(hl), all).map { it.id })
        assertEquals(listOf("m1"), Merge.affected(listOf(host), all).map { it.id })
        assertTrue(Merge.affected(listOf(far), all).isEmpty())
        // an item host also brings its list
        val item = ann(TEXT, 100, role = "item", id = "i")
        val list = Annotation(id = "l", doc = DOC, kind = "list", items = listOf(ListItem("i")), rev = Rev(1, "t", "dev"))
        assertEquals(listOf("i", "l"), Merge.affected(listOf(hl), listOf(item, hl, list)).map { it.id })
    }

    @Test
    fun plainRendersAreUnchangedWithoutMarks() {
        val t = ann("- not a list > not a quote 1. nor this", 0, id = "t")
        assertEquals(NoteMarkdown.renderExtract(t).body, NoteMarkdown.renderExtract(t, listOf(t)).body)
        assertNotNull(Merge.pieces(host, listOf(host)).let { it })
        assertFalse(Merge.pieces(host, listOf(host)).any())
    }
}
