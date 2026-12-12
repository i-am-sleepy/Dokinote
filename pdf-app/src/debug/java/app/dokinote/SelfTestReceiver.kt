package app.dokinote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.dokinote.annot.OutlineOps
import app.dokinote.annot.Place
import app.dokinote.data.OutlineWrite
import app.dokinote.engine.OutlineReader
import app.dokinote.engine.PdfMarks
import app.dokinote.engine.PdfOutline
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
