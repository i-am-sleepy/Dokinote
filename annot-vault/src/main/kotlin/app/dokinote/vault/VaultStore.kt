package app.dokinote.vault

import app.dokinote.annot.Annotation
import app.dokinote.annot.DocRecord
import app.dokinote.annot.Edits
import app.dokinote.annot.Ids
import app.dokinote.annot.Json
import app.dokinote.annot.Merge
import app.dokinote.annot.NoteMarkdown
import app.dokinote.annot.NoteMarkdown.Outcome
import app.dokinote.annot.TopicRecord
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Result of writing records and their Markdown projection. [outcomes] is per annotation id; [keptEdits] lists the ids
 * whose note block was removed although the user had edited it (a copy of the edited text is in the vault history).
 */
/** [all] are the annotations of the PDF as they are after the save (so the caller need not read them again). */
class Saved(
    val note: File?, val outcomes: Map<String, Outcome>, val doc: DocRecord, val keptEdits: List<String> = emptyList(),
    val all: List<Annotation> = emptyList(),
)

/**
 * Reads and writes the vault files (design section 3): the sidecar under `.dokinote/` is canonical, the companion note
 * under `PDF Notes/` is a projection. Every write goes to a temp file in the same folder, then an atomic rename.
 * One instance per vault folder; not thread-safe, callers serialise (the app uses one IO call at a time).
 */
class VaultStore(val root: File) {
    private val dk = File(root, ".dokinote")
    private val docs = File(dk, "docs")
    private val ann = File(dk, "ann")
    private val history = File(dk, "history")

    // ------------------------------------------------------------------ files

    private fun docFile(id: String) = File(docs, "$id.json")
    private fun annDir(docId: String) = File(ann, docId)
    private fun annFile(docId: String, id: String) = File(annDir(docId), "$id.json")

    fun noteFile(doc: DocRecord): File? = doc.note.takeIf { it.isNotEmpty() }?.let { File(root, it) }

