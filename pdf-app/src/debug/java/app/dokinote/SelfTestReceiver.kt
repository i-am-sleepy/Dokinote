package app.dokinote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.dokinote.engine.PdfMarks
import java.io.File
import kotlin.concurrent.thread

/**
 * Debug builds only, driven by the emulator smoke test (pdf-app/smoke/run.sh):
 *   adb shell am broadcast -n app.dokinote.pdf/app.dokinote.SelfTestReceiver --es path <file> --es step <add|remove>
 * Works only on files under Download/dokinote-selftest/. The result goes to logcat as "DK-SELFTEST ..." and the smoke
 * script then checks the PDF with PyMuPDF, an independent reader.
 */
class SelfTestReceiver : BroadcastReceiver() {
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
