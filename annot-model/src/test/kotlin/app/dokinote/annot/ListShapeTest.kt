package app.dokinote.annot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One block of monospaced lines, each with its own left edge: a character is 0.01 wide, a line 0.02 tall. */
private fun listPage(vararg lines: Pair<Float, String>): PageText {
    val b = PageTextBuilder(0)
    b.beginBlock()
    var y = 0.1f
    for ((x0, line) in lines) {
        b.beginLine()
        var x = x0
        for (c in line) {
            b.addChar(c.code, x, y, x + 0.01f, y, x, y + 0.02f, x + 0.01f, y + 0.02f)
            x += 0.01f
        }
        b.endLine()
        y += 0.03f
    }
    return b.build()
}

private fun all(p: PageText) = p.all()!!

class ListShapeTest {
    @Test
    fun markersAreRecognisedAsPrinted() {
        assertEquals("1.", ListShape.markerOf("1.This")!!.text)
        assertEquals(ListShape.Kind.ORDERED, ListShape.markerOf("12) Twelve")!!.kind)
        assertEquals(12, ListShape.markerOf("12) Twelve")!!.number)
        assertEquals(ListShape.Kind.BULLET, ListShape.markerOf("• point")!!.kind)
        assertEquals(ListShape.Kind.BULLET, ListShape.markerOf("- point")!!.kind)
        assertEquals(ListShape.Kind.OTHER, ListShape.markerOf("(a) point")!!.kind)
        assertEquals(ListShape.Kind.OTHER, ListShape.markerOf("iv. point")!!.kind)
        assertEquals(3, ListShape.markerOf("1.  x")!!.length - 1) // marker, then the blanks after it
        // not markers: a decimal, a section number, a year, a dash inside a word, a sentence
        assertNull(ListShape.markerOf("3.14 is pi"))
        assertNull(ListShape.markerOf("3.4.1 Scope"))
        assertNull(ListShape.markerOf("2019 was long"))
        assertNull(ListShape.markerOf("-1 degrees"))
        assertNull(ListShape.markerOf("Plain text"))
    }

    @Test
    fun aListWithoutSpacesAfterTheNumbersKeepsItsLines() {
        val p = listPage(0.1f to "1.This", 0.1f to "2.That")
        val s = ListShape.detect(p, all(p))!!
        assertEquals(2, s.items.size)
        assertEquals("1.This 2.That", s.prose)
        assertEquals("1.This\n2.That", s.layout)
        assertEquals("This", s.items[0].content)
        assertEquals(0, s.items[1].level)
        // the content starts after the marker, in page offsets
        assertEquals("This", p.text.substring(s.items[0].contentStart, s.items[0].end))
    }

    @Test
    fun indentationBecomesNesting() {
        val p = listPage(0.10f to "1. Fruit", 0.14f to "- apple", 0.14f to "- pear", 0.18f to "- green", 0.10f to "2. Veg")
        val s = ListShape.detect(p, all(p))!!
        assertEquals(listOf(0, 1, 1, 2, 0), s.items.map { it.level })
        assertEquals("1. Fruit\n\t- apple\n\t- pear\n\t\t- green\n2. Veg", s.layout)
    }

    @Test
    fun aWrappedLineContinuesItsItemAndAHyphenIsRepaired() {
        val p = listPage(
            0.10f to "1. This item is long and so it", 0.13f to "wraps onto a second line",
            0.10f to "2. Next co-", 0.13f to "operate",
        )
        val s = ListShape.detect(p, all(p))!!
        assertEquals(2, s.items.size)
        assertEquals("1. This item is long and so it wraps onto a second line", s.items[0].text)
        assertEquals("2. Next cooperate", s.items[1].text)
    }

    @Test
    fun aLineThatFillsTheWidthContinuesEvenWithoutIndent() {
        val long = "1. " + "word ".repeat(10).trim()
        val p = listPage(0.10f to long, 0.10f to "the rest", 0.10f to "2. Short")
        val s = ListShape.detect(p, all(p))!!
        assertEquals(2, s.items.size)
        assertTrue(s.items[0].text.endsWith("word the rest"), s.items[0].text)
    }

    @Test
    fun textBeforeAndAfterTheListStaysPlain() {
        val p = listPage(0.10f to "Steps:", 0.10f to "1. one", 0.10f to "2. two", 0.10f to "Done.")
        val s = ListShape.detect(p, all(p))!!
        assertEquals(listOf(null, "1.", "2.", null), s.items.map { it.marker?.text })
        assertEquals("Steps:\n1. one\n2. two\nDone.", s.layout)
    }

