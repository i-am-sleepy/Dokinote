package app.dokinote.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.dokinote.annot.Annotation
import app.dokinote.annot.Anchor
import app.dokinote.annot.DocRecord
import app.dokinote.annot.Edits
import app.dokinote.annot.External
import app.dokinote.annot.Ids
import app.dokinote.annot.Marks
import app.dokinote.annot.ListItem
import app.dokinote.annot.NoteMarkdown.Outcome
import app.dokinote.annot.PageMap
import app.dokinote.annot.PageRemap
import app.dokinote.annot.PageText
import app.dokinote.annot.Quote
import app.dokinote.annot.Rev
import app.dokinote.annot.Span
import app.dokinote.annot.TopicRecord
import app.dokinote.engine.DocSession
import app.dokinote.engine.ForeignMarks
import app.dokinote.engine.PdfMarks
import app.dokinote.vault.Fingerprint
import app.dokinote.vault.VaultStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** A text selection on one page, as the viewer hands it over for extraction. [page] is 0-based. */
class SelectionData(
    /** The part on the first page; [page] is 0-based. */
    val page: Int, val start: Int, val end: Int, val quads: FloatArray,
    /** All the text (over page breaks: the parts joined); [prefix] is what comes before the first part, [suffix] what follows the last. */
    val text: String, val prefix: String, val suffix: String,
    /** Set when the selection is a list as printed: its items, one per line, a tab for each level (see Quote.layout). */
    val layout: String = "",
    /** The items of such a list, each with its own page and place, for extracting them as the items of a list. */
    val parts: List<SelectionPart> = emptyList(),
    /** The parts on the pages after [page], in order, when the selection was dragged over a page break. */
    val rest: List<SelectionPiece> = emptyList(),
) {
    /** The first part and the others as pieces, first page first. */
    fun pieces(): List<SelectionPiece> = listOf(SelectionPiece(page, start, end, quads)) + rest

    /** Where this selection sits, for a record: one anchor over all its pages. */
    fun anchor(layoutToo: Boolean = true): Anchor = Anchor(
        page + 1, quads, Quote(text, prefix, suffix, if (layoutToo) layout else ""), start, end,
        rest.map { Span(it.page + 1, it.quads, it.start, it.end) },
    )

    companion object {
        /**
         * One selection from the selections of consecutive pages (each of one page): the text is joined (a word hyphenated at the
         * break is made whole), a list layout is kept when it still fits, list parts are collected with their pages.
         */
        fun join(datas: List<SelectionData>): SelectionData {
            val head = datas.first()
            if (datas.size == 1) return head
            val texts = datas.map { it.text }
            // Parts of one page (a block between them was left out) are separate paragraphs; parts of consecutive pages run on.
            val text = PageText.joinPages(texts.indices.fold(ArrayList<Pair<Int, ArrayList<String>>>()) { acc, i ->
                if (acc.isNotEmpty() && acc.last().first == datas[i].page) acc.last().second.add(texts[i]) else acc.add(datas[i].page to arrayListOf(texts[i]))
                acc
            }.map { it.second.filter { t -> t.isNotBlank() }.joinToString("\n\n") })
            val layout = if (datas.any { it.layout.isNotEmpty() } && text == texts.joinToString(" ")) {
                datas.joinToString("\n") { it.layout.ifEmpty { it.text } }
            } else {
                ""
            }
            val parts = if (datas.any { it.parts.isNotEmpty() }) {
                datas.flatMap { d ->
                    d.parts.ifEmpty { listOf(SelectionPart(d.page, 0, "", false, d.start, d.end, d.quads, d.text, d.prefix, d.suffix)) }
                }
            } else {
                emptyList()
            }
            return SelectionData(
                head.page, head.start, head.end, head.quads, text, head.prefix, datas.last().suffix, layout, parts,
                datas.drop(1).map { SelectionPiece(it.page, it.start, it.end, it.quads) },
            )
        }
    }
}

/** The part of a selection on one page ([page] 0-based). */
class SelectionPiece(val page: Int, val start: Int, val end: Int, val quads: FloatArray)

/** One item of a list in a selection. [marker] is "" for a line without one; [ordered] is true for "1." style markers. */
class SelectionPart(
    val page: Int, val level: Int, val marker: String, val ordered: Boolean, val start: Int, val end: Int, val quads: FloatArray,
    val text: String, val prefix: String, val suffix: String,
)

/**
 * Where an "item" extract goes: an existing list/line/flow, or a new one with [newTitle]. [style] is "" (bullets, or
 * numbers when [ordered]), "line", "flow" or "vflow" (see Annotation.style).
 */
