package app.dokinote.annot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Monospaced lines with their own left edges: a character is 0.01 wide, a line 0.02 tall, the pitch 0.03. */
private fun outlinePage(shift: Float, vararg lines: Pair<Float, String>): PageText {
    val b = PageTextBuilder(0)
    b.beginBlock()
    var y = 0.1f
    for ((x0, line) in lines) {
        if (line == "^") { // the next column starts at the top again
            y = 0.1f
            continue
        }
        b.beginLine()
        var x = x0 + shift
        for (c in line) {
            b.addChar(c.code, x, y, x + 0.01f, y, x, y + 0.02f, x + 0.01f, y + 0.02f)
            x += 0.01f
        }
        b.endLine()
        y += 0.03f
    }
    return b.build()
}

/** The summary of causes of edema from a physiology textbook: roman numerals right-aligned, four levels, over a page break. */
class OutlineTest {
    private val first = outlinePage(
        0.50f,
        0.11f to "I. Increased capillary pressure",
        0.14f to "A. Excessive kidney retention",
        0.17f to "1. Kidney failure",
        0.17f to "2. Mineralocorticoid excess",
    )
    private val second = outlinePage(
        0f,
        0.20f to "Chapter 25 Regulation of Body Fluid",
        0.14f to "B. High venous pressure",
        0.17f to "1. Heart failure",
        0.17f to "2. Failure of venous pumps",
        0.20f to "a) Paralysis of muscles",
        0.14f to "C. Decreased arteriolar resistance",
        0.17f to "1. Excessive body heat",
        0.10f to "II. Decreased plasma proteins",
        0.14f to "A. Loss of proteins in urine",
        0.14f to "B. Loss from denuded skin",
        0.17f to "1. Burns",
        0.09f to "III. Increased permeability",
        0.14f to "A. Immune reactions that cause hista-",
        0.17f to "mine release",
        0.14f to "B. Toxins",
        0.10f to "IV. Blockage of lymph return",
        0.14f to "A. Cancer",
    )

    private val shapes get() = ListShape.detectAll(listOf(first to first.all()!!, second to second.all()!!))!!

    @Test
    fun theOutlineKeepsItsFourLevelsOverThePageBreak() {
        val (a, b) = shapes
        assertEquals(listOf(0, 1, 2, 2), a.items.map { it.level })
        val levels = b.items.filter { it.marker != null }.map { it.marker!!.text + it.level }
        assertEquals(
            listOf("B.1", "1.2", "2.2", "a)3", "C.1", "1.2", "II.0", "A.1", "B.1", "1.2", "III.0", "A.1", "B.1", "IV.0", "A.1"),
            levels,
        )
        assertEquals("A. Immune reactions that cause histamine release", b.items.first { it.text.startsWith("A. Immune") }.text)
    }

    @Test
    fun theRunningHeaderDoesNotFlattenTheNote() {
        val (a, b) = shapes
        val layout = a.layout + "\n" + b.layout
        val exact = a.prose + " " + b.prose
        val note = NoteMarkdown.renderExtract(
            Annotation(
                id = "x1", doc = "d", kind = "extract", anchor = Anchor(1, FloatArray(8), Quote(exact, "", "", layout), 0, exact.length),
                rev = Rev(1, "t", "dev"),
            ),
        ).body
        assertTrue(note.startsWith("- I. Increased capillary pressure\n    - A. Excessive kidney retention\n        1. Kidney failure\n"), note)
        assertTrue(note.contains("\n        2. Mineralocorticoid excess\n"), note)
        assertTrue(note.contains("Chapter 25 Regulation of Body Fluid\n    - B. High venous pressure\n"), note)
        assertTrue(note.contains("\n            - a) Paralysis of muscles\n    - C. Decreased"), note)
        assertTrue(note.contains("\n- II. Decreased plasma proteins\n    - A. Loss of proteins in urine\n"), note)
    }

    @Test
    fun splitItemsKeepTheirPrintedLabels() {
        val labels = listOf("II.", "A.", "1.", "2.")
        val src = labels.indices.associate { i ->
            val id = "s$i"
            id to Annotation(
                id = id, doc = "d", kind = "extract", role = "item", anchor = Anchor(1, FloatArray(8), Quote("item $i"), i, i + 1),
                rev = Rev(1, "t", "dev"),
            )
        }
        val list = Annotation(
            id = "l1", doc = "d", kind = "list", ordered = true, rev = Rev(1, "t", "dev"),
            items = listOf(0, 1, 2, 2).mapIndexed { i, level -> ListItem("s$i", level, "", labels[i]) },
        )
        val lines = NoteMarkdown.renderList(list, src).body.lines()
        assertTrue(lines[0].startsWith("- II. item 0 "), lines[0])
        assertTrue(lines[1].startsWith("    - A. item 1 "), lines[1])
        assertTrue(lines[2].startsWith("        1. item 2 "), lines[2])
        assertTrue(lines[3].startsWith("        2. item 3 "), lines[3])
        val back = Annotation.fromJson(Json.parseObject(list.toJsonText()))
        assertEquals(labels, back.items.map { it.marker })
    }

    @Test
    fun aCapitalInWrappedProseIsNotAMarker() {
        val p = outlinePage(
            0f,
            0.10f to "The commonest organism found here is",
            0.10f to "E. coli, followed some way behind by",
            0.10f to "K. pneumoniae in most hospital series",
        )
        assertNull(ListShape.detect(p, p.all()!!))
    }

    @Test
    fun twoColumnsOfOnePageShareTheirLevels() {
        val p = outlinePage(0f, 0.10f to "A. one", 0.13f to "1. sub", 0f to "^", 0.55f to "B. two", 0.58f to "1. sub again")
        val s = ListShape.detect(p, p.all()!!)!!
        assertEquals(listOf(0, 1, 0, 1), s.items.map { it.level })
    }
}