    @Test
    fun whatIsNotAListIsLeftAlone() {
        assertNull(ListShape.detect(listPage(0.1f to "1. only one", 0.1f to "and some text"), listPage(0.1f to "1. only one", 0.1f to "and some text").let { it.all()!! }))
        val prose = listPage(0.1f to "The value is", 0.1f to "3.14 and then", 0.1f to "3.15 again")
        assertNull(ListShape.detect(prose, all(prose)))
        val one = listPage(0.1f to "1. just one line")
        assertNull(ListShape.detect(one, all(one)))
        assertNotNull(ListShape.detect(listPage(0.1f to "a) x", 0.1f to "b) y").let { it }, TextSpan(0, 10)))
    }

    private fun listExtract(layout: String, id: String = "list1", mark: String = "", start: Int = 100): Annotation {
        val exact = layout.split('\n').joinToString(" ") { it.trimStart('\t') }
        return Annotation(
            id = id, doc = "11111111-2222-3333-4444-555555555555", kind = "extract", mark = mark,
            anchor = Anchor(3, floatArrayOf(0.1f, 0.1f, 0.2f, 0.1f, 0.1f, 0.12f, 0.2f, 0.12f), Quote(exact, "", "", layout), start, start + exact.length),
            rev = Rev(1, "2026-12-10T00:00:00Z", "dev"),
        )
    }

    private fun bodyOf(a: Annotation, all: List<Annotation> = emptyList()) = NoteMarkdown.renderExtract(a, all).body

    @Test
    fun aListExtractKeepsItsLinesNestingAndNumbers() {
        val flat = bodyOf(listExtract("1.This\n2.That"))
        assertTrue(flat.startsWith("1. This\n2. That\n\n[p.3]("), flat)
        assertTrue(flat.endsWith(" ^dk-list1"), flat)
        val nested = bodyOf(listExtract("1. Fruit\n\t- apple\n\t• pear\n2. Veg\n\t(a) kale"))
        assertTrue(nested.startsWith("1. Fruit\n    - apple\n    - pear\n2. Veg\n    - (a) kale\n\n"), nested)
        // a plain line is a paragraph of its own, not part of the item above
        val plain = bodyOf(listExtract("Steps:\n1. one\n2. two\nDone."))
        assertTrue(plain.startsWith("Steps:\n\n1. one\n2. two\n\nDone.\n\n"), plain)
        // text that looks like Markdown stays text
        val md = bodyOf(listExtract("1. # not a heading\n2. *x*"))
        assertTrue(md.startsWith("1. \\# not a heading\n2. \\*x\\*\n"), md)
    }

    @Test
    fun marksOverAListAreShownInsideTheItemsNeverOverTheMarkers() {
        val list = listExtract("1. This one\n2. That one")
        val hl = Annotation(
            id = "m1", doc = list.doc, kind = "extract", mark = "highlight", inNote = true,
            anchor = Anchor(3, floatArrayOf(0.1f, 0.1f, 0.2f, 0.1f, 0.1f, 0.12f, 0.2f, 0.12f), Quote("1. This one 2. That one"), 100, 123),
            rev = Rev(1, "2026-12-10T00:00:00Z", "dev"),
        )
        assertTrue(bodyOf(list, listOf(list, hl)).startsWith("1. ==This one==\n2. ==That one==\n\n"), bodyOf(list, listOf(list, hl)))
        val ul = hl.copy(id = "m2", mark = "underline", anchor = Anchor(3, hl.anchor!!.quads, Quote("one 2. That"), 108, 119))
        val body = bodyOf(list, listOf(list, ul))
        assertTrue(body.startsWith("1. This <u>one</u>\n2. <u>That</u> one\n\n"), body)
        // a mark that is alone in its block follows the lines too
        val alone = listExtract("1. This one\n2. That one", id = "m3", mark = "highlight")
        assertTrue(bodyOf(alone, listOf(alone)).startsWith("1. ==This one==\n2. ==That one==\n\n"))
    }

    @Test
    fun aLayoutThatDoesNotFitTheTextIsIgnoredAndSurvivesTheJsonRoundTrip() {
        val broken = listExtract("1. a\n2. b").let { it.copy(anchor = Anchor(3, it.anchor!!.quads, Quote("something else", "", "", "1. a\n2. b"), 100, 114)) }
        assertTrue(bodyOf(broken).startsWith("something else [p.3]("), bodyOf(broken))
        val a = listExtract("1. a\n\t- b")
        val back = Annotation.fromJson(Json.parseObject(a.toJsonText()))
        assertEquals("1. a\n\t- b", back.anchor!!.quote.layout)
        assertEquals(a.contentHash(), back.contentHash())
        // a plain extract is written exactly as before: no layout key at all
        assertFalse(Annotation("x", "d", "extract", anchor = Anchor(1, FloatArray(8), Quote("t"), 0, 1), rev = Rev(1, "t", "dev")).toJsonText().contains("layout"))
    }
}