class ListChoice(val listId: String?, val newTitle: String, val ordered: Boolean, val level: Int, val style: String = "")

/** Which note an extract goes to: a topic note ([topicId]), a new one ([newTopicTitle]), or the PDF's own note (both empty). */
class NoteTarget(val topicId: String = "", val newTopicTitle: String = "")

/** Remembers the last choices of the Extract sheet for the running app. */
object ExtractDefaults {
    var kind = "paragraph"
    var headingLevel = 2
    var level = 0
    var vertical = false
}

/**
 * Notes of one open document: finds its record in the vault, keeps its extracts (for the viewer overlay) and saves new
 * ones. All vault work runs on the IO dispatcher, one operation at a time.
 */
/** One block of a note as the Note view lists it. [source] names the other PDF a block comes from ("" = this PDF). */
class NoteBlock(val id: String, val text: String, val source: String, val mine: Boolean, val page: Int, val edited: Boolean)

/** A note as the Note view shows it: title, file path (relative to the vault, null until written) and blocks in file order. */
class NoteView(val title: String, val path: String?, val blocks: List<NoteBlock>)

class DocNotes(private val session: DocSession, private val name: String, private val path: String?, private val prefs: Prefs) {
    /** Live extracts of this document, for the overlay and the list picker. */
    var extracts by mutableStateOf<List<Annotation>>(emptyList())
        private set
    var lists by mutableStateOf<List<Annotation>>(emptyList())
        private set

    /** Topic notes of the vault (for the Extract sheet and the list of extracts). */
    var topics by mutableStateOf<List<TopicRecord>>(emptyList())
        private set

    /** False when the user switched notes off for this PDF. */
    var enabled by mutableStateOf(true)
        private set

    /** Title of the companion note once it exists. */
    var noteTitle by mutableStateOf<String?>(null)
        private set

    /**
     * The PDF file marks are written into: only a file Dokinote opened itself from the user's storage, never the cached
     * copy of a PDF that another app shared (writing there would change nothing the user can see).
     */
    private val pdfFile: File? = path?.let { File(it) }
        ?.takeIf { f -> runCatching { f.canonicalFile == session.file.canonicalFile }.getOrDefault(false) }

    /** A sentence for the user when marks could not be written into the PDF (they stay in the vault and on the page); null when all is well. */
    var pdfNote by mutableStateOf<String?>(null)
        private set

    /** Set when marks of other apps were just taken over ("Imported 3 annotations ..."); shown once. */
    var importMessage by mutableStateOf<String?>(null)
        private set

    /** The originals of imported marks that this session has stopped drawing, by 0-based page: only ever grows (see [hideOriginals]). */
    private val hiddenOriginals = HashMap<Int, MutableSet<String>>()

    private val lock = Mutex()
    /** Set once the pages of the PDF were changed: this object belongs to the old file and writes nothing more into it. */
    @Volatile private var frozen = false
    /** Writing marks into the PDF can take a while; it must not hold up saving the next mark (only [lock] does that). */
    private val pdfLock = Mutex()
    @Volatile private var doc: DocRecord? = null

    /** Marks and extracts being saved: shown at once, dropped when the saved record arrives (or the save fails). */
    private val previews = LinkedHashMap<String, Annotation>()
    private fun withPreviews(live: List<Annotation>): List<Annotation> {
        val extra = synchronized(previews) { previews.values.filter { p -> live.none { it.id == p.id } } }
        return if (extra.isEmpty()) live else live + extra
    }

    /** Where this PDF's own history is kept: the note its last extract went into is remembered per PDF, not for all of them. */
    private val historyKey = path ?: name
    var lastTopic by mutableStateOf(prefs.lastTopicOf(historyKey))
        private set
    fun rememberTopic(id: String) {
        if (id == lastTopic) return
        lastTopic = id
        prefs.setLastTopic(historyKey, id)
    }

    /** Id of this PDF's record in the vault, null until it has one. */
    val docId: String? get() = doc?.id

    private fun store(): VaultStore? {
        val p = prefs.vaultPath
        if (p.isBlank()) return null
        val f = File(p)
        return if (f.isDirectory) VaultStore(f) else null
    }

    private suspend fun fingerprint(): Fingerprint {
        val (a, b) = session.fingerprintTexts()
        return Fingerprint.of(session.pageCount, a, b)
    }

