package app.dokinote.engine

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.artifex.mupdf.fitz.Cookie
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import com.artifex.mupdf.fitz.Context as MuContext

/**
 * Pool of render threads. Each thread owns its own MuPDF Document (documents are not thread-safe) and sets the
 * anti-alias level on its own thread (it is per-thread in MuPDF). Submitting a batch replaces the pending queue and
 * aborts running jobs that are no longer wanted, so fast scrolling never renders stale tiles.
 */
class TileRenderer(
    private val path: String,
    private val password: String?,
    workerCount: Int,
) {
    /** Called on the main thread. */
    interface Listener {
        fun onTile(key: TileKey, bitmap: Bitmap)
        fun onTileFailed(key: TileKey)
    }

    @Volatile var listener: Listener? = null
    @Volatile var aaLevel: Int = 4

    private class Running(val cookie: Cookie) { @Volatile var aborted = false }

    private val lock = java.lang.Object()
    private var pending = ArrayList<RenderJob>()
    private val running = HashMap<TileKey, Running>()
    private val delivering = HashSet<TileKey>() // finished, not yet received on the main thread
    @Volatile private var alive = true
    private val main = Handler(Looper.getMainLooper())

    /**
     * Originals of imported marks (signatures by 0-based page): not drawn, the viewer paints the marks. A change reaches the pages
     * the workers already hold at their next tile.
     */
    @Volatile private var hiddenByPage: Map<Int, Set<String>> = emptyMap()
    @Volatile private var hiddenGen = 0

    fun hide(byPage: Map<Int, Set<String>>) {
        hiddenByPage = byPage
        hiddenGen++
    }

    init {
        repeat(workerCount) { i ->
            Thread({ workerLoop() }, "tile-$i").apply {
                priority = Thread.NORM_PRIORITY - 1
                isDaemon = true
                start()
            }
        }
    }

    /** Replaces all pending work with [batch] (everything the view still wants). */
    fun submit(batch: List<RenderJob>) {
        synchronized(lock) {
            if (!alive) return
            val keys = HashSet<TileKey>(batch.size * 2)
            for (j in batch) keys.add(j.key)
            for ((k, r) in running) if (k !in keys) { r.aborted = true; r.cookie.abort() }
            val next = ArrayList<RenderJob>(batch.size)
            for (j in batch) {
                val r = running[j.key]
                if ((r == null || r.aborted) && j.key !in delivering) next.add(j)
            }
            next.sortBy { it.priority }
            pending = next
            lock.notifyAll()
        }
    }

    fun close() {
        synchronized(lock) {
            alive = false
            for (r in running.values) { r.aborted = true; r.cookie.abort() }
            pending.clear()
            lock.notifyAll()
        }
        listener = null
    }

    /** Blocks until there is work; null when closed. */
    private fun take(): Pair<RenderJob, Running>? {
        synchronized(lock) {
            while (alive && pending.isEmpty()) lock.wait()
            if (!alive) return null
            val j = pending.removeAt(0)
            val r = Running(Cookie())
            running[j.key] = r
            return Pair(j, r)
        }
    }

    private fun workerLoop() {
        val pages = LinkedHashMap<Int, Page>()
        val pageGen = HashMap<Int, Int>()
        var doc: Document? = null
        try {
            val d = Document.openDocument(path)
            doc = d
            if (d.needsPassword() && !d.authenticatePassword(password ?: "")) return
            if (d.isReflowable()) d.layout(ReflowLayout.W, ReflowLayout.H, ReflowLayout.EM)
            var curAa = -1
            while (true) {
                val (j, r) = take() ?: break
                if (aaLevel != curAa) {
                    curAa = aaLevel
                    MuContext.setAntiAliasLevel(curAa)
                }
                var bmp: Bitmap? = null
                try {
                    var page = pages.remove(j.key.page)
                    val gen = hiddenGen
                    if (page != null && pageGen[j.key.page] != gen) {
                        PdfMarks.hideOurs(page, hiddenByPage[j.key.page].orEmpty())
                        pageGen[j.key.page] = gen
                    }
                    if (page == null) {
                        page = d.loadPage(j.key.page)
                        PdfMarks.hideOurs(page, hiddenByPage[j.key.page].orEmpty()) // the viewer paints Dokinote's marks itself
                        pageGen[j.key.page] = gen
                        while (pages.size >= 3) {
                            val eldest = pages.keys.first()
                            try { pages.remove(eldest)?.destroy() } catch (_: Throwable) {}
                        }
                    }
                    pages[j.key.page] = page
                    bmp = renderTile(page, j, r.cookie)
                } catch (t: Throwable) {
                    Log.w(TAG, "tile ${j.key} failed: $t")
                }
                val deliver = synchronized(lock) {
                    if (running[j.key] === r) running.remove(j.key)
                    val ok = alive && !r.aborted
                    if (ok) delivering.add(j.key)
                    ok
                }
                try { r.cookie.destroy() } catch (_: Throwable) {}
                if (deliver) {
                    val out = bmp
                    main.post {
                        synchronized(lock) { delivering.remove(j.key) }
                        if (out != null) listener?.onTile(j.key, out) else listener?.onTileFailed(j.key)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "worker died: $t")
        } finally {
            for (p in pages.values) try { p.destroy() } catch (_: Throwable) {}
            try { doc?.destroy() } catch (_: Throwable) {}
        }
    }

    private fun renderTile(page: Page, j: RenderJob, cookie: Cookie): Bitmap {
        val b = page.getBounds()
        val sx = j.key.width / (b.x1 - b.x0)
        val sy = j.key.height / (b.y1 - b.y0)
        val ctm = Matrix(sx, 0f, 0f, sy, -b.x0 * sx, -b.y0 * sy)
        val bmp = Bitmap.createBitmap(j.w, j.h, Bitmap.Config.ARGB_8888)
        val dev = AndroidDrawDevice(bmp, j.x, j.y) // clears the bitmap to white
        try {
            page.run(dev, ctm, cookie)
            dev.close()
        } finally {
            dev.destroy()
        }
        return bmp
    }

    private companion object { const val TAG = "TileRenderer" }
}
