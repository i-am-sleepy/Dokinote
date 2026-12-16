package app.dokinote.annot

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Monospaced test page: a character is 0.01 wide, a line 0.02 tall, lines 0.03 apart, from (0.1, 0.1). */
private fun page(vararg lines: String): PageText {
    val b = PageTextBuilder(0)
    var y = 0.1f
    b.beginBlock()
    for (line in lines) {
        b.beginLine()
        var x = 0.1f
        for (ch in line) {
            b.addChar(ch.code, x, y, x + 0.01f, y, x, y + 0.02f, x + 0.01f, y + 0.02f)
            x += 0.01f
        }
        b.endLine()
        y += 0.03f
    }
    return b.build()
}

/** A quad as another app writes it: upper-left, upper-right, lower-left, lower-right, a little taller than the letters. */
private fun quad(fromChar: Int, toChar: Int, line: Int): FloatArray {
    val l = 0.1f + fromChar * 0.01f
    val r = 0.1f + toChar * 0.01f
    val t = 0.1f + line * 0.03f - 0.002f
    val b = 0.1f + line * 0.03f + 0.022f
    return floatArrayOf(l, t, r, t, l, b, r, b)
}

class ExternalTest {
    @Test
    fun subtypesMapToMarkTypes() {
        assertEquals("highlight", External.typeOf("Highlight"))
        assertEquals("underline", External.typeOf("Underline"))
        assertEquals("strike", External.typeOf("StrikeOut"))
        assertEquals("squiggly", External.typeOf("Squiggly"))
        assertNull(External.typeOf("Ink"))
        assertNull(External.typeOf("Text"))
        assertNull(External.typeOf("FreeText"))
    }

    @Test
    fun strengthIsPercentOfCaClamped() {
        assertEquals(100, External.strength(1f))
        assertEquals(45, External.strength(0.45f))
        assertEquals(5, External.strength(0f))
    }

    @Test
    fun quadsOfAnyCornerOrderComeOutUpperLeftUpperRightLowerLeftLowerRight() {
        // lower-left, lower-right, upper-right, upper-left (counter-clockwise from the lower left)
        val ccw = floatArrayOf(0.1f, 0.3f, 0.2f, 0.3f, 0.2f, 0.2f, 0.1f, 0.2f)
        assertEquals(listOf(0.1f, 0.2f, 0.2f, 0.2f, 0.1f, 0.3f, 0.2f, 0.3f), External.orderQuads(ccw).toList())
        // already in the order
        val ok = floatArrayOf(0.1f, 0.2f, 0.2f, 0.2f, 0.1f, 0.3f, 0.2f, 0.3f)
        assertEquals(ok.toList(), External.orderQuads(ok).toList())
        // a quad that is not four numbers is dropped
        assertEquals(0, External.orderQuads(floatArrayOf(0f, 0f, Float.NaN, 0f, 0f, 1f, 1f, 1f)).size)
    }

    @Test
    fun loosenIsTheOppositeOfTight() {
        val q = floatArrayOf(0.1f, 0.2f, 0.4f, 0.2f, 0.1f, 0.25f, 0.4f, 0.25f, 0.1f, 0.3f, 0.3f, 0.3f, 0.1f, 0.35f, 0.3f, 0.35f)
        val back = Marks.tight(Marks.loosen(q))
        for (i in q.indices) assertTrue(abs(q[i] - back[i]) < 1e-5f, "number $i: ${q[i]} vs ${back[i]}")
        // and it lengthens: the loosened quad is taller
        assertTrue(Marks.loosen(q)[5] - Marks.loosen(q)[1] > q[5] - q[1])
    }

    @Test
    fun aMarkOnOneWordFindsTheWord() {
        val p = page("hello world foo")
        val a = assertNotNull(External.anchor(p, 3, quad(6, 11, 0)))
        assertEquals("world", a.quote.exact)
        assertEquals(6, a.start)
        assertEquals(11, a.end)
        assertEquals(3, a.page)
        assertEquals("hello ", a.quote.prefix)
        assertEquals(" foo", a.quote.suffix)
    }