    private fun writeAtomic(target: File, text: String) {
        val dir = target.parentFile ?: throw IllegalStateException("No folder for $target")
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw java.io.IOException("Cannot create folder $dir")
        val tmp = File(dir, ".${target.name}.tmp${System.nanoTime()}")
        try {
            tmp.writeBytes(text.toByteArray(Charsets.UTF_8))
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    // ------------------------------------------------------------------ documents

    fun readDoc(id: String): DocRecord? = readJson(docFile(id))?.let { runCatching { DocRecord.fromJson(it) }.getOrNull() }

    fun listDocs(): List<DocRecord> =
        docs.listFiles { f -> f.isFile && f.name.endsWith(".json") && !f.name.startsWith(".") }.orEmpty()
            .mapNotNull { f -> readJson(f)?.let { runCatching { DocRecord.fromJson(it) }.getOrNull() } }

    fun writeDoc(doc: DocRecord) = writeAtomic(docFile(doc.id), doc.toJsonText())

    /**
     * Finds the record of a PDF: by fingerprint, and for a weak fingerprint (no text, e.g. scans) only when a file of
     * the same name was seen before. Null means the PDF is new to this vault.
     */
    fun findDoc(fingerprint: Fingerprint, fileName: String): DocRecord? = listDocs().firstOrNull { d ->
        d.fingerprint == fingerprint.value && (!fingerprint.weak || d.paths.any { it.substringAfterLast('/') == fileName })
    }

    fun newDoc(title: String, fingerprint: Fingerprint, pages: Int, path: String?): DocRecord =
        DocRecord(Ids.newId(), title, fingerprint.value, pages, listOfNotNull(path))

    /** Remembers a path the PDF was opened from (so links can find it again). */
    fun rememberPath(doc: DocRecord, path: String?): DocRecord {
        if (path == null || path in doc.paths) return doc
        val next = doc.copy(paths = (listOf(path) + doc.paths).take(8))
        writeDoc(next)
        return next
    }

    // ------------------------------------------------------------------ annotations

    fun readAnnotations(docId: String): List<Annotation> =
        annDir(docId).listFiles { f -> f.isFile && f.name.endsWith(".json") && !f.name.startsWith(".") }.orEmpty()
            .mapNotNull { f -> readJson(f)?.let { runCatching { Annotation.fromJson(it) }.getOrNull() } }

    fun writeAnnotation(a: Annotation) {
        val f = annFile(a.doc, a.id)
        if (f.isFile) keepHistory(f, a.id)
        writeAtomic(f, a.toJsonText())
    }

    /** The old record goes to `history/<annId>/<rev>.json` before it is overwritten; the newest 20 are kept. */
    private fun keepHistory(current: File, annId: String) {
        val old = readJson(current) ?: return
        val n = ((old["rev"] as? Map<*, *>)?.get("n") as? Number)?.toInt() ?: 0
        val dir = File(history, annId)
        try {
            writeAtomic(File(dir, "$n.json"), Json.write(old))
            dir.listFiles { f -> f.name.endsWith(".json") && !f.name.startsWith(".") }
                ?.sortedByDescending { it.nameWithoutExtension.toIntOrNull() ?: -1 }?.drop(20)?.forEach { it.delete() }
        } catch (_: Exception) {
            // History is best effort; losing it must never block saving.
        }
    }

    /** The text of a block the user edited, saved before the block is deleted: `history/<annId>/removed-<hash>.md`. */
    private fun backupBlock(annId: String, raw: String) {
        try {
            writeAtomic(File(File(history, annId), "removed-" + Ids.sha1Hex(raw).take(8) + ".md"), raw + "\n")
        } catch (_: Exception) {
            // Best effort, like the record history.
        }
    }

    // ------------------------------------------------------------------ companion note

    /** Chooses (once) the note file of a document and records it. Never takes over a note that belongs to another PDF. */
    fun ensureNote(doc: DocRecord, pdfName: String): DocRecord {
        if (doc.note.isNotEmpty()) return doc
        val base = safeName(doc.title.ifBlank { pdfName.substringBeforeLast('.') })
        var n = 1
        while (true) {
            val rel = "PDF Notes/" + base + (if (n == 1) "" else " ($n)") + ".md"
            val f = File(root, rel)
            if (!f.exists()) return doc.copy(note = rel).also { writeDoc(it) }
            if (readNoteDocId(f) == doc.id) return doc.copy(note = rel).also { writeDoc(it) }
            n++
        }
    }

    private fun readNoteDocId(f: File): String? = readFrontKey(f, "dk-doc")

    /** A value from the note's frontmatter (`dk-doc`, `dk-note`), or null. */
    private fun readFrontKey(f: File, key: String): String? {
        val head = runCatching { f.bufferedReader().use { r -> (0 until 8).mapNotNull { r.readLine() } } }.getOrNull() ?: return null
        if (head.firstOrNull()?.trim() != "---") return null
        return head.drop(1).takeWhile { it.trim() != "---" }.firstOrNull { it.startsWith("$key:") }?.substringAfter(':')?.trim()
    }

    /**
     * Writes [changed] to the sidecar, then projects them into their notes: the document's own note, or the topic note
     * an annotation was assigned to (new blocks go to the end there: the order extracted). Deleted records remove their
     * block (a block the user edited goes too, its text is kept in the history). Lists take their text from the sources
     * found in the sidecar. An edit from the app never overwrites a block the user edited (CONFLICT).
     */
    fun save(doc: DocRecord, pdfName: String, changed: List<Annotation>): Saved {
        val withNote = if (changed.any { it.topic.isEmpty() && !it.deleted && it.inNote }) ensureNote(doc, pdfName) else doc
        // A PDF whose first extracts all go to topic notes has no own note, so its record must be written here: without it
        // the PDF is not found again (fingerprint) and links from the notes cannot open it.
        if (!docFile(withNote.id).isFile) writeDoc(withNote)
        // A mark or extract that was moved (its ends dragged) may have left the extract that showed it, or let go of marks it
        // showed: the old place is projected again too.
        val moved = changed.mapNotNull { c ->
            val now = c.anchor
            if (c.kind != "extract" || now == null) return@mapNotNull null
            val old = readJson(annFile(c.doc, c.id))?.let { runCatching { Annotation.fromJson(it) }.getOrNull() } ?: return@mapNotNull null
            val was = old.anchor ?: return@mapNotNull null
            if (was.sameSpot(now)) null else old
        }
        for (a in changed) writeAnnotation(a)
        val all = readAnnotations(withNote.id).associateBy { it.id }
        val outcomes = LinkedHashMap<String, Outcome>()
        val keptEdits = ArrayList<String>()
        // A mark inside an extract is shown in that extract's block (see Merge): when one changes, the other is projected again.
        val extra = Merge.affected(changed + moved, all.values)
        val quiet = extra.mapTo(HashSet()) { it.id }
        for ((topicId, group) in (changed + extra).groupBy { it.topic }) {
            if (topicId.isEmpty()) {
                val own = noteFile(withNote)
                if (own == null) group.forEach { outcomes[it.id] = Outcome.UNCHANGED }
                else project(own, { NoteMarkdown.newNote(withNote.title.ifBlank { pdfName }, withNote.id, pdfName) }, group, all, false, outcomes, keptEdits, quiet)
            } else {
                val topic = readTopic(topicId)?.let { t -> if (t.file.isEmpty() && group.all { it.deleted }) t else ensureTopicNote(t) }
                val file = topic?.file?.takeIf { it.isNotEmpty() }?.let { File(root, it) }
                if (topic == null || file == null) group.forEach { outcomes[it.id] = Outcome.UNCHANGED }
                else project(file, { NoteMarkdown.newTopicNote(topic.title, topic.id) }, group, all, true, outcomes, keptEdits, quiet)
            }
        }
        return Saved(noteFile(withNote), outcomes, withNote, keptEdits.toList(), all.values.toList())
    }

    /**
     * Applies [group] to one note file. [fresh] makes the text of a note that does not exist yet. [quiet] are records that
     * were not changed themselves, only projected again; a block of theirs the user edited is left alone without a report.
     */
    private fun project(
        note: File, fresh: () -> String, group: List<Annotation>, all: Map<String, Annotation>, append: Boolean,
        outcomes: MutableMap<String, Outcome>, keptEdits: MutableList<String>, quiet: Set<String> = emptySet(),
    ) {
        var attempt = 0
        while (true) {
            val before = if (note.isFile) note.lastModified() to note.length() else null
            var text = if (note.isFile) note.readText(Charsets.UTF_8) else fresh()
            for (a in group) {
                keptEdits.remove(a.id)
                when {
                    a.kind == "extract" && a.role == "item" && !a.deleted -> outcomes[a.id] = Outcome.UNCHANGED // shown inside its list
                    a.mark.isNotEmpty() && !a.inNote && !a.deleted -> {
                        // A mark kept out of the note has no block; one that had it (its type was changed to such a type) loses it.
                        val has = NoteMarkdown.parseBlocks(text).any { it.id == a.id }
                        val removed = if (has) NoteMarkdown.remove(text, a.id) else null
                        if (removed != null) text = removed
                        outcomes[a.id] = if (!has) Outcome.UNCHANGED else if (removed != null) Outcome.REPLACED else Outcome.CONFLICT
                    }
                    a.mark.isNotEmpty() && !a.deleted && Merge.isAbsorbed(a, all.values) -> {
                        // Shown inside the extract that holds it (or the head of the marks it shares text with): a block of its own, if it still has one, goes (unless edited).
                        val block = NoteMarkdown.parseBlocks(text).firstOrNull { it.id == a.id }
                        val removed = if (block == null) null else NoteMarkdown.remove(text, a.id)
                        if (block == null) {
                            outcomes[a.id] = Outcome.UNCHANGED
                        } else if (removed == null) {
                            if (a.id !in quiet) outcomes[a.id] = Outcome.CONFLICT
                        } else {
                            text = removed
                            outcomes[a.id] = Outcome.REPLACED
                        }
                    }
                    a.deleted -> {
                        // Deleting is the user's explicit act, so a block they edited goes too; their edit is kept in history.
                        val block = NoteMarkdown.parseBlocks(text).firstOrNull { it.id == a.id }
                        if (block == null) {
                            outcomes[a.id] = Outcome.UNCHANGED
                        } else {
                            if (NoteMarkdown.bodyHash(block.body) != block.hash) {
                                backupBlock(a.id, text.substring(block.start, block.end))
                                keptEdits.add(a.id)
                            }
                            text = NoteMarkdown.remove(text, a.id, force = true) ?: text
                            outcomes[a.id] = Outcome.REPLACED
                        }
                    }
                    else -> {
                        val rendered = if (a.kind == "list") NoteMarkdown.renderList(a, all) else NoteMarkdown.renderExtract(a, all.values)
                        val u = NoteMarkdown.upsert(text, rendered, append)
                        text = u.text
                        if (!(u.outcome == Outcome.CONFLICT && a.id in quiet)) outcomes[a.id] = u.outcome
                    }
                }
            }
            text = NoteMarkdown.normaliseLayout(text)
            val original = if (note.isFile) note.readText(Charsets.UTF_8) else null
            if (text == original) return
            // Compare-and-swap: if something else wrote the note meanwhile, redo the merge on the new content once.
            val now = if (note.isFile) note.lastModified() to note.length() else null
            if (now != before && attempt == 0) {
                attempt++
                continue
            }
            writeAtomic(note, text)
            return
        }
    }

    // ------------------------------------------------------------------ deleting from the Note view

    /**
     * Takes a block out of a note as the Note view lists it: whichever PDF it came from, whether or not it was edited, and
     * also when its record is already gone. The records behind it are deleted too (so that PDF loses its dots and marks),
     * unless the block is only a copy or a left-over; then just the block goes. Edited text is kept in the history.
     * Returns the save of the PDF it belonged to, null when no record changed.
     */
    fun deleteBlock(current: DocRecord?, topicId: String, blockId: String, by: String): Saved? {
        val file = noteFileOf(current, topicId)?.takeIf { it.isFile } ?: return null
        val block = NoteMarkdown.parseBlocks(file.readText(Charsets.UTF_8)).firstOrNull { it.id == blockId } ?: return null
        // the PDF it came from: named by its page link; an edit may have removed the link, then whoever has the record
        val owner = NoteMarkdown.docOf(block.body)?.let { readDoc(it) }
            ?: current?.takeIf { annFile(it.id, blockId).isFile }
            ?: listDocs().firstOrNull { annFile(it.id, blockId).isFile }
        var saved: Saved? = null
        if (owner != null) {
            val all = readAnnotations(owner.id)
            val record = all.firstOrNull { it.id == blockId && !it.deleted }
            // only the record this block shows: of this very note, and not shown inside another block
            val shownHere = record != null && record.topic == topicId && (topicId.isNotEmpty() || owner.id == current?.id) &&
                !Merge.isAbsorbed(record, all.filter { !it.deleted })
            if (shownHere) {
                val pdfName = owner.paths.firstOrNull()?.substringAfterLast('/') ?: (owner.title + ".pdf")
                saved = save(owner, pdfName, Edits.deleteBlock(all, blockId, by))
            }
        }
        val text = file.readText(Charsets.UTF_8)
        val left = NoteMarkdown.parseBlocks(text).firstOrNull { it.id == blockId }
        if (left != null) {
            if (NoteMarkdown.bodyHash(left.body) != left.hash) backupBlock(blockId, text.substring(left.start, left.end))
            NoteMarkdown.remove(text, blockId, force = true)?.let { writeAtomic(file, it) }
        }
        return saved
    }

    // ------------------------------------------------------------------ pages of the PDF changed

    /**
     * The pages of a PDF were changed (deleted, moved, turned; see `PageRemap`). [newDoc] carries the new fingerprint and page
     * count and is written first, so the PDF is found again. [moved] are written with their new pages and projected again (the
     * page links in the notes follow). [keep] are records whose page was removed but whose text stays in the notes: the block
     * is cut from the PDF (`NoteMarkdown.detach`) and the record deleted. [drop] are records (already marked deleted) that go
     * with their blocks.
     */
    fun pagesChanged(newDoc: DocRecord, pdfName: String, moved: List<Annotation>, keep: List<Annotation>, drop: List<Annotation>, by: String): Saved {
        writeDoc(newDoc)
        for (a in keep) {
            val note = noteFileOf(newDoc, a.topic)?.takeIf { it.isFile }
            if (note != null) {
                val text = note.readText(Charsets.UTF_8)
                val cut = NoteMarkdown.detach(text, a.id)
                if (cut != null && cut != text) writeAtomic(note, cut)
            }
            writeAnnotation(a.copy(deleted = true, rev = a.next(by)))
        }
        return save(newDoc, pdfName, moved + drop)
    }

    // ------------------------------------------------------------------ topic notes

    private fun topicFile(id: String) = File(File(dk, "notes"), "$id.json")

    fun readTopic(id: String): TopicRecord? = readJson(topicFile(id))?.let { runCatching { TopicRecord.fromJson(it) }.getOrNull() }

    fun listTopics(): List<TopicRecord> =
        File(dk, "notes").listFiles { f -> f.isFile && f.name.endsWith(".json") && !f.name.startsWith(".") }.orEmpty()
            .mapNotNull { f -> readJson(f)?.let { runCatching { TopicRecord.fromJson(it) }.getOrNull() } }
            .sortedBy { it.createdAt }

    fun writeTopic(t: TopicRecord) = writeAtomic(topicFile(t.id), t.toJsonText())

    /** A new topic note record (its file is chosen when the first block is written). */
    fun newTopic(title: String): TopicRecord = TopicRecord(Ids.newId(), title.trim().ifEmpty { "Topic" }).also { writeTopic(it) }

    /** Chooses (once) the file of a topic note: `PDF Notes/<title>.md`, never one that belongs to something else. */
    fun ensureTopicNote(topic: TopicRecord): TopicRecord {
        if (topic.file.isNotEmpty()) return topic
        val base = safeName(topic.title)
        var n = 1
        while (true) {
            val rel = "PDF Notes/" + base + (if (n == 1) "" else " ($n)") + ".md"
            val f = File(root, rel)
            if (!f.exists() || readFrontKey(f, "dk-note") == topic.id) return topic.copy(file = rel).also { writeTopic(it) }
            n++
        }
    }

    /** Rewrites an existing note in the current block layout (whitespace only). Returns true when it changed the file. */
    fun tidyNote(doc: DocRecord): Boolean {
        val note = noteFile(doc)?.takeIf { it.isFile } ?: return false
        val text = note.readText(Charsets.UTF_8)
        val tidy = NoteMarkdown.normaliseLayout(text)
        if (tidy == text) return false
        writeAtomic(note, tidy)
        return true
    }

    // ------------------------------------------------------------------ arranging a note

    /** The note a view shows: the document's own note ([topicId] empty) or a topic note. Null when it has no file yet. */
    fun noteFileOf(doc: DocRecord?, topicId: String): File? =
        if (topicId.isEmpty()) doc?.let { noteFile(it) }
        else readTopic(topicId)?.file?.takeIf { it.isNotEmpty() }?.let { File(root, it) }

    /** Changes whenever the note file does (touch or size), for cheap polling. 0 while there is no file. */
    fun noteStamp(doc: DocRecord?, topicId: String): Long {
        val f = noteFileOf(doc, topicId)?.takeIf { it.isFile } ?: return 0L
        return f.lastModified() * 31 + f.length()
    }

    /** One managed block as the Note view lists it. [docId] is the PDF its page link points to ("" when none). */
    class NoteBlockInfo(val id: String, val text: String, val docId: String, val page: Int, val edited: Boolean)

    /** The blocks of a note in file order. */
    fun readNoteBlocks(doc: DocRecord?, topicId: String): List<NoteBlockInfo> {
        val f = noteFileOf(doc, topicId)?.takeIf { it.isFile } ?: return emptyList()
        return NoteMarkdown.parseBlocks(f.readText(Charsets.UTF_8)).map { b ->
            NoteBlockInfo(
                b.id, NoteMarkdown.preview(b.body), NoteMarkdown.docOf(b.body).orEmpty(), b.page,
                NoteMarkdown.bodyHash(b.body) != b.hash,
            )
        }
    }

    /** Title of a document in this vault, for labelling blocks from other PDFs. */
    fun docTitle(id: String): String = readDoc(id)?.title.orEmpty()

    /**
     * Puts the blocks of a note file in the order of [ids] (see [NoteMarkdown.reorder]). Returns the full order now in the
     * file. The file is read again just before writing; if it changed meanwhile the arrangement is redone once.
     */
    private fun arrangeFile(f: File, ids: List<String>): List<String> {
        var attempt = 0
        while (true) {
            val before = f.lastModified() to f.length()
            val text = f.readText(Charsets.UTF_8)
            val moved = NoteMarkdown.reorder(text, ids)
            if (moved == text) return NoteMarkdown.parseBlocks(text).map { it.id }
            val now = f.lastModified() to f.length()
            if (now != before && attempt == 0) {
                attempt++
                continue
            }
            writeAtomic(f, moved)
            return NoteMarkdown.parseBlocks(moved).map { it.id }
        }
    }

    /**
     * Arranges a note: the blocks follow [ids], and the resulting full order is recorded in the note's record (the topic, or
     * the document for its own note). Returns the document record, which changes only for an own note.
     */
    fun reorder(doc: DocRecord, topicId: String, ids: List<String>): DocRecord {
        if (topicId.isNotEmpty()) {
            reorderTopic(topicId, ids)
            return doc
        }
        val f = noteFile(doc)?.takeIf { it.isFile } ?: return doc
        val full = arrangeFile(f, ids)
        if (doc.order == full) return doc
        return doc.copy(order = full).also { writeDoc(it) }
    }

    /** Arranges a topic note (also usable by a PDF that has no record of its own yet). */
    fun reorderTopic(topicId: String, ids: List<String>) {
        val topic = readTopic(topicId) ?: return
        val f = topic.file.takeIf { it.isNotEmpty() }?.let { File(root, it) }?.takeIf { it.isFile } ?: return
        val full = arrangeFile(f, ids)
        if (topic.order != full) writeTopic(topic.copy(order = full))
    }

    // ------------------------------------------------------------------ helpers

    private fun readJson(f: File): Map<String, Any?>? {
        if (!f.isFile) return null
        return try {
            Json.parseObject(f.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            null // unreadable or half-written by another tool: skip, never crash the app
        }
    }

    companion object {
        /** A file name Obsidian and Android accept: no path or link characters. */
        fun safeName(title: String): String {
            val s = title.replace(Regex("[\\\\/:*?\"<>|#^\\[\\]\\u0000-\\u001F]"), "-").replace(Regex("\\s+"), " ").trim().trim('.')
            return s.take(80).trim().ifEmpty { "Untitled" }
        }
    }
}

/** Identity of a PDF from its content (design section 5): page count + normalised text of the first and last page. */
class Fingerprint(val value: String, val weak: Boolean) {
    companion object {
        fun of(pageCount: Int, firstPageText: String, lastPageText: String): Fingerprint {
            fun norm(s: String) = s.filter { it.isLetterOrDigit() }.lowercase().take(1500)
            val a = norm(firstPageText)
            val b = norm(lastPageText)
            return Fingerprint(Ids.sha1Hex("$pageCount|$a|$b"), weak = a.length + b.length < 80)
        }
    }
}
