package app.dokinote.annot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Monospaced test pages: a character is 0.01 wide, a line 0.02 tall, lines 0.03 apart. */
private fun page(vararg blocks: List<String>, xOffset: Float = 0.1f, yStart: Float = 0.1f): PageText {
    val b = PageTextBuilder(0)
    var y = yStart
    for (block in blocks) {
        b.beginBlock()
        for (line in block) {
            b.beginLine()
            var x = xOffset
            var i = 0
            while (i < line.length) {
                val cp = line.codePointAt(i)
                b.addChar(cp, x, y, x + 0.01f, y, x, y + 0.02f, x + 0.01f, y + 0.02f)
                x += 0.01f
                i += Character.charCount(cp)
            }
            b.endLine()
            y += 0.03f
        }
        y += 0.03f
    }
    return b.build()
}

class PageTextTest {
    @Test
    fun separatorsAndLines() {
        val p = page(listOf("ab", "cd"), listOf("ef"))
        assertEquals("ab\ncd\n\nef", p.text)
        assertEquals(3, p.lineCount)
        assertEquals(-1, p.lineOf(2))
        assertEquals(1, p.lineOf(3))
        assertEquals(8 * p.length, p.quads.size)
    }

    @Test
    fun emptyLineLeavesNoSeparator() {
        val b = PageTextBuilder(0)
        b.beginBlock()
        b.beginLine(); b.addChar('a'.code, 0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f); b.endLine()
        b.beginLine(); b.endLine()
        b.beginLine(); b.addChar('b'.code, 0f, 2f, 1f, 2f, 0f, 3f, 1f, 3f); b.endLine()
        val p = b.build()
        assertEquals("a\nb", p.text)
        assertEquals(2, p.lineCount)
    }

    @Test
    fun caretFollowsThePoint() {
        val p = page(listOf("hello world"))
        // x = 0.1 + 0.01*i; the middle of the 'w' (index 6) is 0.165
        assertEquals(6, p.caretAt(0.162f, 0.11f))
        assertEquals(7, p.caretAt(0.168f, 0.11f))
        assertEquals(0, p.caretAt(0.0f, 0.11f))
        assertEquals(11, p.caretAt(0.9f, 0.11f)) // right of the line: after the last character
        assertEquals(6, p.charAt(0.165f, 0.11f))
    }

    @Test
    fun touchRightOfAShortLastLineStaysOnThatLine() {
        val p = page(listOf("a long first line here", "end"))
        val i = p.caretAt(0.8f, 0.14f) // second line's height, far to the right
        assertEquals(p.lineEnd[1], i)
    }

    @Test
    fun twoColumnsAreSeparatedByDistance() {
        val b = PageTextBuilder(0)
        fun col(x0: Float, text: String) {
            b.beginBlock(); b.beginLine()
            text.forEachIndexed { i, c -> val x = x0 + i * 0.01f; b.addChar(c.code, x, 0.1f, x + 0.01f, 0.1f, x, 0.12f, x + 0.01f, 0.12f) }
            b.endLine()
        }
        col(0.1f, "left"); col(0.6f, "right")
        val p = b.build()
        assertEquals(6, p.charAt(0.605f, 0.11f)) // 'r' of "right": "left" + 2 separator characters
        assertEquals(0, p.charAt(0.1f, 0.11f))
    }

    @Test
    fun wordsApostrophesAndNumbers() {
        val p = page(listOf("don't stop 3.14, ok"))
        assertEquals(TextSpan(0, 5), p.wordAt(1))          // don't
        assertEquals(TextSpan(6, 10), p.wordAt(7))         // stop
        assertEquals(TextSpan(11, 15), p.wordAt(12))       // 3.14
        assertEquals(TextSpan(15, 16), p.wordAt(15))       // the comma alone
    }

    @Test
    fun blankTakesTheWordBeforeIt() {
        val p = page(listOf("ab cd"))
        assertEquals(TextSpan(0, 2), p.wordAt(2))
    }

