package app.dokinote.annot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OutlineEditTest {
    private fun row(key: Long, title: String, level: Int, page: Int = key.toInt()) =
        OutlineRow(key, title, page, 0.3f, level, num = (key + 100).toInt())

    /** 1 Intro / 2 Cells (2.1 Membrane, 2.2 Nucleus (2.2.1 Pore)) / 3 Heart */
    private fun book() = listOf(
        row(1, "Intro", 0), row(2, "Cells", 0), row(3, "Membrane", 1), row(4, "Nucleus", 1), row(5, "Pore", 2), row(6, "Heart", 0),
    )

    private fun titles(rows: List<OutlineRow>) = rows.map { "${"-".repeat(it.level)}${it.title}" }

    @Test
    fun subtreeAndParent() {
        val b = book()
        assertEquals(5, OutlineOps.end(b, 1))
        assertEquals(5, OutlineOps.end(b, 3))
        assertTrue(OutlineOps.hasChildren(b, 1))
        assertFalse(OutlineOps.hasChildren(b, 0))
        assertEquals(1, OutlineOps.parent(b, 3))
        assertEquals(3, OutlineOps.parent(b, 4))
        assertEquals(-1, OutlineOps.parent(b, 5))
    }

    @Test
    fun collapsingHidesTheChildren() {
        val b = book()
        assertEquals(listOf(0, 1, 5), OutlineOps.visible(b, setOf(2L)))
        assertEquals(listOf(0, 1, 2, 3, 5), OutlineOps.visible(b, setOf(4L)))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), OutlineOps.visible(b, emptySet()))
        // the row being dragged hides its children
        assertEquals(listOf(0, 1, 2, 3, 5), OutlineOps.visible(b, emptySet(), held = 4L))
        assertEquals(setOf(2L, 4L), OutlineOps.parents(b))
    }

    @Test
    fun searchIgnoresCaseAndBlanks() {
        val b = book()
        assertEquals(listOf(2), OutlineOps.search(b, " MEM "))
        assertEquals(listOf(3), OutlineOps.search(b, "nucleus"))
        assertEquals(emptyList(), OutlineOps.search(b, "   "))
        assertEquals(listOf(1), OutlineOps.search(b, "cell"))
    }

    @Test
    fun deleteTakesTheChildrenAlong() {
        assertEquals(listOf("Intro", "Heart"), OutlineOps.delete(book(), setOf(2L)).map { it.title })
        assertEquals(listOf("Intro", "Cells", "Membrane", "Heart"), OutlineOps.delete(book(), setOf(4L)).map { it.title })
        // a selected child under a selected parent goes once
        assertEquals(listOf("Intro", "Heart"), OutlineOps.delete(book(), setOf(2L, 4L)).map { it.title })
    }

    @Test
    fun editKeepsThePositionUnlessThePageChanges() {
        val b = book()
        val same = OutlineOps.edit(b, 3L, "Cell membrane", 3)
        assertEquals("Cell membrane", same[2].title)
        assertEquals(0.3f, same[2].y)
        assertTrue(same[2].keepsDestination)
        val moved = OutlineOps.edit(b, 3L, "Membrane", 9)
        assertEquals(0f, moved[2].y)
        assertFalse(moved[2].keepsDestination)
        assertEquals(3, moved[2].origPage)
    }

    @Test
    fun addAfterInsideOrAtTheEnd() {
        val b = book()
        assertEquals(
            listOf("Intro", "Cells", "-Membrane", "-Nucleus", "--Pore", "New", "Heart"),
            titles(OutlineOps.add(b, 2L, Place.AFTER, 50, "New", 7)),
        )
        assertEquals(
            listOf("Intro", "Cells", "-Membrane", "-Nucleus", "--Pore", "-New", "Heart"),
            titles(OutlineOps.add(b, 2L, Place.INSIDE, 50, "New", 7)),
        )
        val end = OutlineOps.add(b, null, Place.AFTER, 50, "Last", 9)
        assertEquals("Last", end.last().title)
        assertEquals(0, end.last().level)
        assertEquals(0, end.last().num)
        assertEquals(7, OutlineOps.add(b, 2L, Place.AFTER, 50, "New", 7)[5].page)
        assertTrue(OutlineOps.wellFormed(OutlineOps.add(b, 5L, Place.INSIDE, 50, "Deep", 1)))
    }

    @Test
    fun moveIntoAnotherParent() {
        val b = book()
        // Heart goes inside Intro
        assertEquals(listOf("Intro", "-Heart", "Cells", "-Membrane", "-Nucleus", "--Pore"), titles(OutlineOps.moveInto(b, setOf(6L), 1L)))
        // Cells with its children go inside Heart: levels shift together
        assertEquals(
            listOf("Intro", "Heart", "-Cells", "--Membrane", "--Nucleus", "---Pore"),
            titles(OutlineOps.moveInto(b, setOf(2L), 6L)),
        )
        // to the top level (null target): Pore leaves Nucleus
        assertEquals(listOf("Intro", "Cells", "-Membrane", "-Nucleus", "Heart", "Pore"), titles(OutlineOps.moveInto(b, setOf(5L), null)))
        // into its own subtree: nothing happens
        assertEquals(b, OutlineOps.moveInto(b, setOf(2L), 4L))
        assertEquals(b, OutlineOps.moveInto(b, setOf(2L), 2L))
        assertTrue(OutlineOps.wellFormed(OutlineOps.moveInto(b, setOf(3L, 6L), 1L)))
    }

    @Test
    fun swapWithTheNeighbourOnTheSameLevel() {
        val b = book()
        assertEquals(listOf("Intro", "Heart", "Cells", "-Membrane", "-Nucleus", "--Pore"), titles(OutlineOps.swap(b, 6L, false)))
        assertEquals(listOf("Intro", "Heart", "Cells", "-Membrane", "-Nucleus", "--Pore"), titles(OutlineOps.swap(b, 2L, true)))
        assertEquals(listOf("Cells", "-Membrane", "-Nucleus", "--Pore", "Intro", "Heart"), titles(OutlineOps.swap(b, 1L, true)))
        assertEquals(listOf("Intro", "Cells", "-Nucleus", "--Pore", "-Membrane", "Heart"), titles(OutlineOps.swap(b, 3L, true)))
        // no neighbour: unchanged
        assertEquals(b, OutlineOps.swap(b, 1L, false))
        assertEquals(b, OutlineOps.swap(b, 6L, true))
        assertEquals(b, OutlineOps.swap(b, 5L, true))
        assertEquals(b, OutlineOps.swap(b, 3L, false))
    }

    @Test
    fun siblingsAreFoundOnTheSameLevelOnly() {
        val b = book()
        assertEquals(2L, OutlineOps.sibling(b, 1L, true))
        assertEquals(6L, OutlineOps.sibling(b, 2L, true))
        assertEquals(1L, OutlineOps.sibling(b, 2L, false))
        assertEquals(3L, OutlineOps.sibling(b, 4L, false))
        assertNull(OutlineOps.sibling(b, 4L, true))
        assertNull(OutlineOps.sibling(b, 5L, false))
    }

    @Test
    fun topmostDropsRowsHeldBySelectedOnes() {
        assertEquals(listOf(2L, 6L), OutlineOps.topmost(book(), setOf(2L, 4L, 5L, 6L)))
    }

    @Test
    fun wellFormedRejectsLevelJumps() {
        assertTrue(OutlineOps.wellFormed(book()))
        assertFalse(OutlineOps.wellFormed(listOf(row(1, "a", 1))))
        assertFalse(OutlineOps.wellFormed(listOf(row(1, "a", 0), row(2, "b", 2))))
        assertTrue(OutlineOps.wellFormed(emptyList()))
    }

    @Test
    fun currentIsTheLastRowAtOrBeforeThePage() {
        val b = book()
        assertEquals(-1, OutlineOps.current(b, 0))
        assertEquals(2, OutlineOps.current(b, 3))
        assertEquals(5, OutlineOps.current(b, 99))
    }

    @Test
    fun bookmarksStayInPageOrderWhenAdded() {
        var l = emptyList<Bookmark>()
        l = BookmarkOps.add(l, Bookmark("a", "", 10))
        l = BookmarkOps.add(l, Bookmark("b", "", 2))
        l = BookmarkOps.add(l, Bookmark("c", "Key figure", 10))
        assertEquals(listOf("b", "a", "c"), l.map { it.id })
        assertEquals("Page 11", l[1].label())
        assertEquals("Key figure", l[2].label())
        assertEquals("b", BookmarkOps.at(l, 2)?.id)
        assertNull(BookmarkOps.at(l, 5))
    }

    @Test
    fun bookmarksRenameRemoveAndSwap() {
        val l = listOf(Bookmark("a", "", 1), Bookmark("b", "", 2), Bookmark("c", "", 3))
        assertEquals("", BookmarkOps.rename(l, "b", "  ")[1].title)
        assertEquals("Nice", BookmarkOps.rename(l, "b", " Nice ")[1].title)
        assertEquals(listOf("a"), BookmarkOps.remove(l, setOf("b", "c")).map { it.id })
        assertEquals(listOf("b", "a", "c"), BookmarkOps.swap(l, "a", true).map { it.id })
        assertEquals(listOf("a", "c", "b"), BookmarkOps.swap(l, "c", false).map { it.id })
        assertEquals(l, BookmarkOps.swap(l, "a", false))
        assertEquals(l, BookmarkOps.swap(l, "c", true))
        assertEquals("b", BookmarkOps.neighbour(l, "a", true))
        assertNull(BookmarkOps.neighbour(l, "c", true))
        assertNull(BookmarkOps.neighbour(l, "zz", true))
    }
}
