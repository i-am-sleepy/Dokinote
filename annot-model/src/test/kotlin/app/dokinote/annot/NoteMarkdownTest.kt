package app.dokinote.annot

import app.dokinote.annot.NoteMarkdown.Outcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val DOC = "11111111-2222-3333-4444-555555555555"

private fun extract(
    id: String, page: Int, start: Int, text: String, role: String = "paragraph", note: String = "", n: Int = 1,
) = Annotation(
    id = id, doc = DOC, kind = "extract", role = role, note = note,
    anchor = Anchor(page, floatArrayOf(0.1f, 0.1f, 0.2f, 0.1f, 0.1f, 0.12f, 0.2f, 0.12f), Quote(text, "pre ", " post"), start, start + text.length),
    rev = Rev(n, "2026-12-02T00:00:00Z", "dev"),
)

class JsonTest {
    @Test
    fun roundTripKeepsTypesAndOrder() {
        val src = """{"b":1,"a":[1,2.5,"x\n\"y\"",true,null,{"k":-3}],"s":"é😀"}"""
        val v = Json.parseObject(src)
        assertEquals(listOf("b", "a", "s"), v.keys.toList())
        assertEquals(1L, v["b"])
        val again = Json.parseObject(Json.write(v))
        assertEquals(v, again)
        assertEquals("é😀", again["s"])
        assertEquals(v, Json.parseObject(Json.write(v, pretty = false)))
    }

    @Test
    fun badInputThrows() {
        for (bad in listOf("{", "[1,]", "{\"a\" 1}", "tru", "\"abc", "1 2", "{\"a\":1}x")) {
            val failed = try { Json.parse(bad); false } catch (e: Json.JsonException) { true }
            assertTrue(failed, bad)
        }
    }

    @Test
    fun controlCharactersAreEscaped() {
        val text = Json.write(mapOf("a" to "x\u0001y\ttab"), pretty = false)
        assertEquals("{\"a\":\"x\\u0001y\\ttab\"}", text)
        assertEquals("x\u0001y\ttab", Json.parseObject(text)["a"])
    }
}

class RecordsTest {
    @Test
    fun annotationRoundTripPreservesUnknownFields() {
        val a = extract("aaaaaaaa-0000-0000-0000-000000000001", 12, 40, "Some text").copy(tags = listOf("exam"))
        val m = LinkedHashMap(a.toJson())
        m["future"] = linkedMapOf("x" to 1)
        (m["content"] as MutableMap<String, Any?>)["props"] = linkedMapOf("color" to "red")
        val back = Annotation.fromJsonText(Json.write(m))
        assertEquals(a.id, back.id)
        assertEquals(12, back.anchor?.page)
        assertEquals("Some text", back.anchor?.quote?.exact)
        assertEquals(" post", back.anchor?.quote?.suffix)
        assertEquals(40, back.anchor?.start)
        assertEquals(listOf("exam"), back.tags)
        assertEquals(linkedMapOf("x" to 1L), back.extra["future"])
        assertNotNull(back.contentExtra["props"])
        val written = Json.parseObject(back.toJsonText())
        assertEquals(1L, ((written["future"]) as Map<*, *>)["x"])
        assertEquals("red", (((written["content"]) as Map<*, *>)["props"] as Map<*, *>)["color"])
    }

    @Test
    fun listRoundTrip() {
        val l = Annotation(
            id = "bbbbbbbb-0000-0000-0000-000000000001", doc = DOC, kind = "list", title = "Key ideas", ordered = true,
            items = listOf(ListItem("x", 0), ListItem("y", 1, "why")), rev = Rev(1, "t", "d"),
        )
        val back = Annotation.fromJsonText(l.toJsonText())
        assertEquals("list", back.kind)
        assertTrue(back.ordered)
        assertEquals(l.items, back.items)
        assertEquals("Key ideas", back.title)
    }

    @Test
    fun contentHashChangesWithContentOnly() {
        val a = extract("id1", 1, 0, "abc")
        assertEquals(a.contentHash(), a.copy(rev = Rev(9, "later", "other")).contentHash())
        assertFalse(a.contentHash() == a.copy(note = "n").contentHash())
        assertFalse(a.contentHash() == a.copy(role = "quote").contentHash())
    }

