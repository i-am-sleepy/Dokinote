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
    private val esc = { t: String -> NoteMarkdown.escape(t) }

    @Test
    fun markdownTwinsUseOnlyPlainObsidianSyntax() {
        assertEquals("==x==", Marks.markdown("highlight", "x", esc))
        assertEquals("~~x~~", Marks.markdown("strike", "x", esc))
        assertEquals("<u>x</u>", Marks.markdown("underline", "x", esc))
        assertEquals("`x`", Marks.markdown("squiggly", "x", esc))
        assertEquals("x", Marks.markdown("note", "x", esc))
        // Text is escaped for Markdown, except inside the code span of a squiggly mark, which shows its text as it is.
        assertEquals("==a \\*b\\*==", Marks.markdown("highlight", "a *b*", esc))
        assertEquals("`a *b* <c>`", Marks.markdown("squiggly", "a *b* <c>", esc))
        assertEquals("`` a`b ``", Marks.markdown("squiggly", "a`b", esc))
        assertEquals("<u>a 50\\%\\%</u>", Marks.markdown("squiggly", "a 50%%", esc))
        // Never a colour or a style: the colour lives in the PDF only.
        for (t in Marks.types) assertFalse(Marks.markdown(t, "x", esc).contains("style"), t)
    }

    @Test
    fun onlyStrikethroughStaysOutOfNotesByDefault() {
        assertFalse(Marks.inNoteByDefault("strike"))
        for (t in listOf("highlight", "underline", "squiggly")) assertTrue(Marks.inNoteByDefault(t), t)
    }

    @Test
    fun theInNoteFlagRoundTripsAndPlainRecordsDoNotChange() {
        val a = mark("strike", "#ff1744").copy(inNote = false)
        assertTrue(a.toJsonText().contains("\"note\": false") || a.toJsonText().contains("\"note\":false"), a.toJsonText())
        val b = Annotation.fromJsonText(a.toJsonText())
        assertFalse(b.inNote)
        assertEquals(a.toJsonText(), b.toJsonText())
        val c = mark("highlight", "#ffd600")
        assertTrue(Annotation.fromJsonText(c.toJsonText()).inNote)
        assertFalse(c.toJsonText().contains("\"note\": false") || c.toJsonText().contains("\"note\":false"))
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
        // A colour changes nothing in the note: the same highlight twin for every colour.
        assertTrue(NoteMarkdown.renderExtract(mark("highlight", "#00e676")).body.startsWith("==the \\*key\\* idea== [p.3]"))
        val sq = NoteMarkdown.renderExtract(mark("squiggly", "#ff1744", text = "the key idea"))
        assertTrue(sq.body.startsWith("`the key idea` [p.3]"), sq.body)
        val withNote = NoteMarkdown.renderExtract(mark("strike", "#ff1744", note = "wrong"))
        assertTrue(withNote.body.startsWith("~~the \\*key\\* idea~~ [p.3]"), withNote.body)
        assertTrue(withNote.body.contains("\n\nwrong ^dk-aaaaaaaa"), withNote.body)
        // The same text without a mark is the plain paragraph it always was.
        val plain = NoteMarkdown.renderExtract(mark("", ""))
        assertTrue(plain.body.startsWith("the \\*key\\* idea [p.3]"), plain.body)
    }

    @Test
    fun previewDropsTheHtmlOfMarks() {
        val b = NoteMarkdown.renderExtract(mark("underline", "#00e676")).body
        assertEquals("the \\*key\\* idea [p.3]", NoteMarkdown.preview(b))
        // Blocks written by the first version of marks (coloured styles) still read well.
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

    @Test
    fun tightQuadsAreShorterAndKeepTheirWidth() {
        // One upright quad: x 0.1..0.5, y 0.20..0.24 (height 0.04)
        val q = floatArrayOf(0.1f, 0.20f, 0.5f, 0.20f, 0.1f, 0.24f, 0.5f, 0.24f)
        val t = Marks.tight(q)
        assertEquals(q.size, t.size)
        assertEquals(0.204f, t[1], 1e-5f); assertEquals(0.204f, t[3], 1e-5f) // top moved down by 10 %
        assertEquals(0.2372f, t[5], 1e-5f); assertEquals(0.2372f, t[7], 1e-5f) // bottom moved up by 7 %
        for (i in listOf(0, 2, 4, 6)) assertEquals(q[i], t[i], 1e-6f) // x untouched
        assertEquals(0.20f, q[1], 0f) // the input is not changed
        // Two lines of a selection 0.038 apart with 0.044 tall boxes (as measured) no longer overlap after trimming.
        val a = floatArrayOf(0.1f, 0.100f, 0.9f, 0.100f, 0.1f, 0.144f, 0.9f, 0.144f)
        val b = floatArrayOf(0.1f, 0.138f, 0.9f, 0.138f, 0.1f, 0.182f, 0.9f, 0.182f)
        assertTrue(a[5] > b[1]) // they overlapped
        assertTrue(Marks.tight(a)[5] < Marks.tight(b)[1])
    }

    @Test
    fun tightQuadsFollowRotatedText() {
        // Text running upwards (rotated 90 degrees): the quad's "height" runs along x.
        val q = floatArrayOf(0.30f, 0.50f, 0.30f, 0.20f, 0.34f, 0.50f, 0.34f, 0.20f)
        val t = Marks.tight(q)
        assertEquals(0.304f, t[0], 1e-5f) // upper-left moved toward lower-left along x
        assertEquals(0.3372f, t[4], 1e-5f)
        for (i in listOf(1, 3, 5, 7)) assertEquals(q[i], t[i], 1e-6f) // y untouched
    }

    @Test
    fun opacityOfUsesTheRecordedStrengthOrTheOldDefault() {
        val old = mark("highlight", "#ffd600")
        assertEquals(0.4f, Marks.opacityOf(old), 1e-6f) // a record from before opacity existed
        assertEquals(0.65f, Marks.opacityOf(old.copy(opacity = 65)), 1e-6f)
        assertEquals(1f, Marks.opacityOf(mark("underline", "#ff0000")), 1e-6f)
        assertEquals(0.05f, Marks.opacityOf(old.copy(opacity = 1)), 1e-6f) // never fully invisible
        assertEquals(65, Marks.defaultOpacity("highlight"))
        assertEquals(100, Marks.defaultOpacity("squiggly"))
        val back = Annotation.fromJsonText(old.copy(opacity = 65).toJsonText())
        assertEquals(65, back.opacity)
        assertEquals(0, Annotation.fromJsonText(old.toJsonText()).opacity)
        assertFalse(old.toJsonText().contains("opacity"))
    }

    @Test
    fun theDefaultPaletteHasTheStrongColoursAndEveryDefaultIsOnIt() {
        assertTrue("#00ff00" in Marks.palette && "#00ffff" in Marks.palette && "#ff0000" in Marks.palette)
        for (t in Marks.types) assertTrue(Marks.defaultColor(t) in Marks.palette, t)
    }

    @Test
    fun colourListsKeepValidColoursNewestFirstAndToggle() {
        assertEquals("#ff0000", Marks.hex(0xff0000))
        assertEquals("#00000f", Marks.hex(0x00000f))
        assertEquals("Cyan", Marks.colorName("#00FFFF"))
        assertEquals("#123ABC", Marks.colorName("#123abc"))
        assertEquals(listOf("#ff0000", "#00ff00"), Marks.colorList(" #FF0000 ,nonsense, #00ff00,#ff0000,#12"))
        var recent = ""
        recent = Marks.addRecentColor(recent, "#ff0000")
        recent = Marks.addRecentColor(recent, "#00ff00")
        recent = Marks.addRecentColor(recent, "#FF0000") // used again: moves to the front, no repeat
        assertEquals("#ff0000,#00ff00", recent)
        assertEquals(recent, Marks.addRecentColor(recent, "red")) // not a colour: unchanged
        val many = (1..20).fold("") { acc, i -> Marks.addRecentColor(acc, Marks.hex(i * 1000)) }
        assertEquals(12, Marks.colorList(many).size)
        assertEquals(Marks.hex(20000), Marks.colorList(many).first())
        var fav = Marks.toggleColor("", "#2979ff")
        fav = Marks.toggleColor(fav, "#ff4081")
        assertEquals("#2979ff,#ff4081", fav)
        assertEquals("#ff4081", Marks.toggleColor(fav, "#2979FF")) // toggled off
    }

    @Test
    fun styleChangesColourAndStrengthAndWritesTheMarkAgain() {
        val m = mark("highlight", "#ffd600", pdf = "written")
        val all = listOf(m)
        val out = Edits.style(all, m.id, "dev", "t2", color = "#00FFFF", opacity = 150).single()
        assertEquals("#00ffff", out.color)
        assertEquals(100, out.opacity) // clamped
        assertEquals("pending", out.pdf)
        assertEquals(m.rev.n + 1, out.rev.n)
        // colour only keeps the strength, strength only keeps the colour
        val c = Edits.style(listOf(m.copy(opacity = 65)), m.id, "dev", color = "#ff0000").single()
        assertEquals(65, c.opacity)
        val o = Edits.style(all, m.id, "dev", opacity = 2).single()
        assertEquals("#ffd600", o.color)
        assertEquals(5, o.opacity)
        // nothing to change, a bad colour, a plain extract, a deleted mark
        assertTrue(Edits.style(all, m.id, "dev", color = "#ffd600").isEmpty())
        assertTrue(Edits.style(all, m.id, "dev", color = "yellow").isEmpty())
        assertTrue(Edits.style(listOf(m.copy(mark = "")), m.id, "dev", color = "#ff0000").isEmpty())
        assertTrue(Edits.style(listOf(m.copy(deleted = true)), m.id, "dev", color = "#ff0000").isEmpty())
        // the strength is part of what the hash covers
        assertFalse(m.contentHash() == out.copy(color = m.color).contentHash())
    }

    @Test
    fun changingTheTypeKeepsTheLookAndMovesTheDefaultStrength() {
        val m = mark("highlight", "#00ffff", pdf = "written").copy(opacity = 65)
        val u = Edits.style(listOf(m), m.id, "dev", type = "underline").single()
        assertEquals("underline", u.mark)
        assertEquals("#00ffff", u.color)
        assertEquals(100, u.opacity) // the highlight default (65) becomes the line default (100)
        assertTrue(u.inNote)
        assertEquals("pending", u.pdf)
        // a strength the user chose is kept; a legacy mark (0) stays legacy
        assertEquals(50, Edits.style(listOf(m.copy(opacity = 50)), m.id, "dev", type = "squiggly").single().opacity)
        assertEquals(0, Edits.style(listOf(m.copy(opacity = 0)), m.id, "dev", type = "underline").single().opacity)
        // strikethrough stays out of notes unless the caller says otherwise
        assertFalse(Edits.style(listOf(m), m.id, "dev", type = "strike").single().inNote)
        assertTrue(Edits.style(listOf(m), m.id, "dev", type = "strike", inNote = true).single().inNote)
        // the same type, or a type that does not exist, changes nothing
        assertTrue(Edits.style(listOf(m), m.id, "dev", type = "highlight").isEmpty())
        assertTrue(Edits.style(listOf(m), m.id, "dev", type = "ink").isEmpty())
    }

    @Test
    fun resizingAMarkMovesItsEndsAndKeepsTheRest() {
        val m = mark("underline", "#00ffff", "the key idea", note = "why", pdf = "written").copy(opacity = 80)
        val q = floatArrayOf(0.1f, 0.1f, 0.4f, 0.1f, 0.1f, 0.12f, 0.4f, 0.12f)
        val wider = Anchor(3, q, Quote("the key idea of the book", "a ", " b"), 10, 34)
        val r = Edits.resize(listOf(m), m.id, "dev", anchor = wider).single()
        assertEquals(10, r.anchor!!.start)
        assertEquals(34, r.anchor!!.end)
        assertEquals("the key idea of the book", r.anchor!!.quote.exact)
        assertEquals("underline", r.mark)
        assertEquals("#00ffff", r.color)
        assertEquals(80, r.opacity)
        assertEquals("why", r.note)
        assertEquals("pending", r.pdf) // written into the PDF again
        assertEquals(2, r.rev.n)
        // nothing to do: same extent, blank text, a deleted record
        assertTrue(Edits.resize(listOf(m), m.id, "dev", anchor = Anchor(3, q, Quote("x"), 10, 22)).isEmpty())
        assertEquals(4, Edits.resize(listOf(m), m.id, "dev", anchor = Anchor(4, q, Quote("x"), 10, 34)).single().anchor!!.page) // another page is a new extent
        assertTrue(Edits.resize(listOf(m), m.id, "dev", anchor = Anchor(3, q, Quote("  "), 10, 34)).isEmpty())
        assertTrue(Edits.resize(listOf(m.copy(deleted = true)), m.id, "dev", anchor = wider).isEmpty())
        // a plain extract can be resized too, and is not written into the PDF
        val plain = Edits.resize(listOf(m.copy(mark = "", pdf = "")), m.id, "dev", anchor = wider).single()
        assertEquals(34, plain.anchor!!.end)
        assertEquals("", plain.pdf)
    }
}
