package app.dokinote.data

import app.dokinote.AppViewModel
import app.dokinote.ViewerModel
import app.dokinote.annot.Annotation
import app.dokinote.annot.ExtractName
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

    /** The file the reader has open: the PDF itself, or the cached working copy of one that came from another app. */
    fun openFile(model: ViewerModel): File? = (model.stored?.path ?: model.ref.path)?.let { File(it) }

    /**
     * Why the pages of this document cannot be changed right now; null when they can. A PDF that came from another app is
     * only a copy in the cache: its edited version is saved as a new file in the Dokinote folder, so that folder must be usable.
     */
    fun whyNot(vm: AppViewModel, model: ViewerModel, isPdf: Boolean): String? {
        val file = openFile(model)
        val cached = file != null && vm.isCacheCopy(file)
        return when {
            file == null -> "This PDF has no file to change."
            !isPdf -> "Only the pages of a PDF can be changed."
            cached && Storage.prepareAppFolder().first == null -> Storage.prepareAppFolder().second
            !cached && !file.canWrite() -> "This PDF is read-only, so its pages cannot be changed."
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
        val open = openFile(model) ?: return "This PDF has no file to change."
        val n = session.pageCount
        if (plan.isUntouched(n)) return null
        val map = plan.map(n)
        // Marks still waiting to be written go in first, so they stand on the pages they were made on.
        try { notes.syncPdf() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        // A PDF that came from another app is only a copy in the cache. The edited PDF becomes a file of its own in the
        // Dokinote folder (the cache is cleared now and then, and the other app's file is not ours to change).
        var file = open
        var copy: File? = null
        if (vm.isCacheCopy(open)) {
            val (dir, why) = Storage.prepareAppFolder()
            if (dir == null) return why
            copy = withContext(Dispatchers.IO) { copyInto(dir, open, model.ref.name) } ?: return "Could not save a copy in the Dokinote folder."
            file = copy
        }
        when (val r = withContext(Dispatchers.IO) { PdfPages.apply(file, plan) }) {
            is PdfMarks.Result.Done -> Unit
            is PdfMarks.Result.Skipped -> { copy?.delete(); return r.why }
            is PdfMarks.Result.Failed -> { copy?.delete(); return "The pages were not changed: ${r.why}" }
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
        val bookmarks = PageRemap.bookmarks(vm.bookmarks.list(key), map)
        if (copy != null) {
            val next = DocRef(copy.name, path = copy.absolutePath)
            vm.bookmarks.rekey(key, next.key)
            vm.bookmarks.set(next.key, bookmarks)
            model.stored?.let { vm.recents.remove(it.key) }
            model.ref = next
            vm.index.add(copy)
        } else {
            vm.bookmarks.set(key, bookmarks)
        }
        clearImports(vm.appContext)
        vm.reload(model, map.nearest(page))
        val saved = copy?.let { "Saved as Dokinote/${it.name}: this PDF came from another app, so the original was left as it is." }
        return listOfNotNull(problem, saved).joinToString(" ").ifEmpty { null }
    }

    /** A copy of [src] in [dir] under a free name made from [docName]; null when it cannot be written. */
    private fun copyInto(dir: File, src: File, docName: String): File? = try {
        val target = File(dir, ExtractName.free(ExtractName.baseName(docName)) { File(dir, it).exists() })
        val tmp = File(dir, "." + target.nameWithoutExtension + ".dokinote-copy.tmp")
        src.copyTo(tmp, overwrite = true)
        if (tmp.renameTo(target)) target else { tmp.delete(); null }
    } catch (_: Exception) {
        null
    }

    /** Pictures and PDFs picked to be added as pages are copied into the cache for the edit; they are not kept afterwards. */
    fun clearImports(ctx: android.content.Context) {
        try { File(ctx.cacheDir, "page-imports").deleteRecursively() } catch (_: Exception) {}
    }

    /**
     * Makes a PDF of [pages] (0-based) of [src] in the Dokinote folder (`/storage/emulated/0/Dokinote`), named after
     * [docName]. Returns the new file, or a sentence for the user.
     */
    suspend fun extract(vm: AppViewModel, src: File, docName: String, pages: List<Int>): Pair<File?, String?> {
        val (dir, why) = Storage.prepareAppFolder()
        if (dir == null) return null to why
        val out = File(dir, ExtractName.free(ExtractName.stem(docName, pages)) { File(dir, it).exists() })
        return when (val r = withContext(Dispatchers.IO) { PdfPages.extract(src, pages, out) }) {
            is PdfMarks.Result.Done -> {
                vm.index.add(out)
                out to null
            }
            is PdfMarks.Result.Skipped -> null to r.why
            is PdfMarks.Result.Failed -> null to "Could not make the PDF: ${r.why}"
        }
    }
}