    @Test
    fun docRecordRoundTrip() {
        val d = DocRecord(DOC, "Title", "fp", 10, listOf("/a/b.pdf"), "PDF Notes/Title.md", "t", mapOf("zz" to 5L))
        val back = DocRecord.fromJsonText(d.toJsonText())
        assertEquals(d, back)
    }

    @Test
    fun bboxCoversAllQuads() {
        val a = Anchor(1, floatArrayOf(0.1f, 0.2f, 0.3f, 0.2f, 0.1f, 0.25f, 0.3f, 0.25f, 0.5f, 0.4f, 0.6f, 0.4f, 0.5f, 0.45f, 0.6f, 0.45f), Quote("x"), 0, 1)
        assertEquals(listOf(0.1f, 0.2f, 0.6f, 0.45f), a.bbox().toList())
    }
}

class NoteMarkdownTest {
    @Test
    fun escapeProtectsMarkdown() {
        assertEquals("a \\* b \\_c\\_", NoteMarkdown.escape("a * b _c_"))
        assertEquals("\\#include and \\#1", NoteMarkdown.escape("#include and #1"))
        assertEquals("costs \\\$5 and \\\$6", NoteMarkdown.escape("costs \$5 and \$6"))
        assertEquals("x \\=\\= y", NoteMarkdown.escape("x == y"))
        assertEquals("100\\%\\%", NoteMarkdown.escape("100%%"))
        assertEquals("\\- not a list", NoteMarkdown.escape("- not a list"))
        assertEquals("1\\. not a list", NoteMarkdown.escape("1. not a list"))
        assertEquals("\\> not a quote", NoteMarkdown.escape("> not a quote"))
        assertEquals("plain text, with (punctuation).", NoteMarkdown.escape("plain text, with (punctuation)."))
    }

    @Test
    fun paragraphBlock() {
        val r = NoteMarkdown.renderExtract(extract("aaaaaaaa-1111-0000-0000-000000000001", 12, 40, "Hello world"))
        assertEquals(
            "Hello world [p.12](dokinote://open?doc=$DOC&page=12&ann=aaaaaaaa-1111-0000-0000-000000000001) ^dk-aaaaaaaa",
            r.body,
        )
        assertEquals(12, r.page)
        assertEquals(40, r.offset)
        assertTrue(r.full.startsWith("%% dk:begin id=aaaaaaaa-1111-0000-0000-000000000001 rev=1 h=${r.hash} p=12 o=40 %%\n"))
        assertTrue(r.full.endsWith("\n%% dk:end %%"))
    }

    @Test
    fun quoteHeadingAndNotes() {
        val q = NoteMarkdown.renderExtract(extract("q1", 3, 0, "Line one\n\nLine two", "quote", "my note")).body
        assertEquals(
            "> [!quote] [p.3](dokinote://open?doc=$DOC&page=3&ann=q1)\n> Line one\n>\n> Line two\n>\n> my note\n\n^dk-q1",
            q,
        )
        val h = NoteMarkdown.renderExtract(extract("h1", 3, 0, "Big   idea", "heading:2")).body
        assertEquals("## Big idea\n[p.3](dokinote://open?doc=$DOC&page=3&ann=h1)", h)
        val p = NoteMarkdown.renderExtract(extract("p1", 3, 0, "Text", "paragraph", "note")).body
        assertTrue(p.contains("\n\nnote ^dk-p1"))
    }