    @Test
    fun bengaliMarksStayInTheWord() {
        val p = page(listOf("বাংলা ভাষা"))
        val first = p.wordAt(1)
        assertNotNull(first)
        assertEquals("বাংলা", p.text.substring(first.start, first.end))
        val second = p.wordAt(p.length - 1)
        assertNotNull(second)
        assertEquals("ভাষা", p.text.substring(second.start, second.end))
    }

    @Test
    fun surrogatePairsAreNotSplit() {
        val p = page(listOf("a😀b")) // a, grinning face, b
        assertEquals(4, p.length)
        assertEquals(TextSpan(1, 3), p.wordAt(2)) // low surrogate index maps to the pair; emoji is "punctuation"
    }

    @Test
    fun wordAtBlankLineIsNull() {
        val p = page(listOf("  "))
        // all blank: the builder keeps the two blanks as a line
        assertNull(p.wordAt(0))
    }

    @Test
    fun blockAndPageSpans() {
        val p = page(listOf("one", "two"), listOf("three"))
        assertEquals(TextSpan(0, 7), p.blockAt(1))
        assertEquals(TextSpan(9, 14), p.blockAt(10))
        assertEquals(TextSpan(0, 14), p.all())
    }

    @Test
    fun quadsPerLineAreTrimmed() {
        val p = page(listOf("ab cd", "ef gh"))
        val q = p.quadsOf(TextSpan(1, 8)) // "b cd\nef"... crosses lines
        assertEquals(16, q.size)
        // first segment starts at 'b' (index 1): ul.x = 0.11
        assertEquals(0.11f, q[0], 1e-5f)
        // trailing blank of a segment is trimmed: range "ab " has the quad ending after 'b'
        val q2 = p.quadsOf(TextSpan(0, 3))
        assertEquals(8, q2.size)
        assertEquals(0.12f, q2[2], 1e-5f) // ur.x of 'b'
    }

    @Test
    fun proseRepairsHyphenationAndBlocks() {
        val p = page(listOf("This is an informa-", "tion text. Next"), listOf("Second block"))
        assertEquals("This is an information text. Next\n\nSecond block", p.proseOf(p.all()!!))
    }

    @Test
    fun proseKeepsHyphenBeforeUppercaseAndDigits() {
        val p = page(listOf("well-", "Known and 10-", "20 range"))
        assertEquals("well- Known and 10- 20 range", p.proseOf(p.all()!!))
    }

    @Test
    fun linesKeepBreaks() {
        val p = page(listOf("line one", "line two"), listOf("para"))
        assertEquals("line one\nline two\n\npara", p.linesOf(p.all()!!))
    }

    @Test
    fun ligaturesAndNormalisation() {
        val p = page(listOf("e\uFB03cient  \u00A0 te\u0301st"))
        assertEquals("efficient t\u00E9st", p.proseOf(p.all()!!)) // ffi ligature expanded, blanks collapsed, NFC
    }

    @Test
    fun contextCollapsesWhitespace() {
        val p = page(listOf("alpha beta", "gamma delta"))
        val span = TextSpan(p.text.indexOf("gamma"), p.text.indexOf("gamma") + 5)
        val (before, after) = p.contextOf(span, 8)
        assertEquals("ha beta ", before)
        assertEquals(" delta", after)
    }

    @Test
    fun charNearIgnoresFarPoints() {
        val p = page(listOf("hello world"))
        // text spans x 0.10..0.21, y 0.10..0.12
        assertEquals(6, p.charNear(0.165f, 0.11f, 0.02f, 0.02f))
        assertEquals(-1, p.charNear(0.165f, 0.30f, 0.02f, 0.02f)) // far below
        assertEquals(-1, p.charNear(0.60f, 0.11f, 0.02f, 0.02f)) // far to the right
        assertEquals(10, p.charNear(0.22f, 0.11f, 0.02f, 0.02f)) // just past the end, within slack
    }
}
