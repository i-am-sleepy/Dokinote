package app.dokinote.vault

import app.dokinote.annot.Annotation
import app.dokinote.annot.Anchor
import app.dokinote.annot.DocRecord
import app.dokinote.annot.Edits
import app.dokinote.annot.Ids
import app.dokinote.annot.ListItem
import app.dokinote.annot.NoteMarkdown
import app.dokinote.annot.NoteMarkdown.Outcome
import app.dokinote.annot.Quote
import app.dokinote.annot.Rev
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun tmp(): File = Files.createTempDirectory("vault").toFile().also { it.deleteOnExit() }

private fun fp(text: String = "hello world this is a long enough page of text to be a strong fingerprint for the test case") =
    Fingerprint.of(10, text, text.reversed())

private fun extract(doc: String, page: Int, start: Int, text: String, role: String = "paragraph", n: Int = 1, id: String = Ids.newId()) =
    Annotation(
        id = id, doc = doc, kind = "extract", role = role,
        anchor = Anchor(page, floatArrayOf(0.1f, 0.1f, 0.2f, 0.1f, 0.1f, 0.12f, 0.2f, 0.12f), Quote(text), start, start + text.length),
        rev = Rev(n, "t", "dev"),
    )

class VaultStoreTest {
    @Test
    fun saveWritesSidecarNoteAndDocRecord() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val e = extract(doc.id, 3, 10, "A passage")
        val saved = v.save(doc, "my.pdf", listOf(e))
        assertEquals(Outcome.INSERTED, saved.outcomes[e.id])
        assertEquals("PDF Notes/My Book.md", saved.doc.note)
        val note = File(root, "PDF Notes/My Book.md").readText()
        assertTrue(note.contains("dk-doc: ${doc.id}"))
        assertTrue(note.contains("A passage [p.3]"))
        assertEquals(listOf(e.id), v.readAnnotations(doc.id).map { it.id })
        assertEquals("PDF Notes/My Book.md", v.readDoc(doc.id)?.note)
        assertEquals(listOf(doc.id), v.listDocs().map { it.id })
        // no temp files left behind
        assertTrue(File(root, "PDF Notes").listFiles()!!.none { it.name.contains(".tmp") })
    }

    @Test
    fun userTextAndHistorySurviveUpdates() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("Book", fp(), 10, null)
        val e = extract(doc.id, 1, 0, "one")
        var saved = v.save(doc, "b.pdf", listOf(e))
        val noteFile = File(root, saved.doc.note)
        noteFile.writeText(noteFile.readText() + "\nMy own thoughts here.\n")
        val e2 = e.copy(note = "added", rev = Rev(2, "t", "dev"))
        saved = v.save(saved.doc, "b.pdf", listOf(e2))
        assertEquals(Outcome.REPLACED, saved.outcomes[e.id])
        val text = noteFile.readText()
        assertTrue(text.contains("My own thoughts here."))
        assertTrue(text.contains("added ^dk-"))
        assertTrue(File(root, ".dokinote/history/${e.id}/1.json").isFile)
        assertEquals("added", v.readAnnotations(doc.id).single().note)
    }

    @Test
    fun editedBlockIsKeptButSidecarStillUpdates() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("Book", fp(), 10, null)
        val e = extract(doc.id, 1, 0, "one")
        var saved = v.save(doc, "b.pdf", listOf(e))
        val noteFile = File(root, saved.doc.note)
        val edited = noteFile.readText().replace("one [p.1]", "my words [p.1]")
        noteFile.writeText(edited)
        saved = v.save(saved.doc, "b.pdf", listOf(e.copy(note = "n", rev = Rev(2, "t", "dev"))))
        assertEquals(Outcome.CONFLICT, saved.outcomes[e.id])
        assertEquals(edited, noteFile.readText())
        assertEquals("n", v.readAnnotations(doc.id).single().note)
    }

    @Test
    fun noteNamesNeverCollideWithOtherDocumentsOrForeignFiles() {
        val root = tmp()
        val v = VaultStore(root)
        val a = v.newDoc("Same: Title?", fp("aaaa" .repeat(30)), 1, null)
        val b = v.newDoc("Same: Title?", fp("bbbb".repeat(30)), 1, null)
        val sa = v.save(a, "a.pdf", listOf(extract(a.id, 1, 0, "x")))
        val sb = v.save(b, "b.pdf", listOf(extract(b.id, 1, 0, "y")))
        assertEquals("PDF Notes/Same- Title-.md", sa.doc.note)
        assertEquals("PDF Notes/Same- Title- (2).md", sb.doc.note)
        File(root, "PDF Notes/Mine.md").writeText("# my own note, no frontmatter\n")
        val c = v.newDoc("Mine", fp("cccc".repeat(30)), 1, null)
        val sc = v.save(c, "c.pdf", listOf(extract(c.id, 1, 0, "z")))
        assertEquals("PDF Notes/Mine (2).md", sc.doc.note)
        assertEquals("# my own note, no frontmatter\n", File(root, "PDF Notes/Mine.md").readText())
        // saving again for the same doc reuses its own note
        val again = v.save(sa.doc, "a.pdf", listOf(extract(a.id, 2, 0, "x2")))
        assertEquals(sa.doc.note, again.doc.note)
        assertEquals(2, NoteMarkdown.parseBlocks(File(root, sa.doc.note).readText()).size)
    }

    @Test
    fun findDocByFingerprint() {
        val v = VaultStore(tmp())
        val strong = fp()
        val doc = v.newDoc("T", strong, 10, "/a/x.pdf")
        v.writeDoc(doc)
        assertEquals(doc.id, v.findDoc(fp(), "renamed.pdf")?.id)
        assertNull(v.findDoc(fp("something else entirely, long enough to be a strong fingerprint of another document"), "x.pdf"))
        val weak = Fingerprint.of(5, "", "")
        assertTrue(weak.weak)
        val scan = v.newDoc("Scan", weak, 5, "/a/scan.pdf")
        v.writeDoc(scan)
        assertEquals(scan.id, v.findDoc(weak, "scan.pdf")?.id)
        assertNull(v.findDoc(weak, "other.pdf")) // two scans with equal page counts are not the same document
        val moved = v.rememberPath(doc, "/b/y.pdf")
        assertEquals(listOf("/b/y.pdf", "/a/x.pdf"), moved.paths)
        assertEquals(moved.paths, v.readDoc(doc.id)?.paths)
    }

    @Test
    fun fingerprintIgnoresSpacingAndCase() {
        val a = Fingerprint.of(3, "Hello,  World!\nThis is text " + "x".repeat(100), "End")
        val b = Fingerprint.of(3, "hello world this is text " + "X".repeat(100), "end")
        assertEquals(a.value, b.value)
        assertFalse(a.weak)
        assertFalse(a.value == Fingerprint.of(4, "Hello,  World!\nThis is text " + "x".repeat(100), "End").value)
    }

    @Test
    fun listsProjectTheirItemsAndDeletionsRemoveBlocks() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("Book", fp(), 10, null)
        val i1 = extract(doc.id, 2, 5, "first idea", "item")
        val i2 = extract(doc.id, 2, 50, "sub idea", "item")
        val list = Annotation(
            id = Ids.newId(), doc = doc.id, kind = "list", title = "Ideas",
            items = listOf(ListItem(i1.id, 0), ListItem(i2.id, 1)), rev = Rev(1, "t", "dev"),
        )
        val para = extract(doc.id, 1, 0, "Opening paragraph")
        var saved = v.save(doc, "b.pdf", listOf(para, i1, i2, list))
        val note = File(root, saved.doc.note)
        val text = note.readText()
        assertTrue(text.contains("- first idea [p.2]"))
        assertTrue(text.contains("    - sub idea [p.2]"))
        // reading order: paragraph (p.1) before the list (first source on p.2)
        assertEquals(listOf(para.id, list.id), NoteMarkdown.parseBlocks(text).map { it.id })
        // delete the paragraph
        saved = v.save(saved.doc, "b.pdf", listOf(para.copy(deleted = true, rev = Rev(2, "t", "dev"))))
        assertEquals(listOf(list.id), NoteMarkdown.parseBlocks(note.readText()).map { it.id })
        assertTrue(v.readAnnotations(doc.id).first { it.id == para.id }.deleted)
    }

    @Test
    fun unreadableSidecarFilesAreSkipped() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("Book", fp(), 10, null)
        v.save(doc, "b.pdf", listOf(extract(doc.id, 1, 0, "ok")))
        File(root, ".dokinote/ann/${doc.id}/broken.json").writeText("{ not json")
        File(root, ".dokinote/docs/broken.json").writeText("[]")
        assertEquals(1, v.readAnnotations(doc.id).size)
        assertEquals(1, v.listDocs().size)
        assertNotNull(v.readDoc(doc.id))
    }

    @Test
    fun safeNames() {
        assertEquals("a-b-c", VaultStore.safeName("a/b:c"))
        assertEquals("Untitled", VaultStore.safeName("  ...  "))
        assertEquals("Title with [brackets]".replace("[", "-").replace("]", "-"), VaultStore.safeName("Title with [brackets]"))
        assertEquals(80, VaultStore.safeName("x".repeat(200)).length)
    }

    @Test
    fun tidyNoteFixesTheOldBlockLayoutOnce() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("Book", fp(), 10, null)
        val saved = v.save(doc, "b.pdf", listOf(extract(doc.id, 1, 0, "one")))
        val f = File(root, saved.doc.note)
        val current = f.readText()
        f.writeText(current.replace("\n\n%% dk:end %%", "\n%% dk:end %%")) // a note from an older build
        assertTrue(v.tidyNote(saved.doc))
        assertEquals(current, f.readText())
        assertFalse(v.tidyNote(saved.doc))
        assertTrue(File(root, "PDF Notes").listFiles()!!.none { it.name.contains(".tmp") })
    }

    @Test
    fun deleteRemovesTheBlockEvenWhenEditedAndKeepsTheEdit() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("Book", fp(), 10, null)
        val a = extract(doc.id, 1, 0, "alpha")
        val b = extract(doc.id, 2, 0, "beta")
        var saved = v.save(doc, "b.pdf", listOf(a, b))
        val f = File(root, saved.doc.note)
        // delete a: its block goes, the sidecar keeps the record as deleted
        saved = v.save(saved.doc, "b.pdf", Edits.delete(v.readAnnotations(doc.id), a.id, "dev"))
        assertEquals(Outcome.REPLACED, saved.outcomes[a.id])
        assertTrue(saved.keptEdits.isEmpty())
        assertFalse(f.readText().contains("alpha"))
        assertTrue(v.readAnnotations(doc.id).first { it.id == a.id }.deleted)
        assertTrue(File(root, ".dokinote/history/${a.id}/1.json").isFile)
        // delete b after the user edited its block: it goes too, and the edited text is kept in the history
        f.writeText(f.readText().replace("beta [p.2]", "my beta [p.2]"))
        saved = v.save(saved.doc, "b.pdf", Edits.delete(v.readAnnotations(doc.id), b.id, "dev"))
        assertEquals(Outcome.REPLACED, saved.outcomes[b.id])
        assertEquals(listOf(b.id), saved.keptEdits)
        assertFalse(f.readText().contains("my beta"))
        assertTrue(v.readAnnotations(doc.id).first { it.id == b.id }.deleted)
        val backups = File(root, ".dokinote/history/${b.id}").listFiles { x -> x.name.startsWith("removed-") }!!
        assertEquals(1, backups.size)
        assertTrue(backups[0].readText().contains("my beta"))
    }

    @Test
    fun aTopicNoteCollectsSeveralPdfsInTheOrderExtracted() {
        val root = tmp()
        val v = VaultStore(root)
        val d1 = v.newDoc("Guyton", fp(), 100, null)
        val d2 = v.newDoc("Robbins", Fingerprint.of(7, "other book text that is long enough ".repeat(5), "last ".repeat(30)), 50, null)
        val topic = v.newTopic("Edema")
        val a = extract(d1.id, 30, 0, "alpha from guyton").copy(topic = topic.id)
        val b = extract(d2.id, 2, 0, "beta from robbins").copy(topic = topic.id)
        val c = extract(d1.id, 3, 0, "gamma earlier page in guyton").copy(topic = topic.id)
        val s1 = v.save(d1, "g.pdf", listOf(a))
        v.save(d2, "r.pdf", listOf(b))
        v.save(s1.doc, "g.pdf", listOf(c))
        // nothing went into the PDFs' own notes
        assertEquals("", s1.doc.note)
        assertFalse(File(root, "PDF Notes").listFiles()!!.any { it.name.startsWith("Guyton") || it.name.startsWith("Robbins") })
        val t = v.readTopic(topic.id)!!
        assertEquals("PDF Notes/Edema.md", t.file)
        val text = File(root, t.file).readText()
        assertTrue(text.startsWith("---\ndk-note: ${topic.id}\n---\n# Edema"))
        val order = NoteMarkdown.parseBlocks(text).map { it.id }
        assertEquals(listOf(a.id, b.id, c.id), order) // order extracted, not page order
        assertTrue(text.contains("doc=${d1.id}") && text.contains("doc=${d2.id}"))
        assertEquals(listOf(topic.id), v.listTopics().map { it.id })
        // editing the topic note's text outside the blocks survives another save
        File(root, t.file).writeText(text + "\nmy summary\n")
        v.save(d2, "r.pdf", listOf(extract(d2.id, 1, 0, "delta").copy(topic = topic.id)))
        val after = File(root, t.file).readText()
        assertTrue(after.contains("my summary"))
        assertEquals(4, NoteMarkdown.parseBlocks(after).size)
        assertTrue(after.indexOf("delta") < after.indexOf("my summary")) // appended after the last block
        // deleting removes the block from the topic note
        v.save(d1, "g.pdf", Edits.delete(v.readAnnotations(d1.id), a.id, "dev"))
        assertFalse(File(root, t.file).readText().contains("alpha from guyton"))
        assertEquals(3, NoteMarkdown.parseBlocks(File(root, t.file).readText()).size)
    }

    @Test
    fun aTopicNoteNeverTakesOverAForeignFile() {
        val root = tmp()
        File(root, "PDF Notes").mkdirs()
        File(root, "PDF Notes/Edema.md").writeText("my own note\n")
        val v = VaultStore(root)
        val t = v.ensureTopicNote(v.newTopic("Edema"))
        assertEquals("PDF Notes/Edema (2).md", t.file)
        assertEquals("my own note\n", File(root, "PDF Notes/Edema.md").readText())
        assertEquals(t, v.ensureTopicNote(t)) // chosen once
    }

    @Test
    fun reorderingATopicNoteAcrossTwoPdfsIsWrittenAndRecorded() {
        val root = tmp()
        val v = VaultStore(root)
        val a = v.newDoc("Book A", fp("alpha page text for book a that is long enough to count as a fingerprint"), 10, null)
        val b = v.newDoc("Book B", fp("beta page text for book b that is long enough to count as a fingerprint too"), 10, null)
        v.writeDoc(a)
        v.writeDoc(b)
        val topic = v.newTopic("Physiology")
        val a1 = extract(a.id, 1, 0, "from A one").copy(topic = topic.id)
        val b1 = extract(b.id, 1, 0, "from B one").copy(topic = topic.id)
        val a2 = extract(a.id, 2, 0, "from A two").copy(topic = topic.id)
        v.save(a, "a.pdf", listOf(a1))
        v.save(b, "b.pdf", listOf(b1))
        v.save(a, "a.pdf", listOf(a2))
        assertEquals(listOf(a1.id, b1.id, a2.id), v.readNoteBlocks(a, topic.id).map { it.id })
        val blocks = v.readNoteBlocks(a, topic.id)
        assertEquals(listOf(a.id, b.id, a.id), blocks.map { it.docId })
        assertEquals("Book B", v.docTitle(b.id))
        assertTrue(blocks[1].text.startsWith("from B one"))
        val stamp = v.noteStamp(a, topic.id)
        assertTrue(stamp != 0L)

        v.reorder(a, topic.id, listOf(b1.id, a2.id, a1.id))
        assertEquals(listOf(b1.id, a2.id, a1.id), v.readNoteBlocks(a, topic.id).map { it.id })
        assertEquals(listOf(b1.id, a2.id, a1.id), v.readTopic(topic.id)?.order)
        // A later extract still goes to the end, and a block can be updated in place without losing its new position.
        val b2 = extract(b.id, 5, 0, "from B two").copy(topic = topic.id)
        v.save(b, "b.pdf", listOf(b2))
        assertEquals(listOf(b1.id, a2.id, a1.id, b2.id), v.readNoteBlocks(a, topic.id).map { it.id })
        v.save(a, "a.pdf", listOf(a2.copy(note = "comment", rev = a2.next("dev", "t2"))))
        assertEquals(listOf(b1.id, a2.id, a1.id, b2.id), v.readNoteBlocks(a, topic.id).map { it.id })
        assertTrue(v.noteStamp(a, topic.id) != stamp)
    }

    @Test
    fun reorderingAnOwnNoteIsRecordedInTheDocument() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("Solo", fp(), 10, null)
        val e1 = extract(doc.id, 1, 0, "one")
        val e2 = extract(doc.id, 2, 0, "two")
        val saved = v.save(doc, "s.pdf", listOf(e1, e2))
        val after = v.reorder(saved.doc, "", listOf(e2.id, e1.id))
        assertEquals(listOf(e2.id, e1.id), after.order)
        assertEquals(listOf(e2.id, e1.id), v.readDoc(doc.id)?.order)
        assertEquals(listOf(e2.id, e1.id), v.readNoteBlocks(after, "").map { it.id })
        // The record keeps unknown fields and the order survives a round trip.
        assertEquals(after.order, DocRecord.fromJsonText(after.toJsonText()).order)
        assertEquals(after, v.reorder(after, "", listOf(e2.id, e1.id))) // nothing to do the second time
    }

    @Test
    fun aPdfWithOnlyTopicExtractsIsStillRecordedAndFoundAgain() {
        val root = tmp()
        val v = VaultStore(root)
        val f = fp()
        val doc = v.newDoc("Topic only", f, 10, "/sdcard/t.pdf")
        val topic = v.newTopic("Shared")
        v.save(doc, "t.pdf", listOf(extract(doc.id, 1, 0, "text").copy(topic = topic.id)))
        assertNotNull(v.readDoc(doc.id))
        assertEquals(doc.id, VaultStore(root).findDoc(f, "t.pdf")?.id)
        assertEquals(1, v.readAnnotations(doc.id).size)
    }

    @Test
    fun aMarkKeptOutOfTheNoteWritesNoBlockAndNoNote() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val strike = extract(doc.id, 3, 10, "wrong claim").copy(mark = "strike", color = "#ff1744", pdf = "pending", inNote = false)
        val saved = v.save(doc, "my.pdf", listOf(strike))
        assertEquals(Outcome.UNCHANGED, saved.outcomes[strike.id])
        assertNull(saved.note) // nothing went into a note, so no note file was made for it
        assertEquals(listOf(strike.id), v.readAnnotations(doc.id).map { it.id }) // but the record (painting, PDF write, delete) is there
        assertFalse(v.readAnnotations(doc.id).single().inNote)
        // A highlight next to it does reach the note; deleting the strikethrough later is quiet.
        val hl = extract(doc.id, 3, 40, "key idea").copy(mark = "highlight", color = "#ffd600", pdf = "pending")
        val s2 = v.save(saved.doc, "my.pdf", listOf(hl))
        assertEquals(Outcome.INSERTED, s2.outcomes[hl.id])
        val note = File(root, "PDF Notes/My Book.md").readText()
        assertTrue(note.contains("==key idea== [p.3]"), note)
        assertFalse(note.contains("wrong claim"), note)
        val del = v.save(s2.doc, "my.pdf", Edits.delete(v.readAnnotations(doc.id), strike.id, "dev"))
        assertEquals(Outcome.UNCHANGED, del.outcomes[strike.id])
        assertTrue(File(root, "PDF Notes/My Book.md").readText().contains("==key idea=="))
    }

    private fun mark(doc: String, page: Int, start: Int, text: String, type: String = "highlight") =
        extract(doc, page, start, text).copy(mark = type, color = "#ffd600", pdf = "pending")

    private fun noteOf(root: File) = File(root, "PDF Notes/My Book.md").readText()

    private fun blocks(root: File) = NoteMarkdown.parseBlocks(noteOf(root)).map { it.id }

    @Test
    fun marksThatShareTextAreOneBlockAndSplitAgainWhenOneIsDeleted() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val hl = mark(doc.id, 3, 104, "quick brown")
        val s1 = v.save(doc, "my.pdf", listOf(hl))
        assertEquals(listOf(hl.id), blocks(root))
        // an underline over part of it: one block with both, the underline has none of its own
        val ul = mark(doc.id, 3, 110, "brown fox", "underline")
        val s2 = v.save(s1.doc, "my.pdf", listOf(ul))
        assertEquals(listOf(hl.id), blocks(root))
        assertTrue(noteOf(root).contains("<mark>quick <u>brown</u></mark> <u>fox</u> [p.3]"), noteOf(root))
        // a highlight on the same text again changes nothing but the wrapping
        val again = mark(doc.id, 3, 110, "brown fox", "highlight")
        v.save(s2.doc, "my.pdf", listOf(again))
        assertEquals(listOf(hl.id), blocks(root))
        assertTrue(noteOf(root).contains("==quick brown fox== [p.3]") || noteOf(root).contains("<mark>quick <u>brown fox</u></mark>"), noteOf(root))
        // deleting the first one: the others are shown together under the next head
        val all = v.readAnnotations(doc.id)
        v.save(s2.doc, "my.pdf", Edits.delete(all, hl.id, "dev"))
        val after = blocks(root)
        assertEquals(1, after.size)
        assertFalse(after.contains(hl.id))
        assertFalse(noteOf(root).contains("quick"), noteOf(root))
        assertTrue(noteOf(root).contains("brown fox"), noteOf(root))
    }

    @Test
    fun aHighlightInsideAnExtractedTextIsShownInsideItNotAsABlockOfItsOwn() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val host = extract(doc.id, 3, 100, "The quick brown fox jumps over the lazy dog")
        val s1 = v.save(doc, "my.pdf", listOf(host))
        val hl = mark(doc.id, 3, 110, "brown fox")
        val s2 = v.save(s1.doc, "my.pdf", listOf(hl))
        assertEquals(Outcome.UNCHANGED, s2.outcomes[hl.id])
        assertEquals(listOf(host.id), blocks(root))
        assertTrue(noteOf(root).contains("The quick ==brown fox== jumps over the lazy dog [p.3]"), noteOf(root))
        // deleting the highlight takes it out of the text again
        v.save(s2.doc, "my.pdf", Edits.delete(v.readAnnotations(doc.id), hl.id, "dev"))
        assertEquals(listOf(host.id), blocks(root))
        assertTrue(noteOf(root).contains("The quick brown fox jumps"), noteOf(root))
        assertFalse(noteOf(root).contains("=="), noteOf(root))
    }

    @Test
    fun extractingATextThatAlreadyHasAHighlightFoldsTheHighlightIn() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val hl = mark(doc.id, 3, 110, "brown fox")
        val s1 = v.save(doc, "my.pdf", listOf(hl))
        assertEquals(listOf(hl.id), blocks(root)) // alone it is a block of its own
        val host = extract(doc.id, 3, 100, "The quick brown fox jumps over the lazy dog")
        val s2 = v.save(s1.doc, "my.pdf", listOf(host))
        assertEquals(listOf(host.id), blocks(root)) // its block is gone, the text shows it
        assertTrue(noteOf(root).contains("The quick ==brown fox== jumps"), noteOf(root))
        // deleting the extract brings the highlight back as a block of its own
        v.save(s2.doc, "my.pdf", Edits.delete(v.readAnnotations(doc.id), host.id, "dev"))
        assertEquals(listOf(hl.id), blocks(root))
        assertTrue(noteOf(root).contains("==brown fox== [p.3]"), noteOf(root))
    }

    @Test
    fun marksInsideListItemsAndOutsideAnyExtractBehave() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val item = extract(doc.id, 3, 100, "The quick brown fox", role = "item")
        val list = Annotation(id = Ids.newId(), doc = doc.id, kind = "list", items = listOf(ListItem(item.id)), rev = Rev(1, "t", "dev"))
        val s1 = v.save(doc, "my.pdf", listOf(item, list))
        val inside = mark(doc.id, 3, 104, "quick", "underline")
        val outside = mark(doc.id, 3, 300, "somewhere else")
        v.save(s1.doc, "my.pdf", listOf(inside, outside))
        assertEquals(listOf(list.id, outside.id), blocks(root))
        assertTrue(noteOf(root).contains("- The <u>quick</u> brown fox [p.3]"), noteOf(root))
        assertTrue(noteOf(root).contains("==somewhere else== [p.3]"), noteOf(root))
    }

    @Test
    fun aBlockTheUserEditedIsLeftAloneWhenAMarkAppearsInsideIt() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val host = extract(doc.id, 3, 100, "The quick brown fox jumps over the lazy dog")
        val s1 = v.save(doc, "my.pdf", listOf(host))
        val f = File(root, "PDF Notes/My Book.md")
        f.writeText(f.readText().replace("The quick", "My own words, quick"))
        val s2 = v.save(s1.doc, "my.pdf", listOf(mark(doc.id, 3, 110, "brown fox")))
        assertFalse(s2.outcomes.values.any { it == Outcome.CONFLICT }) // quiet: only the mark changed
        assertTrue(noteOf(root).contains("My own words, quick brown fox"), noteOf(root))
    }

    @Test
    fun changingATypeUpdatesTheNoteBlockAndTakesStrikethroughOutOfIt() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val hl = mark(doc.id, 3, 300, "somewhere else")
        val s1 = v.save(doc, "my.pdf", listOf(hl))
        assertTrue(noteOf(root).contains("==somewhere else== [p.3]"), noteOf(root))
        val toUnderline = Edits.style(v.readAnnotations(doc.id), hl.id, "dev", type = "underline")
        val s2 = v.save(s1.doc, "my.pdf", toUnderline)
        assertTrue(noteOf(root).contains("<u>somewhere else</u> [p.3]"), noteOf(root))
        assertEquals(listOf(hl.id), blocks(root))
        // strikethrough is kept out of notes: its block goes
        val toStrike = Edits.style(v.readAnnotations(doc.id), hl.id, "dev", type = "strike")
        val s3 = v.save(s2.doc, "my.pdf", toStrike)
        assertEquals(emptyList(), blocks(root))
        assertFalse(noteOf(root).contains("somewhere else"), noteOf(root))
        // and back to a highlight: the block returns
        v.save(s3.doc, "my.pdf", Edits.style(v.readAnnotations(doc.id), hl.id, "dev", type = "highlight"))
        assertEquals(listOf(hl.id), blocks(root))
        assertTrue(noteOf(root).contains("==somewhere else=="), noteOf(root))
    }

    @Test
    fun changingTheTypeOfAMarkInsideAnExtractChangesItsTwinInTheText() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val host = extract(doc.id, 3, 100, "The quick brown fox jumps over the lazy dog")
        val hl = mark(doc.id, 3, 110, "brown fox")
        val s1 = v.save(doc, "my.pdf", listOf(host, hl))
        assertTrue(noteOf(root).contains("The quick ==brown fox== jumps"), noteOf(root))
        val s2 = v.save(s1.doc, "my.pdf", Edits.style(v.readAnnotations(doc.id), hl.id, "dev", type = "squiggly"))
        assertTrue(noteOf(root).contains("The quick `brown fox` jumps"), noteOf(root))
        // strikethrough leaves the text as it was: no markup, no block of its own
        v.save(s2.doc, "my.pdf", Edits.style(v.readAnnotations(doc.id), hl.id, "dev", type = "strike"))
        assertEquals(listOf(host.id), blocks(root))
        assertTrue(noteOf(root).contains("The quick brown fox jumps"), noteOf(root))
    }

    private fun reanchor(a: Annotation, start: Int, end: Int, text: String) =
        a.copy(anchor = Anchor(a.anchor!!.page, a.anchor!!.quads, Quote(text), start, end), pdf = "pending", rev = Rev(a.rev.n + 1, "t", "dev"))

    @Test
    fun dragginAMarkOutOfItsExtractGivesItABlockAndTakesItOutOfTheText() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val host = extract(doc.id, 3, 100, "The quick brown fox jumps over the lazy dog")
        val hl = mark(doc.id, 3, 110, "brown fox")
        val s1 = v.save(doc, "my.pdf", listOf(host, hl))
        assertTrue(noteOf(root).contains("The quick ==brown fox== jumps"), noteOf(root))
        assertEquals(listOf(host.id), blocks(root))
        // the end handle is dragged past the end of the extract
        val s2 = v.save(s1.doc, "my.pdf", listOf(reanchor(hl, 110, 160, "brown fox jumps over the lazy dog and more")))
        assertTrue(noteOf(root).contains("The quick brown fox jumps over the lazy dog"), noteOf(root))
        assertFalse(noteOf(root).contains("==brown fox=="), noteOf(root))
        assertEquals(setOf(host.id, hl.id), blocks(root).toSet())
        // and back inside: the text shows it again and the block goes
        val back = reanchor(v.readAnnotations(doc.id).first { it.id == hl.id }, 110, 119, "brown fox")
        v.save(s2.doc, "my.pdf", listOf(back))
        assertTrue(noteOf(root).contains("The quick ==brown fox== jumps"), noteOf(root))
        assertEquals(listOf(host.id), blocks(root))
    }

    @Test
    fun dragginAnEndOfAStandaloneMarkRewritesItsBlock() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val hl = mark(doc.id, 3, 300, "somewhere else")
        val s1 = v.save(doc, "my.pdf", listOf(hl))
        v.save(s1.doc, "my.pdf", listOf(reanchor(hl, 300, 322, "somewhere else entirely")))
        assertTrue(noteOf(root).contains("==somewhere else entirely=="), noteOf(root))
        assertFalse(noteOf(root).contains("==somewhere else=="), noteOf(root))
        assertEquals(listOf(hl.id), blocks(root))
    }

    @Test
    fun resizingAnExtractRewritesItsBlockAndLetsGoOfMarksItNoLongerCovers() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val host = extract(doc.id, 3, 100, "The quick brown fox jumps over the lazy dog")
        val hl = mark(doc.id, 3, 135, "lazy dog")
        val s1 = v.save(doc, "my.pdf", listOf(host, hl))
        assertTrue(noteOf(root).contains("the ==lazy dog== [p.3]"), noteOf(root))
        // the end handle of the extract is dragged back: the highlight is outside now and has a block of its own
        val all = v.readAnnotations(doc.id)
        val changed = Edits.resize(all, host.id, "dev", anchor = Anchor(3, host.anchor!!.quads, Quote("The quick brown fox jumps"), 100, 125))
        assertEquals(listOf(host.id), changed.map { it.id })
        assertEquals("", changed.single().pdf) // a plain extract is not written into the PDF
        v.save(s1.doc, "my.pdf", changed)
        val note = noteOf(root)
        assertTrue(note.contains("The quick brown fox jumps [p.3]"), note)
        assertFalse(note.contains("over the"), note)
        assertEquals(setOf(host.id, hl.id), blocks(root).toSet())
    }

    @Test
    fun resizingAListItemRewritesItsList() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf")
        val item = extract(doc.id, 3, 100, "first point", role = "item")
        val list = Annotation(id = Ids.newId(), doc = doc.id, kind = "list", items = listOf(ListItem(item.id)), rev = Rev(1, "t", "dev"))
        val s1 = v.save(doc, "my.pdf", listOf(item, list))
        assertTrue(noteOf(root).contains("first point"), noteOf(root))
        val changed = Edits.resize(v.readAnnotations(doc.id), item.id, "dev", anchor = Anchor(3, item.anchor!!.quads, Quote("first point and more"), 100, 120))
        assertEquals(setOf(item.id, list.id), changed.map { it.id }.toSet())
        v.save(s1.doc, "my.pdf", changed)
        assertTrue(noteOf(root).contains("first point and more"), noteOf(root))
    }

    @Test
    fun marksOnAPdfWithNotesSwitchedOffKeepTheirRecordButMakeNoNote() {
        val root = tmp()
        val v = VaultStore(root)
        val doc = v.newDoc("My Book", fp(), 10, "/sdcard/Books/my.pdf").copy(noNotes = true)
        v.writeDoc(doc)
        val m = extract(doc.id, 2, 5, "Some words").copy(mark = "highlight", color = "yellow", pdf = "pending", inNote = false)
        val saved = v.save(doc, "my.pdf", listOf(m))
        assertEquals(Outcome.UNCHANGED, saved.outcomes[m.id])
        assertEquals("", saved.doc.note)
        assertFalse(File(root, "PDF Notes").exists() && File(root, "PDF Notes").listFiles().orEmpty().isNotEmpty(), "no note is made")
        val back = v.readAnnotations(doc.id).single()
        assertEquals("highlight", back.mark)
        assertFalse(back.inNote)
        assertTrue(v.readDoc(doc.id)!!.noNotes)
        // taking it away again leaves no note either
        v.save(saved.doc, "my.pdf", listOf(Edits.delete(listOf(back), m.id, "dev").single()))
        assertTrue(v.readAnnotations(doc.id).none { !it.deleted })
        assertFalse(File(root, "PDF Notes").exists() && File(root, "PDF Notes").listFiles().orEmpty().isNotEmpty())
    }
}