    /** Looks the document up in the vault and loads its extracts (only writes: the remembered path, and a one-time note layout tidy). */
    suspend fun refresh() = lock.withLock {
        withContext(Dispatchers.IO) {
            doc = null
            val s = store()
            if (s == null) {
                publish(emptyList())
                topics = emptyList()
                return@withContext
            }
            try {
                topics = s.listTopics()
                val found = s.findDoc(fingerprint(), name)?.let { s.rememberPath(it, path) }
                doc = found
                if (found != null) runCatching { s.tidyNote(found) } // one-time layout fix for notes written by older builds
                publish(if (found == null) emptyList() else s.readAnnotations(found.id), found)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                publish(emptyList())
            }
        }
    }

    /**
     * Marks imported from another app's annotation that is still in the file (not yet replaced or taken out) are painted by
     * Dokinote, so the original must not be drawn as well. The set only grows during a session: the open document still holds
     * the original after the file no longer does.
     */
    private fun hideOriginals(all: List<Annotation>) {
        var grew = false
        for (a in all) {
            if (a.src.isEmpty() || a.mark.isEmpty() || a.pdf == "written" || a.pdf == "removed") continue
            val page = (a.anchor?.page ?: continue) - 1
            if (hiddenOriginals.getOrPut(page) { HashSet() }.add(a.src)) grew = true
        }
        if (grew) session.hideOriginals(hiddenOriginals.mapValues { it.value.toSet() })
    }

    private fun publish(all: List<Annotation>, d: DocRecord? = doc) {
        hideOriginals(all)
        val live = all.filter { !it.deleted }
        extracts = withPreviews(live.filter { it.kind == "extract" && it.anchor != null })
        lists = live.filter { it.kind == "list" }.sortedBy { it.rev.at }
        noteTitle = d?.note?.takeIf { it.isNotEmpty() }?.substringAfterLast('/')?.removeSuffix(".md")
        enabled = d?.noNotes != true
    }

    /** The vault record of this PDF, created when missing (writes the record only, not a note). */
    private suspend fun ensureDoc(s: VaultStore): DocRecord {
        val d = doc ?: s.findDoc(fingerprint(), name) ?: run {
            val title = session.info().title?.takeIf { it.isNotBlank() } ?: name.substringBeforeLast('.')
            s.newDoc(title, fingerprint(), session.pageCount, path)
        }
        return s.rememberPath(d, path)
    }

    /** Saves the selection as an extract (and list item) and writes the note. Returns the note's file name. */
    suspend fun add(
        sel: SelectionData, role: String, note: String, list: ListChoice?, target: NoteTarget = NoteTarget(),
        mark: String = "", color: String = "", opacity: Int = 0, newId: String = Ids.newId(),
    ): Result<String> {
        preview(newId, sel, role, note, list, target, mark, color, opacity)
        val result = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                val s = store() ?: return@withContext Result.failure(IllegalStateException("No vault folder is set"))
                val d = ensureDoc(s)
                val isMark = list == null && mark in Marks.types
                // Notes switched off for this PDF: no extracts, but marks work as ever (painted, written into the PDF, kept as
                // records); they just have no block in any note and never go to a topic note.
                if (d.noNotes && !isMark) return@withContext Result.failure(IllegalStateException("Notes are switched off for this PDF"))
                val by = prefs.deviceId
                val now = Ids.now()
                // A text joining an existing list/line/flow goes where that group goes; otherwise the chosen target decides.
                val existingList = list?.listId?.let { id -> s.readAnnotations(d.id).firstOrNull { it.id == id && !it.deleted } }
                val topicId: String = when {
                    d.noNotes -> ""
                    existingList != null -> existingList.topic
                    target.newTopicTitle.isNotBlank() -> s.newTopic(target.newTopicTitle).id
                    target.topicId.isNotEmpty() ->
                        s.readTopic(target.topicId)?.id ?: return@withContext Result.failure(IllegalStateException("That topic note no longer exists"))
                    else -> ""
                }
                // A list as printed, extracted as the items of a list: one item per printed item, nested as printed.
                val split = list != null && list.style == "" && prefs.splitLists && sel.parts.count { it.marker.isNotEmpty() } >= 2
                if (split && list != null) return@withContext addSplit(s, d, sel, list, existingList, topicId, newId, note)
                // One record, over one page or several: a selection dragged over a page break is still one extract.
                val extract = Annotation(
                    id = newId, doc = d.id, kind = "extract", topic = topicId,
                    anchor = sel.anchor(layoutToo = list == null),
                    role = if (list != null) "item" else role,
                    note = if (list != null) "" else note,
                    rev = Rev(1, now, by),
                    mark = if (isMark) mark else "",
                    color = if (isMark) color.ifBlank { Marks.defaultColor(mark) } else "",
                    pdf = if (isMark) "pending" else "",
                    // A strikethrough stays out of the note unless the user switched that on (Settings).
                    inNote = !d.noNotes && (list != null || !isMark || Marks.inNoteByDefault(mark) || prefs.strikeInNotes),
                    opacity = if (isMark) opacity else 0,
                )
                val changed = ArrayList<Annotation>()
                changed.add(extract)
                if (list != null) {
                    val item = ListItem(extract.id, list.level, note)
                    val existing = existingList
                    changed.add(
                        if (existing != null) existing.copy(items = existing.items + item, rev = existing.next(by, now))
                        else Annotation(
                            id = Ids.newId(), doc = d.id, kind = "list", topic = topicId, title = list.newTitle.trim(),
                            ordered = list.ordered, style = list.style, items = listOf(item), rev = Rev(1, now, by),
                        )
                    )
                }
                persist(s, d, changed, topicId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        }
        synchronized(previews) { previews.remove(newId) }
        if (result.isFailure) extracts = extracts.filter { it.id != newId }
        return result
    }

