package app.dokinote.data

import android.graphics.Bitmap
import app.dokinote.engine.DocSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

/** One extracted passage on the shown page: [block] is the id of the note block it sits in (a list for list items). */
class LiveMark(val id: String, val block: String, val note: String, val role: String, val quads: FloatArray)

/** Everything the Obsidian plugin shows. [page] is 0-based; quads are page-normalised, 8 floats per quad. */
class LiveSnap(
    val docId: String?,
    val title: String,
    val pages: Int,
    val page: Int,
    val selText: String?,
    val selQuads: FloatArray?,
    val marks: List<LiveMark>,
    val note: String?,
)

/**
 * "Live to Obsidian": while on, the page being read goes into `<vault>/.dokinote/live/` as `page.jpg` (rewritten only
 * when the page changes) and `state.json` (page, selection, dotted marks; rewritten on every change). The Obsidian
 * plugin polls `state.json` and draws the marks and selection over the picture. Files are written to a temporary name and
 * renamed, and the picture goes first, so the plugin never reads half a file or a state that is ahead of its picture.
 * Format: docs/tracks/PDF_NOTES_PLUGIN.md.
 */
class LiveMirror(private val session: DocSession) {
    private var dir: File? = null
    private var shownPage = -1
    private var imgRev = 0
    private var imgW = 0
    private var imgH = 0
    private var seq = 0L
    private var closed = false

    suspend fun write(vault: File, s: LiveSnap) = withContext(Dispatchers.IO) {
        val d = File(vault, LIVE_DIR).apply { mkdirs() }
        if (dir != d) {
            dir = d
            shownPage = -1
        }
        val bmp = if (s.page != shownPage) session.renderPage(s.page, WIDTH) else null
        // After [stop] nothing more may be written (a write that was already running would bring the page back).
        synchronized(this@LiveMirror) {
            if (closed) {
                bmp?.recycle()
                return@withContext
            }
            writeFiles(d, s, bmp)
        }
    }

    private fun writeFiles(d: File, s: LiveSnap, bmp: Bitmap?) {
        if (bmp != null) {
            val tmp = File(d, "page.jpg.tmp")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            imgW = bmp.width
            imgH = bmp.height
            bmp.recycle()
            replace(tmp, File(d, "page.jpg"))
            imgRev++
            shownPage = s.page
        }
        val o = JSONObject()
        o.put("v", 1)
        o.put("seq", ++seq)
        o.put("at", System.currentTimeMillis())
        o.put("active", true)
        o.put("doc", JSONObject().put("id", s.docId ?: JSONObject.NULL).put("title", s.title).put("pages", s.pages))
        o.put("page", s.page + 1)
        o.put("img", JSONObject().put("file", "page.jpg").put("rev", imgRev).put("w", imgW).put("h", imgH))
        o.put("note", s.note ?: JSONObject.NULL)
        o.put(
            "sel",
            if (s.selText == null || s.selQuads == null) JSONObject.NULL
            else JSONObject().put("text", s.selText.take(600)).put("quads", quads(s.selQuads)),
        )
        val marks = JSONArray()
        for (m in s.marks) {
            marks.put(
                JSONObject().put("id", m.id).put("block", m.block).put("note", m.note).put("role", m.role).put("quads", quads(m.quads)),
            )
        }
        o.put("marks", marks)
        val tmp = File(d, "state.json.tmp")
        tmp.writeText(o.toString())
        replace(tmp, File(d, "state.json"))
    }

    /** Tells the plugin that nothing is shown any more and removes the picture of the page. */
    @Synchronized
    fun stop(vault: File) {
        closed = true
        try {
            val d = File(vault, LIVE_DIR)
            if (!d.isDirectory) return
            val tmp = File(d, "state.json.tmp")
            tmp.writeText(JSONObject().put("v", 1).put("seq", ++seq).put("at", System.currentTimeMillis()).put("active", false).toString())
            replace(tmp, File(d, "state.json"))
            File(d, "page.jpg").delete()
        } catch (_: Exception) {
        }
        shownPage = -1
    }

    private fun replace(tmp: File, dest: File) {
        if (!tmp.renameTo(dest)) {
            dest.delete()
            tmp.renameTo(dest)
        }
    }

    private fun quads(q: FloatArray): JSONArray {
        val out = JSONArray()
        var i = 0
        while (i + 7 < q.size) {
            val one = JSONArray()
            for (k in 0 until 8) one.put((q[i + k] * 10000).roundToInt() / 10000.0)
            out.put(one)
            i += 8
        }
        return out
    }

    companion object {
        const val LIVE_DIR = ".dokinote/live"
        private const val WIDTH = 1000
    }
}
