package app.dokinote.engine

import android.graphics.Bitmap
import android.graphics.Color
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import com.artifex.mupdf.fitz.Context as MuContext

/**
 * Small page pictures for the page grid. Two worker threads, each with its own MuPDF `Document` per file (MuPDF objects
 * are not thread-safe), a size-limited cache of bitmaps. Asking for a picture from a coroutine that is cancelled before
 * its turn costs nothing, so fast scrolling does not queue up work. Marks written into the PDF show in the pictures.
 */
class PageThumbs(private val password: String? = null) {
    private class Worker {
        val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "page-thumbs").apply { isDaemon = true } }
        val dispatcher = pool.asCoroutineDispatcher()
        val docs = HashMap<String, Document>() // this worker's thread only
    }

    private val workers = listOf(Worker(), Worker())
    @Volatile private var closed = false

    private val cache = LinkedHashMap<String, Bitmap>(64, 0.75f, true)
    private var bytes = 0L

    private fun cached(key: String): Bitmap? = synchronized(cache) { cache[key] }

    private fun keep(key: String, bmp: Bitmap) = synchronized(cache) {
        cache.put(key, bmp)?.let { bytes -= it.allocationByteCount }
        bytes += bmp.allocationByteCount
        val it = cache.entries.iterator()
        while (bytes > LIMIT && it.hasNext()) {
            val e = it.next()
            if (e.value === bmp) continue
            bytes -= e.value.allocationByteCount
            it.remove()
        }
    }

    private fun docOf(w: Worker, file: File): Document {
        val path = file.absolutePath
        w.docs[path]?.let { return it }
        val d = Document.openDocument(path)
        if (d.needsPassword() && !d.authenticatePassword(password ?: "")) {
            d.destroy()
            throw PasswordRequired()
        }
        if (d.isReflowable()) d.layout(ReflowLayout.W, ReflowLayout.H, ReflowLayout.EM)
        w.docs[path] = d
        return d
    }

    /**
     * Page [page] (0-based) of [file], [width] px wide (its height follows the page); null when it cannot be drawn. Files that
     * changed (size or time) are drawn again.
     */
    suspend fun page(file: File, page: Int, width: Int): Bitmap? {
        if (closed) return null
        val key = "${file.absolutePath}|${file.lastModified()}|${file.length()}|$page|$width"
        cached(key)?.let { return it }
        val w = workers[Math.floorMod(page, workers.size)]
        val bmp = withContext(w.dispatcher) {
            if (closed) return@withContext null
            cached(key)?.let { return@withContext it }
            try {
                val d = docOf(w, file)
                if (page !in 0 until d.countPages()) return@withContext null
                val p = d.loadPage(page)
                try {
                    val b = p.getBounds()
                    val s = width / (b.x1 - b.x0)
                    val h = ((b.y1 - b.y0) * s).roundToInt().coerceIn(1, 3 * width)
                    val out = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
                    out.eraseColor(Color.WHITE)
                    val dev = AndroidDrawDevice(out, 0, 0)
                    try {
                        p.run(dev, Matrix(s, 0f, 0f, s, -b.x0 * s, -b.y0 * s), null)
                        dev.close()
                    } finally {
                        dev.destroy()
                    }
                    out
                } finally {
                    p.destroy()
                }
            } catch (_: Throwable) {
                null
            }
        }
        if (bmp != null) keep(key, bmp)
        return bmp
    }

    /** A picture file (for a page made from it), at most [width] px wide, upright; null when it cannot be read. */
    suspend fun picture(file: File, width: Int): Bitmap? {
        if (closed) return null
        val key = "pic|${file.absolutePath}|${file.lastModified()}|$width"
        cached(key)?.let { return it }
        val bmp = withContext(workers[0].dispatcher) {
            try {
                Pictures.decode(file, width)
            } catch (_: Throwable) {
                null
            }
        }
        if (bmp != null) keep(key, bmp)
        return bmp
    }

    /** The number of pages of [file]; 0 when it cannot be read, -1 when it needs a password. */
    suspend fun count(file: File): Int {
        if (closed) return 0
        val w = workers[0]
        return withContext(w.dispatcher) {
            try {
                docOf(w, file).countPages()
            } catch (_: PasswordRequired) {
                -1
            } catch (_: Throwable) {
                0
            }
        }
    }

    /** Frees the documents on their threads. Idempotent. */
    fun close() {
        if (closed) return
        closed = true
        for (w in workers) {
            w.pool.execute {
                for (d in w.docs.values) try { d.destroy() } catch (_: Throwable) {}
                w.docs.clear()
                try { MuContext.emptyStore() } catch (_: Throwable) {}
            }
            w.pool.shutdown()
        }
        synchronized(cache) { cache.clear(); bytes = 0 }
    }

    private companion object { const val LIMIT = 24L * 1024 * 1024 }
}