    /** Writes [changed] and the note; returns where it went (and says so when a block the user edited was left alone). */
    private suspend fun persist(s: VaultStore, d: DocRecord, changed: List<Annotation>, topicId: String): Result<String> {
        val saved = s.save(d, name, changed)
        doc = saved.doc
        topics = s.listTopics()
        publish(saved.all.ifEmpty { s.readAnnotations(saved.doc.id) }, saved.doc)
        rememberTopic(topicId)
        val where = topicId.takeIf { it.isNotEmpty() }?.let { id -> topics.firstOrNull { it.id == id }?.title } ?: noteTitle ?: "note"
        return if (saved.outcomes.values.any { it == Outcome.CONFLICT }) {
            Result.success("$where (a block you edited was left as it is)")
        } else {
            Result.success(where)
        }
    }

    /**
     * A list as printed (see ListShape) becomes the items of a list, one extract per printed item, nested as printed.
     * A new list is ordered when most of its top-level items carry numbers. The first item takes [firstId] and the user's note.
     */
    private suspend fun addSplit(
        s: VaultStore, d: DocRecord, sel: SelectionData, list: ListChoice, existing: Annotation?, topicId: String,
        firstId: String, note: String,
    ): Result<String> {
        val by = prefs.deviceId
        val now = Ids.now()
        val changed = ArrayList<Annotation>()
        val items = ArrayList<ListItem>()
        for ((i, p) in sel.parts.withIndex()) {
            val id = if (i == 0) firstId else Ids.newId()
            changed.add(
                Annotation(
                    id = id, doc = d.id, kind = "extract", topic = topicId,
                    anchor = Anchor(p.page + 1, p.quads, Quote(p.text, p.prefix, p.suffix), p.start, p.end),
                    role = "item", rev = Rev(1, now, by),
                )
            )
            items.add(ListItem(id, list.level + p.level, if (i == 0) note else "", p.marker))
        }
        val tops = sel.parts.filter { it.level == 0 && it.marker.isNotEmpty() }
        val ordered = tops.isNotEmpty() && tops.count { it.ordered } * 2 > tops.size
        changed.add(
            if (existing != null) existing.copy(items = existing.items + items, rev = existing.next(by, now))
            else Annotation(
                id = Ids.newId(), doc = d.id, kind = "list", topic = topicId, title = list.newTitle.trim(),
                ordered = ordered, style = list.style, items = items, rev = Rev(1, now, by),
            )
        )
        return persist(s, d, changed, topicId)
    }

    /** Shows what is being saved at once, with its final look; the saved record replaces it a moment later. */
    private fun preview(
        newId: String, sel: SelectionData, role: String, note: String, list: ListChoice?, target: NoteTarget,
        mark: String, color: String, opacity: Int,
    ) {
        if (list != null || !enabled || target.newTopicTitle.isNotBlank()) return
        val isMark = mark in Marks.types
        val p = Annotation(
            id = newId, doc = doc?.id ?: "", kind = "extract", topic = target.topicId,
            anchor = sel.anchor(),
            role = role, note = note, rev = Rev(1, Ids.now(), prefs.deviceId),
            mark = if (isMark) mark else "",
            color = if (isMark) color.ifBlank { Marks.defaultColor(mark) } else "",
            pdf = if (isMark) "pending" else "",
            inNote = !isMark || Marks.inNoteByDefault(mark) || prefs.strikeInNotes,
            opacity = if (isMark) opacity else 0,
        )
        synchronized(previews) { previews[newId] = p }
        extracts = extracts + p
    }

