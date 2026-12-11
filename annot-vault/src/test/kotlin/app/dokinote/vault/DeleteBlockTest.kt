package app.dokinote.vault

import app.dokinote.annot.Anchor
import app.dokinote.annot.Annotation
import app.dokinote.annot.DocRecord
import app.dokinote.annot.Edits
import app.dokinote.annot.Ids
import app.dokinote.annot.NoteMarkdown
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

private fun root(): File = Files.createTempDirectory("vault").toFile().also { it.deleteOnExit() }

private fun doc(v: VaultStore, title: String): DocRecord {
    val text = "$title: a page of text that is long enough to make a strong fingerprint for this test case"
    return v.newDoc(title, Fingerprint.of(10, text, text.reversed()), 10, "/sdcard/Books/$title.pdf")
}

private fun extract(d: DocRecord, text: String, start: Int, topic: String = "", mark: String = "") = Annotation(
    id = Ids.newId(), doc = d.id, kind = "extract", topic = topic, mark = mark, pdf = if (mark.isEmpty()) "" else "written",
    anchor = Anchor(2, floatArrayOf(0.1f, 0.1f, 0.2f, 0.1f, 0.1f, 0.12f, 0.2f, 0.12f), Quote(text), start, start + text.length),
    rev = Rev(1, "t", "dev"),
)

/** Deleting a row of the Note view (reported 2026-12-10: edited extracts and texts of other PDFs could not be deleted). */
class DeleteBlockTest {
    private fun File.note(rel: String) = File(this, rel).readText()

    private fun ids(text: String) = NoteMarkdown.parseBlocks(text).map { it.id }

    @Test
    fun aTextOfAnotherPdfInATopicNoteIsDeletedWithItsRecord() {
        val r = root()
        val v = VaultStore(r)
        val topic = v.newTopic("Edema")
        val other = doc(v, "Other")
        val here = doc(v, "Here")
        val a = extract(other, "from the other book", 5, topic.id)
        v.save(other, "Other.pdf", listOf(a))
        val b = extract(here, "from this book", 5, topic.id)
        v.save(here, "Here.pdf", listOf(b))
        assertNotNull(v.deleteBlock(here, topic.id, a.id, "dev"))
        assertEquals(listOf(b.id), ids(r.note("PDF Notes/Edema.md")))
        assertTrue(v.readAnnotations(other.id).single().deleted)
        assertFalse(v.readAnnotations(here.id).single().deleted)
    }

    @Test
    fun anEditedBlockWhoseRecordIsGoneStillGoes() {
        val r = root()
        val v = VaultStore(r)
        val here = doc(v, "Here")
        val a = extract(here, "left over", 5)
        val saved = v.save(here, "Here.pdf", listOf(a))
        v.writeAnnotation(a.copy(deleted = true))
        val file = File(r, "PDF Notes/Here.md")
        file.writeText(file.readText().replace("left over", "left over, edited by hand"))
        assertNull(v.deleteBlock(saved.doc, "", a.id, "dev"))
        assertEquals(emptyList<String>(), ids(file.readText()))
        assertTrue(File(r, ".dokinote/history/${a.id}").listFiles()!!.any { it.readText().contains("edited by hand") })
    }

    @Test
    fun deletingARowTakesTheMarksShownInItAlong() {
        val r = root()
        val v = VaultStore(r)
        val here = doc(v, "Here")
        val host = extract(here, "the quick brown fox", 0)
        val inner = extract(here, "quick", 4, mark = "highlight")
        var d = v.save(here, "Here.pdf", listOf(host)).doc
        d = v.save(d, "Here.pdf", listOf(inner)).doc
        assertEquals(listOf(inner.id), Edits.shownIn(v.readAnnotations(d.id), host.id).filter { it != host.id })
        v.deleteBlock(d, "", host.id, "dev")
        assertEquals(emptyList<String>(), ids(r.note("PDF Notes/Here.md")))
        assertTrue(v.readAnnotations(d.id).all { it.deleted })

        val one = extract(here, "marked twice", 40, mark = "highlight")
        val two = extract(here, "marked twice", 40, mark = "underline")
        d = v.save(d, "Here.pdf", listOf(one)).doc
        d = v.save(d, "Here.pdf", listOf(two)).doc
        val head = ids(r.note("PDF Notes/Here.md")).single()
        v.deleteBlock(d, "", head, "dev")
        assertEquals(emptyList<String>(), ids(r.note("PDF Notes/Here.md")))
        assertTrue(v.readAnnotations(d.id).all { it.deleted })
    }

    @Test
    fun aCopyPastedIntoAnotherNoteGoesWithoutDeletingTheExtract() {
        val r = root()
        val v = VaultStore(r)
        val topic = v.newTopic("Edema")
        val here = doc(v, "Here")
        val a = extract(here, "kept", 5)
        val d = v.save(here, "Here.pdf", listOf(a)).doc
        v.save(d, "Here.pdf", listOf(extract(here, "in the topic", 50, topic.id)))
        val own = r.note("PDF Notes/Here.md")
        val block = NoteMarkdown.parseBlocks(own).single()
        val topicFile = File(r, "PDF Notes/Edema.md")
        topicFile.appendText("\n" + own.substring(block.start, block.end) + "\n")
        assertNull(v.deleteBlock(d, topic.id, a.id, "dev"))
        assertFalse(topicFile.readText().contains("kept"))
        assertTrue(r.note("PDF Notes/Here.md").contains("kept"))
        assertFalse(v.readAnnotations(d.id).first { it.id == a.id }.deleted)
    }
}