    @Test
    fun nestedList() {
        val e1 = extract("e1", 2, 10, "First")
        val e2 = extract("e2", 2, 30, "Second")
        val e3 = extract("e3", 1, 5, "Third")
        val list = Annotation(
            id = "l1", doc = DOC, kind = "list", title = "Ideas",
            items = listOf(ListItem("e1", 0), ListItem("e2", 3, "why"), ListItem("e3", 1)), rev = Rev(1, "t", "d"),
        )
        val r = NoteMarkdown.renderList(list, listOf(e1, e2, e3).associateBy { it.id })
        val lines = r.body.lines()
        assertEquals("**Ideas**", lines[0])
        assertEquals("- First [p.2](dokinote://open?doc=$DOC&page=2&ann=e1) ^dk-e1", lines[2])
        // level 3 right after level 0 is clamped to 1 (no skipped level)
        assertTrue(lines[3].startsWith("    - Second [p.2]"), lines[3])
        assertEquals("      why ^dk-e2", lines[4])
        assertTrue(lines[5].startsWith("    - Third"), lines[5])
        assertEquals(1, r.page) // reading position of the earliest source
        assertEquals(5, r.offset)
        val ordered = NoteMarkdown.renderList(list.copy(ordered = true), listOf(e1).associateBy { it.id })
        assertTrue(ordered.body.contains("\n1. First"))
        assertTrue(ordered.body.contains("(source missing)"))
    }

    @Test
    fun parseFindsBlocksAndHashes() {
        val r = NoteMarkdown.renderExtract(extract("a1", 4, 7, "Body"))
        val note = "# T\n\nintro\n\n${r.full}\n\ntail\n"
        val blocks = NoteMarkdown.parseBlocks(note)
        assertEquals(1, blocks.size)
        val b = blocks[0]
        assertEquals("a1", b.id)
        assertEquals(4, b.page)
        assertEquals(7, b.offset)
        assertEquals(r.hash, b.hash)
        assertEquals(r.hash, NoteMarkdown.bodyHash(b.body))
        assertEquals(r.full, note.substring(b.start, b.end))
    }

