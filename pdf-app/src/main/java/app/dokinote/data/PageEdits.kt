package app.dokinote.data

import app.dokinote.AppViewModel
import app.dokinote.ViewerModel
import app.dokinote.annot.Annotation
import app.dokinote.annot.PageMap
import app.dokinote.annot.PagePlan
import app.dokinote.annot.PageRanges
import app.dokinote.annot.PageRemap
import app.dokinote.engine.DocSession
import app.dokinote.engine.PdfMarks
import app.dokinote.engine.PdfPages
import app.dokinote.vault.Fingerprint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Page tools, app side: runs a page edit against the open PDF and keeps everything that points at pages in step (extracts and
 * marks in the vault, bookmarks, the reading position), then opens the changed file again. The PDF work itself is
 * `PdfPages`; what a plan does to page numbers is `PageRemap` (both tested apart from the UI).
 */
object PageEdits {
    /** A page edit must not stop halfway because a screen closed, so it runs outside any screen. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Why the pages of this document cannot be changed right now; null when they can. */
    fun whyNot(model: ViewerModel, isPdf: Boolean): String? {
        val path = model.ref.path
        return when {
            path == null -> "This PDF was opened from another app, so its pages cannot be changed. Open it from a folder to edit them."
            !isPdf -> "Only the pages of a PDF can be changed."
            !File(path).canWrite() -> "This PDF is read-only, so its pages cannot be changed."
            model.outlineSaving -> "The contents are being saved. Try again in a moment."
            else -> null
        }
    }

    /** How many live extracts and marks have a page among [removed] (0-based): what deleting those pages touches in the notes. */
    fun affected(live: List<Annotation>, removed: Set<Int>): Int {
        if (removed.isEmpty()) return 0
        return live.count { a -> a.anchor?.spans?.any { (it.page - 1) in removed } == true }
    }

    /**
     * Applies [plan] to the open PDF on a background thread and reports on the main thread: [done] gets null when all went well
     * (the document has then been opened again), else a sentence for the user. [keepText] says what happens to extracts on
     * deleted pages (true: their text stays in the notes).
     */
    fun start(
        vm: AppViewModel, model: ViewerModel, session: DocSession, notes: DocNotes,
        plan: PagePlan, keepText: Boolean, page: Int, done: (String?) -> Unit,
    ) {
        scope.launch {
            val message = try {
                run(vm, model, session, notes, plan, keepText, page)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Could not change the pages: ${e.message ?: e.javaClass.simpleName}"
            }
            done(message)
        }
    }

    private suspend fun run(
        vm: AppViewModel, model: ViewerModel, session: DocSession, notes: DocNotes,
        plan: PagePlan, keepText: Boolean, page: Int,
    ): String? {
        val path = model.ref.path ?: return "This PDF has no file to change."
        val file = File(path)
        val n = session.pageCount
        if (plan.isUntouched(n)) return null
        val map = plan.map(n)
        // Marks still waiting to be written go in first, so they stand on the pages they were made on.
        try { notes.syncPdf() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        when (val r = withContext(Dispatchers.IO) { PdfPages.apply(file, plan) }) {
            is PdfMarks.Result.Done -> Unit
            is PdfMarks.Result.Skipped -> return r.why
            is PdfMarks.Result.Failed -> return "The pages were not changed: ${r.why}"
        }
        // From here the file is changed: whatever goes wrong below, the reader must open the new file.
        notes.freeze()
        var problem: String? = null
        try {
            val (a, b) = withContext(Dispatchers.IO) { DocSession.fingerprintTexts(file, null) }
            notes.pagesChanged(map, Fingerprint.of(plan.size, a, b), plan.size, keepText).getOrThrow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = "The pages were changed, but the notes could not be updated: ${e.message ?: e.javaClass.simpleName}"
        }
        val key = model.ref.key
        vm.bookmarks.set(key, PageRemap.bookmarks(vm.bookmarks.list(key), map))
        vm.reload(model, map.nearest(page))
        return problem
    }

    /** A free name for the PDF made from pages of [src]: "Name (pages 3-9).pdf" next to it. */
    fun extractTarget(src: File, pages: List<Int>): File {
        val label = PageRanges.format(pages).let { if (it.length > 40) it.take(37).trimEnd(',', ' ', '-') + "..." else it }
        val stem = "${src.nameWithoutExtension} (page${if (pages.size == 1) "" else "s"} $label)".replace(Regex("[\\\\/:*?\"<>|]"), "_")
        var out = File(src.absoluteFile.parentFile, "$stem.pdf")
        var i = 2
        while (out.exists()) out = File(src.absoluteFile.parentFile, "$stem ($i).pdf").also { i++ }
        return out
    }

    /** Makes a PDF of [pages] (0-based) of [src] next to it. Returns the new file, or a sentence for the user. */
    suspend fun extract(src: File, pages: List<Int>): Pair<File?, String?> {
        val out = extractTarget(src, pages)
        return when (val r = withContext(Dispatchers.IO) { PdfPages.extract(src, pages, out) }) {
            is PdfMarks.Result.Done -> out to null
            is PdfMarks.Result.Skipped -> null to r.why
            is PdfMarks.Result.Failed -> null to "Could not make the PDF: ${r.why}"
        }
    }
}