    /**
     * Takes over the text marks (highlight, underline, strikeout, squiggly) that other apps put into this PDF, so they can be
     * tapped, recoloured, resized, commented and deleted like Dokinote's own, and makes imported marks follow the Settings switch
     * "Add imported annotations to notes". The PDF is not changed here: the original stays in the file (and is not drawn while
     * Dokinote shows the PDF) until the user changes or deletes the mark, see [syncPdf]. Returns how many marks were taken over.
     * A mark with no text under it (a scanned page) stays as the PDF has it.
     */
    suspend fun importExternal(): Result<Int> = withContext(Dispatchers.IO) {
        if (frozen) return@withContext Result.success(0)
        try {
            val s = store() ?: return@withContext Result.success(0)
            val by = prefs.deviceId
            // 1. Marks imported earlier follow the switch (also when it was changed since); what is known is noted. The vault lock is
            // held for this only: reading the PDF and its page texts below must not hold up saving the user's own marks.
            val (seen, notesOn) = lock.withLock {
                val before = doc ?: s.findDoc(fingerprint(), name)
                val notesOn = before?.noNotes != true
                val known = before?.let { s.readAnnotations(it.id) }.orEmpty()
                val follow = known.filter { a ->
                    !a.deleted && a.src.isNotEmpty() && a.mark in Marks.types &&
                        a.inNote != External.inNote(a.mark, prefs.importToNotes, prefs.strikeInNotes, notesOn)
                }.map { a -> a.copy(inNote = !a.inNote, rev = a.next(by, Ids.now())) }
                if (before != null && follow.isNotEmpty()) {
                    val saved = s.save(before, name, follow)
                    doc = saved.doc
                    publish(saved.all.ifEmpty { s.readAnnotations(saved.doc.id) }, saved.doc)
                }
                // A deleted record counts as known too: its original may still be in the file.
                known.filter { it.src.isNotEmpty() }.mapTo(HashSet()) { it.src } to notesOn
            }
            if (!prefs.importExternal) return@withContext Result.success(0)
            // 2. Everything another app marked that has no record yet.
            val found = ForeignMarks.scan(session.file).filter { it.sig !in seen }
            if (found.isEmpty()) return@withContext Result.success(0)
            val now = Ids.now()
            val made = ArrayList<Annotation>()
            for (f in found) {
                val anchor = External.anchor(session.pageText(f.page), f.page + 1, f.quads) ?: continue
                // Some apps put the marked text itself into the comment: that is not a comment.
                val comment = f.comment.takeIf { PageText.collapse(it) != PageText.collapse(anchor.quote.exact) }.orEmpty()
                made.add(
                    Annotation(
                        id = Ids.newId(), doc = "", kind = "extract", anchor = anchor, role = "paragraph", note = comment,
                        rev = Rev(1, now, by), mark = f.type, color = Marks.hex(f.rgb), pdf = "adopted",
                        inNote = External.inNote(f.type, prefs.importToNotes, prefs.strikeInNotes, notesOn),
                        opacity = External.strength(f.opacity), src = f.sig,
                    )
                )
            }
            if (made.isEmpty()) return@withContext Result.success(0)
            lock.withLock {
                if (frozen) return@withLock Result.success(0)
                val d = ensureDoc(s)
                val saved = s.save(d, name, made.map { it.copy(doc = d.id) })
                doc = saved.doc
                publish(saved.all.ifEmpty { s.readAnnotations(saved.doc.id) }, saved.doc)
                importMessage = if (made.size == 1) "Imported 1 annotation from another app" else "Imported ${made.size} annotations from other apps"
                Result.success(made.size)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Writes the marks that are not in the PDF yet into it and takes out the ones deleted since (see [PdfMarks] for the
     * safety rules). Cheap when there is nothing to do; call it any time. Returns how many marks were written or removed.
     * A PDF that cannot be changed leaves its marks in the vault (they are still painted by the viewer): [pdfNote] says why.
     */
    suspend fun syncPdf(): Result<Int> = pdfLock.withLock {
        withContext(Dispatchers.IO) {
            if (frozen) return@withContext Result.success(0)
            try {
                // 1. What is to be written. The vault lock is held for this look only, so saving marks goes on meanwhile.
                val (s, d, marks) = lock.withLock {
                    val st = store() ?: return@withLock null
                    val dr = doc ?: return@withLock null
                    Triple(st, dr, st.readAnnotations(dr.id).filter { it.mark in Marks.types && it.anchor != null })
                } ?: return@withContext Result.success(0)
                // "adopted" = imported from another app and not changed since: the original in the file is all there is to show.
                val add = marks.filter { !it.deleted && it.pdf != "written" && it.pdf != "adopted" }
                // "pending" too: a mark changed (colour, type, ends) and deleted before it was written again still has its
                // old annotation in the file.
                val gone = marks.filter { it.deleted && (it.pdf == "written" || it.pdf == "pending" || it.pdf == "adopted") }
                if (add.isEmpty() && gone.isEmpty()) return@withContext Result.success(0)
                val file = pdfFile
                if (file == null) {
                    pdfNote = "This PDF was opened from another app, so its marks stay in the vault only. Open it from the file list to write them into it."
                    return@withContext Result.success(0)
                }
                // 2. The slow part, without the vault lock. A mark over a page break is one annotation on each page, all named after
                // the record. Pages it was written to earlier and no longer covers are cleaned (pdfPages; a mark written before that
                // was known sat on its first page).
                val adds = ArrayList<PdfMarks.Add>()
                val removes = ArrayList<PdfMarks.Remove>()
                for (a in add) {
                    val spans = a.anchor!!.spans
                    val here = spans.map { it.page }.toSet()
                    a.pdfPages.ifEmpty { listOf(spans.first().page) }.filter { it !in here }.mapTo(removes) { PdfMarks.Remove(a.id, it - 1) }
                    // Parts on one page (a block was left out between them) make one annotation with all their quads: it is named
                    // after the record and the page.
                    val quadsByPage = LinkedHashMap<Int, FloatArray>()
                    for (sp in spans) quadsByPage[sp.page] = (quadsByPage[sp.page] ?: FloatArray(0)) + sp.quads
                    var firstPage = true
                    for ((pg, quads) in quadsByPage) {
                        // The first time an imported mark is written, the original annotation of the other app goes out as it is replaced.
                        val replaces = if (a.src.isNotEmpty() && a.pdfPages.isEmpty()) a.src else ""
                        adds.add(PdfMarks.Add(a.id, pg - 1, a.mark, Marks.tight(quads), Marks.rgb(a.color), Marks.opacityOf(a), if (firstPage) a.note else "", replaces))
                        firstPage = false
                    }
                }
                for (g in gone) {
                    val sig = if (g.src.isNotEmpty() && g.pdfPages.isEmpty()) g.src else ""
                    (g.pdfPages + g.anchor!!.spans.map { it.page }).distinct().mapTo(removes) { PdfMarks.Remove(g.id, it - 1, sig) }
                }
                val r = PdfMarks.apply(file, adds, removes)
                when (r) {
                    is PdfMarks.Result.Done -> {
                        // 3. Record that it is done. The write state is not a change the user made, so the revision stays.
                        // A mark that was changed meanwhile stays pending and is written again next time.
                        lock.withLock {
                            val now = s.readAnnotations(d.id).associateBy { it.id }
                            for (a in add) now[a.id]?.takeIf { it.rev == a.rev }?.let {
                                s.writeAnnotation(it.copy(pdf = "written", pdfPages = a.anchor!!.spans.map { sp -> sp.page }))
                            }
                            for (a in gone) now[a.id]?.takeIf { it.rev == a.rev }?.let { s.writeAnnotation(it.copy(pdf = "removed", pdfPages = emptyList())) }
                            pdfNote = null
                            publish(s.readAnnotations(d.id))
                        }
                        Result.success(add.size + gone.size)
                    }
                    is PdfMarks.Result.Skipped -> {
                        pdfNote = r.why
                        Result.success(0)
                    }
                    is PdfMarks.Result.Failed -> {
                        pdfNote = "Could not write marks into the PDF: ${r.why}"
                        Result.failure(IllegalStateException(r.why))
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                pdfNote = "Could not write marks into the PDF: ${e.message}"
                Result.failure(e)
            }
        }
    }

    /** Called as soon as the PDF's pages were changed: from now on this object writes nothing more into the file. */
    fun freeze() {
        frozen = true
    }

    /** What a page change did to the notes: records moved to their new pages, kept as plain text, deleted. */
    class PageReport(val moved: Int, val kept: Int, val dropped: Int)

    /**
     * The pages of this PDF were changed (see `PageRemap`): the extracts and marks follow their pages, the record gets the new
     * fingerprint and page count (so the PDF is found again), links in the notes are written anew. Records on removed pages
     * stay as plain text in the notes ([keepText]) or go with their blocks. This object writes nothing more into the PDF.
     */
    suspend fun pagesChanged(map: PageMap, fingerprint: Fingerprint, newPages: Int, keepText: Boolean): Result<PageReport> = pdfLock.withLock {
        lock.withLock {
            withContext(Dispatchers.IO) {
                frozen = true
                try {
                    val s = store() ?: return@withContext Result.success(PageReport(0, 0, 0))
                    val d = doc ?: return@withContext Result.success(PageReport(0, 0, 0))
                    val by = prefs.deviceId
                    val all = s.readAnnotations(d.id)
                    val out = PageRemap.annotations(all, map, by)
                    val keep = ArrayList<Annotation>()
                    val fin = LinkedHashMap<String, Annotation>()
                    for (a in out.moved) fin[a.id] = a
                    var current = all.map { fin[it.id] ?: it }
                    val changed = LinkedHashMap<String, Annotation>()
                    var dropped = 0
                    for (g in out.gone) {
                        if (keepText && g.role != "item") {
                            keep.add(g)
                            continue
                        }
                        dropped++
                        for (c in Edits.delete(current, g.id, by)) changed[c.id] = c
                        current = current.map { changed[it.id] ?: it }
                    }
                    for ((id, c) in changed) fin[id] = c
                    val saved = s.pagesChanged(d.copy(fingerprint = fingerprint.value, pages = newPages), name, fin.values.toList(), keep, emptyList(), by)
                    doc = saved.doc
                    Result.success(PageReport(out.moved.count { it.kind == "extract" }, keep.size, dropped))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }
    }

    /** Creates a topic note record right away (its file appears with the first extract). Returns the topic id. */
    suspend fun newTopic(title: String): Result<String> = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                val s = store() ?: return@withContext Result.failure(IllegalStateException("No vault folder is set"))
                val t = s.newTopic(title)
                topics = s.listTopics()
                Result.success(t.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    /** The blocks of this PDF's own note ([topicId] empty) or of a topic note, in the order of the file. */
    suspend fun readNoteView(topicId: String): NoteView = lock.withLock {
        withContext(Dispatchers.IO) {
            val own = "This PDF's note"
            try {
                val s = store() ?: return@withContext NoteView(if (topicId.isEmpty()) own else topicTitle(topicId) ?: "Topic", null, emptyList())
                val d = doc
                val title = if (topicId.isEmpty()) noteTitle ?: own else topicTitle(topicId) ?: "Topic"
                val path = if (topicId.isEmpty()) d?.note?.takeIf { it.isNotEmpty() } else s.readTopic(topicId)?.file?.takeIf { it.isNotEmpty() }
                val titles = HashMap<String, String>()
                val blocks = s.readNoteBlocks(d, topicId).map { b ->
                    val mine = b.docId.isEmpty() || b.docId == d?.id
                    val source = if (mine) "" else titles.getOrPut(b.docId) { s.docTitle(b.docId).ifBlank { "Another PDF" } }
                    NoteBlock(b.id, b.text, source, mine, b.page, b.edited)
                }
                NoteView(title, path, blocks)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                NoteView(if (topicId.isEmpty()) own else topicTitle(topicId) ?: "Topic", null, emptyList())
            }
        }
    }

    /** Changes when the note file changes (also when Obsidian edits it); 0 while there is no file. Cheap enough to poll. */
    suspend fun noteStamp(topicId: String): Long = withContext(Dispatchers.IO) {
        try {
            store()?.noteStamp(doc, topicId) ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    /** Puts the blocks of a note in the order of [ids] (every block of the note, from every PDF) and records that order in the vault. */
    suspend fun arrange(topicId: String, ids: List<String>): Result<String> = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                val s = store() ?: return@withContext Result.failure(IllegalStateException("No vault folder is set"))
                if (topicId.isEmpty()) {
                    val d = doc ?: return@withContext Result.failure(IllegalStateException("Nothing was extracted from this PDF yet"))
                    doc = s.reorder(d, "", ids)
                } else {
                    s.reorderTopic(topicId, ids)
                }
                Result.success("Done")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    /** Title of a topic note, for lists of extracts. */
    fun topicTitle(id: String): String? = topics.firstOrNull { it.id == id }?.title

    /** Deletes one extract (a list takes its items along; an item leaves its list). The note block goes too (an edit of it is kept in the vault history). */
    suspend fun delete(id: String): Result<String> = change { all, by -> Edits.delete(all, id, by) }

    /**
     * Deletes a row of a note view ([topicId] empty = this PDF's note): also a text of another PDF, an edited block, or one
     * whose record is already gone. Marks of another PDF leave its file the next time it is opened here.
     */
    suspend fun deleteBlock(topicId: String, blockId: String): Result<String> = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                val s = store() ?: return@withContext Result.failure(IllegalStateException("No vault folder is set"))
                val saved = s.deleteBlock(doc, topicId, blockId, prefs.deviceId)
                if (saved != null && saved.doc.id == doc?.id) doc = saved.doc
                doc?.let { publish(s.readAnnotations(it.id), it) }
                Result.success("Deleted")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    /** How many records a row of a note shows besides its own (marks inside an extract or sharing its text). */
    fun marksShownIn(blockId: String): Int {
        val all = extracts + lists
        val own = lists.firstOrNull { it.id == blockId }?.items?.map { it.ref }.orEmpty().toSet()
        return Edits.shownIn(all, blockId).count { it != blockId && it !in own }
    }

    /** Gives a list / line / flow a new title. */
    suspend fun rename(listId: String, title: String): Result<String> = change { all, by -> Edits.rename(all, listId, title, by) }

    /** Moves one text of a list / line / flow up (-1) or down (+1). */
    suspend fun move(listId: String, ref: String, delta: Int): Result<String> = change { all, by -> Edits.move(all, listId, ref, delta, by) }

    /** Path (relative to the vault) of this PDF's own note, or null until it is written. */
    val notePath: String? get() = doc?.note?.takeIf { it.isNotEmpty() }

    /** Path (relative to the vault) of the note an extract goes to, or null while that note has not been written. */
    fun notePathOf(a: Annotation): String? =
        if (a.topic.isEmpty()) notePath
        else topics.firstOrNull { it.id == a.topic }?.file?.takeIf { it.isNotEmpty() }

    /** Deletes every extract and list of this PDF. */
    suspend fun clear(): Result<String> = change { all, by -> Edits.deleteAll(all, by) }

    /**
     * Changes the colour, strength (percent) and / or type of a mark; it is painted anew and written into the PDF again.
     * A mark of a new type is in the note unless that type is kept out of notes (strikethrough, until the Settings switch).
     */
    suspend fun style(id: String, color: String? = null, opacity: Int? = null, type: String? = null): Result<String> =
        change { all, by ->
            val imported = all.firstOrNull { it.id == id }?.src?.isNotEmpty() == true
            Edits.style(
                all, id, by, color = color, opacity = opacity, type = type,
                inNote = type?.let {
                    if (imported) External.inNote(it, prefs.importToNotes, prefs.strikeInNotes, doc?.noNotes != true)
                    else doc?.noNotes != true && (Marks.inNoteByDefault(it) || prefs.strikeInNotes)
                },
            )
        }

    /** Moves the ends of a mark (its handles were dragged on the page): [sel] is the new extent. */
    suspend fun resize(id: String, sel: SelectionData): Result<String> =
        change { all, by ->
            Edits.resize(all, id, by, anchor = sel.anchor())
        }

    /** Changes the comment, and the role of a plain extract or the nesting level of a list item. Null keeps a field. */
    suspend fun edit(id: String, role: String? = null, note: String? = null, level: Int? = null): Result<String> =
        change { all, by -> Edits.edit(all, id, by, role = role, note = note, level = level) }

    private suspend fun change(plan: (List<Annotation>, String) -> List<Annotation>): Result<String> = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                val s = store() ?: return@withContext Result.failure(IllegalStateException("No vault folder is set"))
                val d = doc ?: return@withContext Result.failure(IllegalStateException("Nothing was extracted from this PDF yet"))
                val changed = plan(s.readAnnotations(d.id), prefs.deviceId)
                if (changed.isEmpty()) return@withContext Result.success("Nothing to change")
                val saved = s.save(d, name, changed)
                doc = saved.doc
                publish(saved.all.ifEmpty { s.readAnnotations(saved.doc.id) }, saved.doc)
                val msg = when {
                    saved.outcomes.values.any { it == Outcome.CONFLICT } -> "Done (a part of the note you edited was left as it is)"
                    saved.keptEdits.isNotEmpty() -> "Done (your edits to it are kept in the vault history)"
                    else -> "Done"
                }
                Result.success(msg)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    /** Switches notes on or off for this PDF (kept in the vault record, so it follows the vault). */
    suspend fun setEnabled(on: Boolean): Result<Unit> = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                val s = store() ?: return@withContext Result.failure(IllegalStateException("Choose a vault folder first"))
                val updated = ensureDoc(s).copy(noNotes = !on)
                s.writeDoc(updated)
                doc = updated
                publish(s.readAnnotations(updated.id), updated)
                Result.success(Unit)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }
}