    @Test
    fun upsertKeepsReadingOrderAndUserText() {
        var note = NoteMarkdown.newNote("My Book", DOC, "book.pdf") + "\nUser text before.\n"
        fun add(id: String, page: Int, off: Int): Outcome {
            val u = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract(id, page, off, "t$id")))
            note = u.text
            return u.outcome
        }
        assertEquals(Outcome.INSERTED, add("b", 5, 0))
        assertEquals(Outcome.INSERTED, add("c", 9, 0))
        assertEquals(Outcome.INSERTED, add("a", 2, 100))
        assertEquals(Outcome.INSERTED, add("b2", 5, 50))
        assertEquals(listOf("a", "b", "b2", "c"), NoteMarkdown.parseBlocks(note).map { it.id })
        assertTrue(note.startsWith("---\ndk-doc: $DOC\npdf: \"book.pdf\"\n---\n# My Book\n"))
        assertTrue(note.contains("User text before."))
        // the same record again changes nothing
        val again = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract("b", 5, 0, "tb")))
        assertEquals(Outcome.UNCHANGED, again.outcome)
        assertEquals(note, again.text)
    }

    @Test
    fun editedRecordReplacesItsBlockOnly() {
        var note = NoteMarkdown.newNote("T", DOC, "x.pdf")
        note = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract("a", 1, 0, "one"))).text
        note = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract("b", 2, 0, "two"))).text
        val u = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract("a", 1, 0, "one", note = "added", n = 2)))
        assertEquals(Outcome.REPLACED, u.outcome)
        assertTrue(u.text.contains("added ^dk-a"))
        assertTrue(u.text.contains("two [p.2]"))
        assertEquals(listOf("a", "b"), NoteMarkdown.parseBlocks(u.text).map { it.id })
        assertEquals(2, NoteMarkdown.parseBlocks(u.text)[0].rev)
    }

    @Test
    fun userEditInsideABlockIsNeverOverwritten() {
        var note = NoteMarkdown.newNote("T", DOC, "x.pdf")
        note = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract("a", 1, 0, "one"))).text
        val edited = note.replace("one [p.1]", "my own words [p.1]")
        assertTrue(edited != note)
        val u = NoteMarkdown.upsert(edited, NoteMarkdown.renderExtract(extract("a", 1, 0, "one", note = "n", n = 2)))
        assertEquals(Outcome.CONFLICT, u.outcome)
        assertEquals(edited, u.text)
        assertNull(NoteMarkdown.remove(edited, "a"))
        // a deletion the user asked for (force) removes the edited block, and only that block
        val kept = NoteMarkdown.upsert(edited, NoteMarkdown.renderExtract(extract("b", 2, 0, "other"))).text
        val gone = NoteMarkdown.remove(kept, "a", force = true)!!
        assertFalse(gone.contains("my own words"))
        assertEquals(listOf("b"), NoteMarkdown.parseBlocks(gone).map { it.id })
    }

    @Test
    fun crlfNotesAreUnderstood() {
        var note = NoteMarkdown.newNote("T", DOC, "x.pdf")
        note = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract("a", 1, 0, "one"))).text
        val crlf = note.replace("\n", "\r\n")
        val blocks = NoteMarkdown.parseBlocks(crlf)
        assertEquals(1, blocks.size)
        assertEquals(blocks[0].hash, NoteMarkdown.bodyHash(blocks[0].body))
        val u = NoteMarkdown.upsert(crlf, NoteMarkdown.renderExtract(extract("a", 1, 0, "one")))
        assertEquals(Outcome.UNCHANGED, u.outcome)
    }

    @Test
    fun removeDeletesTheBlockAndKeepsTheRest() {
        var note = NoteMarkdown.newNote("T", DOC, "x.pdf") + "\nkeep me\n"
        note = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract("a", 1, 0, "one"))).text
        note = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract("b", 2, 0, "two"))).text
        val out = NoteMarkdown.remove(note, "a")
        assertNotNull(out)
        assertEquals(listOf("b"), NoteMarkdown.parseBlocks(out).map { it.id })
        assertTrue(out.contains("keep me"))
        assertNull(NoteMarkdown.remove(note, "zzz"))
    }

    @Test
    fun endMarkerFollowsABlankLineSoObsidianHidesTheBlockId() {
        val p = NoteMarkdown.renderExtract(extract("aaaaaaaa", 1, 0, "one")).full
        assertTrue(p.endsWith(" ^dk-aaaaaaaa\n\n%% dk:end %%"))
        val q = NoteMarkdown.renderExtract(extract("bbbbbbbb", 1, 0, "two", "quote")).full
        assertTrue(q.endsWith("\n^dk-bbbbbbbb\n\n%% dk:end %%"))
        val list = Annotation(
            id = "cccccccc", doc = DOC, kind = "list", title = "L", items = listOf(ListItem("aaaaaaaa", 0, "")),
            rev = Rev(1, "t", "dev"),
        )
        val l = NoteMarkdown.renderList(list, mapOf("aaaaaaaa" to extract("aaaaaaaa", 1, 0, "one"))).let {
            NoteMarkdown.upsert(NoteMarkdown.newNote("T", DOC, "x.pdf"), it).text
        }
        assertTrue(l.contains(" ^dk-aaaaaaaa\n\n%% dk:end %%"))
    }

    private fun oldLayout(note: String) = note.replace("\n\n%% dk:end %%", "\n%% dk:end %%")

    @Test
    fun oldLayoutBlocksParseAndAreMigrated() {
        var note = NoteMarkdown.newNote("T", DOC, "x.pdf") + "\nmine\n"
        note = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract("a", 1, 0, "one"))).text
        note = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract("b", 2, 0, "two", "quote"))).text
        val old = oldLayout(note)
        assertTrue(old != note)
        // the old layout still parses and its hashes are valid
        val blocks = NoteMarkdown.parseBlocks(old)
        assertEquals(listOf("a", "b"), blocks.map { it.id })
        assertTrue(blocks.all { it.hash == NoteMarkdown.bodyHash(it.body) })
        // upserting the same record rewrites the block into the new layout
        val u = NoteMarkdown.upsert(old, NoteMarkdown.renderExtract(extract("a", 1, 0, "one")))
        assertEquals(Outcome.REPLACED, u.outcome)
        assertTrue(u.text.contains(" ^dk-a\n\n%% dk:end %%"))
        // normaliseLayout fixes every block, keeps user text, and is idempotent
        val fixed = NoteMarkdown.normaliseLayout(old)
        assertEquals(note, fixed)
        assertEquals(fixed, NoteMarkdown.normaliseLayout(fixed))
        assertTrue(fixed.contains("\nmine\n"))
        // and the note is then stable under upsert
        assertEquals(Outcome.UNCHANGED, NoteMarkdown.upsert(fixed, NoteMarkdown.renderExtract(extract("b", 2, 0, "two", "quote"))).outcome)
    }

    @Test
    fun normaliseLayoutHandlesCrlfAndEditedBlocks() {
        var note = NoteMarkdown.newNote("T", DOC, "x.pdf")
        note = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract("a", 1, 0, "one"))).text
        val edited = oldLayout(note).replace("one [p.1]", "my own words [p.1]")
        val fixed = NoteMarkdown.normaliseLayout(edited)
        val b = NoteMarkdown.parseBlocks(fixed).single()
        assertTrue(b.body.contains("my own words"))
        assertTrue(b.hash != NoteMarkdown.bodyHash(b.body)) // still recognised as edited
        assertEquals(Outcome.CONFLICT, NoteMarkdown.upsert(fixed, NoteMarkdown.renderExtract(extract("a", 1, 0, "one", n = 2))).outcome)
        val crlf = oldLayout(note).replace("\n", "\r\n")
        val crlfFixed = NoteMarkdown.normaliseLayout(crlf)
        assertTrue(crlfFixed.contains("^dk-a\r\n\r\n%% dk:end %%"))
        assertEquals(1, NoteMarkdown.parseBlocks(crlfFixed).size)
    }

    private fun chain(style: String, vararg ids: String): Pair<Annotation, Map<String, Annotation>> {
        val src = ids.mapIndexed { i, id -> extract(id, 3 + i, 10 * i, "text $id") }
        val list = Annotation(
            id = "dddddddd-0000", doc = DOC, kind = "list", title = "", style = style,
            items = ids.mapIndexed { i, id -> ListItem(id, 0, if (i == 1) "why" else "") },
            rev = Rev(1, "t", "dev"),
        )
        return list to src.associateBy { it.id }
    }

    @Test
    fun lineAndFlowsPutTextsNextToEachOtherWithOnlyTheFirstLinked() {
        val (line, srcs) = chain("line", "a", "b", "c")
        val l = NoteMarkdown.renderList(line, srcs).body
        assertEquals(1, Regex("\\[p\\.").findAll(l).count())
        assertTrue(l.startsWith("text a [p.3](dokinote://open?doc=$DOC&page=3&ann=a) &emsp; text b (why) &emsp; text c ^dk-dddddddd"))
        val (flow, s2) = chain("flow", "a", "b", "c")
        val f = NoteMarkdown.renderList(flow, s2).body
        assertTrue(f.contains(" \u2192 text b (why) \u2192 text c ^dk-dddddddd"))
        assertEquals(1, Regex("\\[p\\.").findAll(f).count())
        assertEquals(3, NoteMarkdown.renderList(flow, s2).page) // block position = first text
        val (v, s3) = chain("vflow", "a", "b")
        val vb = NoteMarkdown.renderList(v, s3).body
        assertTrue(vb.contains(")  \n\u2193  \ntext b (why) ^dk-dddddddd"))
        assertFalse(vb.contains("\n\n")) // one paragraph, so the block id stays at its end
    }

    @Test
    fun chainBlocksUpsertLikeAnyOther() {
        var note = NoteMarkdown.newNote("T", DOC, "x.pdf")
        val (flow, srcs) = chain("flow", "a", "b")
        note = NoteMarkdown.upsert(note, NoteMarkdown.renderList(flow, srcs)).text
        val more = flow.copy(items = flow.items + ListItem("c"), rev = flow.next("dev", "t2"))
        val u = NoteMarkdown.upsert(note, NoteMarkdown.renderList(more, srcs + ("c" to extract("c", 5, 0, "text c"))))
        assertEquals(Outcome.REPLACED, u.outcome)
        assertTrue(u.text.contains("text c ^dk-dddddddd"))
        assertEquals(1, NoteMarkdown.parseBlocks(u.text).size)
    }

    private fun three(): String {
        var note = NoteMarkdown.newNote("T", DOC, "x.pdf")
        for ((i, pair) in listOf("aaaaaaaa" to "first", "bbbbbbbb" to "second", "cccccccc" to "third").withIndex()) {
            note = NoteMarkdown.upsert(note, NoteMarkdown.renderExtract(extract(pair.first, i + 1, 0, pair.second))).text
        }
        return note
    }

    @Test
    fun reorderMovesBlocksWithTheTextWrittenBelowThem() {
        var note = three()
        // The user wrote a comment under the first block and an intro under the title.
        val first = NoteMarkdown.parseBlocks(note).first()
        note = note.substring(0, first.start) + "My intro.\n\n" + note.substring(first.start, first.end) + "\n\nMy comment on first.\n\n" +
            note.substring(first.end).trimStart('\n')
        val moved = NoteMarkdown.reorder(note, listOf("cccccccc", "aaaaaaaa", "bbbbbbbb"))
        assertEquals(listOf("cccccccc", "aaaaaaaa", "bbbbbbbb"), NoteMarkdown.parseBlocks(moved).map { it.id })
        assertTrue(moved.startsWith("---\ndk-doc:"))
        assertTrue(moved.indexOf("My intro.") < moved.indexOf("dk:begin id=cccccccc")) // text above the first block stays on top
        assertTrue(moved.indexOf("dk:begin id=aaaaaaaa") < moved.indexOf("My comment on first."))
        assertTrue(moved.indexOf("My comment on first.") < moved.indexOf("dk:begin id=bbbbbbbb")) // the comment travelled with its block
        assertEquals(3, Regex("dk:end").findAll(moved).count())
        // Every block still reads back unedited and nothing was lost.
        assertTrue(NoteMarkdown.parseBlocks(moved).all { NoteMarkdown.bodyHash(it.body) == it.hash })
        assertEquals(note.replace("\n", "").length, moved.replace("\n", "").length)
        // Moving back gives a note with the same blocks in the first order.
        assertEquals(listOf("aaaaaaaa", "bbbbbbbb", "cccccccc"), NoteMarkdown.parseBlocks(NoteMarkdown.reorder(moved, listOf("aaaaaaaa", "bbbbbbbb", "cccccccc"))).map { it.id })
    }

    @Test
    fun reorderIgnoresUnknownIdsKeepsUnlistedAndLeavesNoOpsAlone() {
        val note = three()
        assertEquals(note, NoteMarkdown.reorder(note, listOf("aaaaaaaa", "bbbbbbbb", "cccccccc")))
        assertEquals(note, NoteMarkdown.reorder(note, emptyList()))
        val m = NoteMarkdown.reorder(note, listOf("zzzzzzzz", "bbbbbbbb"))
        assertEquals(listOf("bbbbbbbb", "aaaaaaaa", "cccccccc"), NoteMarkdown.parseBlocks(m).map { it.id })
        val dup = note + "\n" + NoteMarkdown.renderExtract(extract("aaaaaaaa", 1, 0, "first")).full + "\n"
        assertEquals(dup, NoteMarkdown.reorder(dup, listOf("cccccccc"))) // repeated block ids: not safe, left alone
    }

    @Test
    fun previewShowsPlainTextWithoutIdsAndLinks() {
        val q = NoteMarkdown.renderExtract(extract("qqqqqqqq", 12, 0, "Heart failure", role = "quote", note = "mine"))
        val p = NoteMarkdown.preview(q.body)
        assertEquals("[p.12]\nHeart failure\n\nmine", p)
        assertEquals(DOC, NoteMarkdown.docOf(q.body))
        val e = NoteMarkdown.preview(NoteMarkdown.renderExtract(extract("eeeeeeee", 3, 0, "Plain")).body)
        assertEquals("Plain [p.3]", e)
        assertNull(NoteMarkdown.docOf("no link here"))
    }
}