    @Test
    fun aMarkOverTwoLinesIsOnePassage() {
        val p = page("hello world", "second line")
        val q = quad(6, 11, 0) + quad(0, 6, 1)
        val a = assertNotNull(External.anchor(p, 1, q))
        assertEquals("world second", a.quote.exact)
        assertEquals(6, a.start)
        assertEquals(18, a.end)
        assertEquals(2, a.quads.size / 8)
    }

    @Test
    fun aMarkWithAGapInTheTextKeepsBothPieces() {
        val p = page("hello big world foo bar")
        val q = quad(0, 5, 0) + quad(16, 19, 0)
        val a = assertNotNull(External.anchor(p, 1, q))
        assertEquals("hello … foo", a.quote.exact)
        assertEquals(0, a.start)
        assertEquals(19, a.end)
    }

    @Test
    fun aMarkWithNoTextUnderItIsLeftAlone() {
        val p = page("hello world")
        val far = floatArrayOf(0.7f, 0.8f, 0.8f, 0.8f, 0.7f, 0.82f, 0.8f, 0.82f)
        assertNull(External.anchor(p, 1, far))
        assertNull(External.anchor(page(), 1, quad(0, 3, 0)))
        assertNull(External.anchor(p, 1, FloatArray(0)))
    }

    @Test
    fun theAnchorQuadsLookAsTheOtherAppDrewThemOnceWritten() {
        val p = page("hello world")
        val drawn = quad(6, 11, 0)
        val a = assertNotNull(External.anchor(p, 1, drawn))
        val written = Marks.tight(a.quads)
        for (i in drawn.indices) assertTrue(abs(drawn[i] - written[i]) < 1e-5f)
    }

    @Test
    fun importedMarksGoIntoNotesOnlyWhenAllowed() {
        assertFalse(External.inNote("highlight", importToNotes = false, strikeInNotes = false, notesOn = true))
        assertTrue(External.inNote("highlight", importToNotes = true, strikeInNotes = false, notesOn = true))
        assertFalse(External.inNote("highlight", importToNotes = true, strikeInNotes = false, notesOn = false))
        assertFalse(External.inNote("strike", importToNotes = true, strikeInNotes = false, notesOn = true))
        assertTrue(External.inNote("strike", importToNotes = true, strikeInNotes = true, notesOn = true))
    }

    @Test
    fun anImportedMarkKeepsItsSourceThroughTheJson() {
        val a = Annotation(
            id = "aaaaaaaa-0000-0000-0000-000000000009", doc = "d", kind = "extract",
            anchor = Anchor(2, floatArrayOf(0.1f, 0.1f, 0.2f, 0.1f, 0.1f, 0.12f, 0.2f, 0.12f), Quote("world"), 6, 11),
            rev = Rev(1, "2026-12-16T00:00:00Z", "dev"), mark = "highlight", color = "#ffd600", pdf = "adopted", inNote = false, src = "1a2b3c4d5e6f7a8b",
        )
        val back = Annotation.fromJsonText(a.toJsonText())
        assertEquals("1a2b3c4d5e6f7a8b", back.src)
        assertEquals("adopted", back.pdf)
        assertFalse(back.inNote)
        // a record without it (every record written before) reads as not imported
        assertEquals("", Annotation.fromJsonText(a.copy(src = "").toJsonText()).src)
    }

    @Test
    fun sameQuadsAllowsRounding() {
        val a = floatArrayOf(0.1f, 0.2f, 0.3f, 0.2f, 0.1f, 0.25f, 0.3f, 0.25f)
        assertTrue(External.sameQuads(a, a.map { it + 0.001f }.toFloatArray()))
        assertFalse(External.sameQuads(a, a.map { it + 0.01f }.toFloatArray()))
        assertFalse(External.sameQuads(a, a.copyOf(4)))
    }
}
