package app.dokinote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.dokinote.annot.BlankPage
import app.dokinote.annot.OutlineOps
import app.dokinote.annot.PagePlan
import app.dokinote.annot.PageSource
import app.dokinote.annot.PageTemplate
import app.dokinote.annot.Place
import app.dokinote.data.DocNotes
import app.dokinote.data.OutlineWrite
import app.dokinote.data.Prefs
import app.dokinote.engine.DocSession
import app.dokinote.engine.ForeignMarks
import app.dokinote.engine.OutlineReader
import app.dokinote.engine.PdfMarks
import app.dokinote.engine.PdfOutline
import app.dokinote.engine.PdfPages
import java.io.File
import kotlin.concurrent.thread

/**
 * Debug builds only, driven by the emulator smoke test (pdf-app/smoke/run.sh):
 *   adb shell am broadcast -n app.dokinote.pdf/app.dokinote.SelfTestReceiver --es path <file> --es step <add|remove>
 * Works only on files under Download/dokinote-selftest/. The result goes to logcat as "DK-SELFTEST ..." and the smoke
 * script then checks the PDF with PyMuPDF, an independent reader.
 */
class SelfTestReceiver : BroadcastReceiver() {
    /** Reads the file's outline, lets [change] edit it (it gets a function giving the rows as read), writes the result back. */
    private fun editOutline(file: File, change: (rows: () -> List<app.dokinote.annot.OutlineRow>) -> List<app.dokinote.annot.OutlineRow>): PdfMarks.Result {
        val items = try {
            OutlineReader.readFile(file)
        } catch (t: Throwable) {
            emptyList()
        }
        val read = OutlineWrite.rowsOf(items, 1)
        val edited = change { read }
        Log.i("DK-SELFTEST", "outline ${file.name}: ${read.size} entries read, ${edited.size} to write, editable=${OutlineWrite.editable(items)}")
        return PdfOutline.apply(file, OutlineWrite.entriesOf(edited))
    }

