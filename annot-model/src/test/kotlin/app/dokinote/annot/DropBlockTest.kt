package app.dokinote.annot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DropBlockTest {
    /** Four blocks of one line each: a heading, two paragraphs and a footer. */
    private fun page(): PageText {
        val b = PageTextBuilder(0)
        var y = 0.1f
        for (line in listOf("Page heading", "first paragraph", "second paragraph", "footer 12")) {
            b.beginBlock()
            b.beginLine()
            var x = 0.1f
            for (c in line) {
                b.addChar(c.code, x, y, x + 0.01f, y, x, y + 0.02f, x + 0.01f, y + 0.02f)
                x += 0.01f
            }
            b.endLine()
            y += 0.1f
        }
        return b.build()
    }

    @Test
    fun blocksOfListsTheBlocksASpanTouchesClippedToIt() {
        val t = page()
        val all = t.all()!!
        val blocks = t.blocksOf(all)
        assertEquals(4, blocks.size)
        assertEquals(listOf("Page heading", "first paragraph", "second paragraph", "footer 12"), blocks.map { t.text.substring(it.second.start, it.second.end) })
        // starting in the middle of the second block clips it
        val from = t.text.indexOf("paragraph")
        val clipped = t.blocksOf(TextSpan(from, all.end))
        assertEquals(3, clipped.size)
        assertEquals("paragraph", t.text.substring(clipped[0].second.start, clipped[0].second.end))
    }

    @Test
    fun droppingTheEdgeBlocksLeavesOneSpan() {
        val t = page()
        val all = t.all()!!
        val blocks = t.blocksOf(all)
        val kept = t.without(all, setOf(blocks.first().first, blocks.last().first))
        assertEquals(1, kept.size)
        assertEquals(blocks[1].second.start, kept[0].start)
        assertTrue(t.proseOf(kept[0]).startsWith("first paragraph"))
        assertTrue(t.proseOf(kept[0]).endsWith("second paragraph"))
    }

    @Test
    fun droppingAMiddleBlockSplitsTheSpan() {
        val t = page()
        val all = t.all()!!
        val blocks = t.blocksOf(all)
        val kept = t.without(all, setOf(blocks[1].first))
        assertEquals(2, kept.size)
        assertEquals("Page heading", t.proseOf(kept[0]))
        assertTrue(t.proseOf(kept[1]).startsWith("second paragraph"))
        assertTrue(t.proseOf(kept[1]).endsWith("footer 12"))
    }

    @Test
    fun nothingDroppedKeepsTheSpanAsItIs() {
        val t = page()
        val all = t.all()!!
        assertEquals(listOf(all), t.without(all, emptySet()))
        assertEquals(emptyList(), t.without(all, t.blocksOf(all).map { it.first }.toSet()))
    }

    @Test
    fun theBlockIdOfACharacterIsItsBlocks() {
        val t = page()
        val blocks = t.blocksOf(t.all()!!)
        assertEquals(blocks[2].first, t.blockIdAt(blocks[2].second.start + 3))
        assertEquals(-1, t.blockIdAt(10_000))
    }
}