    /**
     * Annotations of other apps, through the real data layer (DocNotes with a vault folder next to the PDF): [step] fimport takes
     * them over (the vault gets the records, the PDF stays as it is); fedit then recolours one imported mark and deletes another and
     * writes the PDF (the originals are replaced / taken out). [toNotes] is the Settings switch "Add imported annotations to notes".
     */
    private fun foreignStep(context: Context, file: File, step: String, toNotes: Boolean): PdfMarks.Result {
        val prefs = Prefs(context)
        prefs.vaultPath = File(file.parentFile, "vault").apply { mkdirs() }.absolutePath
        prefs.importExternal = true
        prefs.importToNotes = toNotes
        val session = DocSession.open(file, null)
        try {
            val notes = DocNotes(session, file.name, file.absolutePath, prefs)
            return kotlinx.coroutines.runBlocking {
                notes.refresh()
                val n = notes.importExternal()
                Log.i("DK-SELFTEST", "$step ${file.name}: imported ${n.getOrNull()} failure=${n.exceptionOrNull()} message=${notes.importMessage}")
                if (n.isFailure) return@runBlocking PdfMarks.Result.Failed("import failed: ${n.exceptionOrNull()}")
                if (step == "fedit") {
                    val list = notes.extracts
                    val hl = list.firstOrNull { it.anchor?.quote?.exact == "quick brown fox" }
                    val st = list.firstOrNull { it.mark == "strike" }
                    if (hl == null || st == null) return@runBlocking PdfMarks.Result.Failed("imported marks not found among ${list.size}")
                    val a = notes.style(hl.id, color = "#ff0000")
                    val b = notes.delete(st.id)
                    val w = notes.syncPdf()
                    Log.i("DK-SELFTEST", "fedit: style=${a.isSuccess} delete=${b.isSuccess} sync=${w} note=${notes.pdfNote}")
                    if (a.isFailure || b.isFailure || w.isFailure) return@runBlocking PdfMarks.Result.Failed("edit failed")
                }
                PdfMarks.Result.Done
            }
        } finally {
            session.close()
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val path = intent.getStringExtra("path") ?: return
        val step = intent.getStringExtra("step") ?: return
        if (!path.contains("/Download/dokinote-selftest/")) return
        val pending = goAsync()
        thread {
            try {
                val quad = floatArrayOf(0.12f, 0.20f, 0.52f, 0.20f, 0.12f, 0.22f, 0.52f, 0.22f)
                val two = quad + floatArrayOf(0.12f, 0.24f, 0.40f, 0.24f, 0.12f, 0.26f, 0.40f, 0.26f)
                val r = when (step) {
                    "add" -> PdfMarks.apply(
                        File(path),
                        listOf(
                            PdfMarks.Add("hl-0001", 0, "highlight", two, 0xffd600, 0.4f, "a comment on the highlight"),
                            PdfMarks.Add("ul-0002", 0, "underline", quad, 0x2979ff, 1f, ""),
                            PdfMarks.Add("st-0003", 0, "strike", quad, 0xff1744, 1f, ""),
                            PdfMarks.Add("sq-0004", 1, "squiggly", quad, 0x00e676, 1f, "second page"),
                        ),
                        emptyList(),
                    )
                    "remove" -> PdfMarks.apply(File(path), emptyList(), listOf(PdfMarks.Remove("st-0003", 0)))
                    "rewrite" -> PdfMarks.apply(
                        File(path),
                        listOf(PdfMarks.Add("hl-0001", 0, "highlight", two, 0xffd600, 0.4f, "an edited comment")),
                        emptyList(),
                    )
                    "outline" -> editOutline(File(path)) { rows ->
                        // rename (page kept), delete a subtree, move an entry past a subtree, change a page, add at the end
                        var now = rows()
                        val cells = now.first { it.title == "Cells" }
                        now = OutlineOps.edit(now, cells.key, "Cells and tissues", cells.page)
                        now = OutlineOps.delete(now, setOf(now.first { it.title == "Heart" }.key))
                        now = OutlineOps.swap(now, now.first { it.title == "Intro" }.key, true)
                        now = OutlineOps.edit(now, now.first { it.title == "Pore" }.key, "Pore", 4)
                        OutlineOps.add(now, null, Place.AFTER, 1000L, "Appendix", 2)
                    }
                    "outline2" -> editOutline(File(path)) { rows ->
                        val now = rows()
                        OutlineOps.edit(now, now.first { it.title == "Appendix" }.key, "Appendix A", 2)
                    }
                    // Page tools (PdfPages): the ids of a fresh plan are the page numbers (0-based).
                    "pages1" -> { // delete B, turn D, bring F to the front: the order changes, so the pages are rebuilt in the tree
                        val n = intent.getIntExtra("n", 6)
                        var plan = PagePlan.of(n).delete(setOf(1L))
                        if (n >= 6) plan = plan.rotate(setOf(3L), 1).moveTo(setOf(5L), 0)
                        PdfPages.apply(File(path), plan)
                    }
                    "pages2" -> { // add a lined light-blue A4 page, a picture and a page of another PDF: the order is kept, so the tree is edited in place
                        val dir = File(path).parentFile
                        var plan = PagePlan.of(intent.getIntExtra("n", 5))
                        plan = plan.insert(2, listOf(PageSource.Blank(BlankPage(BlankPage.A4_W, BlankPage.A4_H, PageTemplate.LINED, 0xE3F2FD))))
                        plan = plan.insert(3, listOf(PageSource.FromImage(File(dir, "pic.png").path)))
                        plan = plan.insert(plan.size, listOf(PageSource.FromPdf(File(dir, "other.pdf").path, 1)))
                        PdfPages.apply(File(path), plan)
                    }
                    "pages3" -> PdfPages.apply(File(path), PagePlan.of(intent.getIntExtra("n", 8)).delete(setOf(2L)))
                    "size1" -> { // two heavy picture pages after page 3 (size.pdf: 12 pages): the file grows
                        val pic = PageSource.FromImage(File(File(path).parentFile, "bigpic.png").path)
                        PdfPages.apply(File(path), PagePlan.of(intent.getIntExtra("n", 12)).insert(3, listOf(pic, pic)))
                    }
                    "size2" -> PdfPages.apply(File(path), PagePlan.of(intent.getIntExtra("n", 14)).delete(setOf(3L, 4L))) // ... and goes back
                    "size3" -> PdfPages.apply(File(path), PagePlan.of(intent.getIntExtra("n", 12)).delete(setOf(7L))) // the heavy page that a contents entry and a link point at
                    // Duplicate page (PageSource.Copy): B and a turned D are copied, then the original B is deleted (its copy stays).
                    "dup1" -> PdfPages.apply(File(path), PagePlan.of(intent.getIntExtra("n", 6)).rotate(setOf(3L), 1).duplicate(setOf(1L, 3L)).delete(setOf(1L)))
                    "dup2" -> PdfPages.apply(File(path), PagePlan.of(intent.getIntExtra("n", 12)).duplicate(setOf(7L))) // the heavy page: its copy must not double the file
                    "dup3" -> PdfPages.apply(File(path), PagePlan.of(intent.getIntExtra("n", 13)).delete(setOf(7L))) // ... and the copy keeps the picture when the original goes
                    // Annotations made by other apps: what the scan finds (written next to the PDF), then the real data layer.
                    "fscan" -> {
                        val found = ForeignMarks.scan(File(path))
                        File("$path.found.txt").writeText(
                            found.joinToString("\n") { f ->
                                "p=${f.page} t=${f.type} rgb=${"%06x".format(f.rgb)} op=${"%.2f".format(f.opacity)} q=${f.quads.size / 8} sig=${f.sig} c=${f.comment}"
                            }
                        )
                        PdfMarks.Result.Done
                    }
                    "fimport", "fedit" -> foreignStep(context, File(path), step, intent.getIntExtra("notes", 0) == 1)
                    "extract" -> PdfPages.extract(File(path), listOf(0, 4, 5), File(File(path).parentFile, "extracted.pdf"))
                    else -> PdfMarks.Result.Failed("unknown step $step")
                }
                val text = when (r) {
                    is PdfMarks.Result.Done -> "done"
                    is PdfMarks.Result.Skipped -> "skipped: ${r.why}"
                    is PdfMarks.Result.Failed -> "failed: ${r.why}"
                }
                Log.i("DK-SELFTEST", "$step ${File(path).name} -> $text")
            } catch (t: Throwable) {
                Log.e("DK-SELFTEST", "$step crashed: $t")
            } finally {
                pending.finish()
            }
        }
    }
}
