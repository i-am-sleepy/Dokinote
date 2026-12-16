package app.dokinote.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.dokinote.annot.PageText
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Link
import com.artifex.mupdf.fitz.LinkDestination
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Outline
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import com.artifex.mupdf.fitz.Context as MuContext

class PasswordRequired : Exception("Password required")

/**
 * [y] is the target position inside the page, 0 (top) .. 1. [page] is -1 when it cannot be resolved. [num] is the entry's
 * object number in a PDF file (0 when unknown); it lets an edited outline reuse the entry's destination.
 */
data class OutlineItem(val title: String, val page: Int, val y: Float, val level: Int, val num: Int = 0)

/** Link area in page-normalised coordinates (0..1, origin top-left). Either [uri] (external) or [page] is set. */
class PageLink(
    val left: Float, val top: Float, val right: Float, val bottom: Float,
    val uri: String?, val page: Int, val y: Float,
) {
    fun contains(u: Float, v: Float) = u in left..right && v in top..bottom
}

/** One search match. [quads] holds 8 page-normalised floats per quad: ul, ur, ll, lr (x,y each). */
class SearchHit(val page: Int, val quads: FloatArray)

data class DocInfo(val title: String?, val author: String?, val format: String?)

/**
 * An open document: page geometry, the tile render pool, and a single "query" thread (its own MuPDF Document)
 * for outline, links, search and metadata. All public members are safe to call from the main thread.
 */
class DocSession private constructor(
    val file: File,
    private val password: String?,
    val pageCount: Int,
    private val reflowable: Boolean,
) {
    /** Page sizes in points; 0 until known (filled in the background). */
    val pageWidths = FloatArray(pageCount)
    val pageHeights = FloatArray(pageCount)

    /** Called on the main thread when more page sizes became known. */
    @Volatile var onSizesChanged: (() -> Unit)? = null

    /** Called on the main thread when the originals of imported marks were hidden: pictures drawn before this are out of date. */
    @Volatile var onMarksHidden: (() -> Unit)? = null

    /** Signatures (see [ForeignMarks.sigOf]) of the other apps' annotations that Dokinote paints as its own marks, by 0-based page. */
    @Volatile private var hiddenOriginals: Map<Int, Set<String>> = emptyMap()

    /** Stops drawing the originals of imported marks (this session only; the file is not changed). Safe from any thread. */
    fun hideOriginals(byPage: Map<Int, Set<String>>) {
        if (byPage == hiddenOriginals) return
        hiddenOriginals = byPage
        renderer.hide(byPage)
        if (!closed) main.post { onMarksHidden?.invoke() }
    }

    @Volatile private var closed = false
    private val main = Handler(Looper.getMainLooper())

    val renderer = TileRenderer(
        file.absolutePath, password,
        (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4),
    )

    /** Small page pictures for the page grid; made when first used, freed with the session. */
    private var thumbsInstance: PageThumbs? = null
    val thumbs: PageThumbs
        get() = synchronized(this) {
            thumbsInstance ?: PageThumbs(password).also {
                thumbsInstance = it
                if (closed) it.close()
            }
        }

    private val queryThread = Executors.newSingleThreadExecutor { r -> Thread(r, "doc-query").apply { isDaemon = true } }
    private val queryDispatcher = queryThread.asCoroutineDispatcher()
    private var queryDoc: Document? = null // query thread only

    private fun openLocal(): Document {
        val d = Document.openDocument(file.absolutePath)
        if (d.needsPassword() && !d.authenticatePassword(password ?: "")) {
            d.destroy()
            throw PasswordRequired()
        }
        if (d.isReflowable()) d.layout(ReflowLayout.W, ReflowLayout.H, ReflowLayout.EM)
        return d
    }

    private suspend fun <T> query(block: (Document) -> T): T = withContext(queryDispatcher) {
        if (closed) throw CancellationException("Document closed")
        block(queryDoc ?: openLocal().also { queryDoc = it })
    }

    private fun startMetrics() {
        if (reflowable) {
            pageWidths.fill(ReflowLayout.W)
            pageHeights.fill(ReflowLayout.H)
            return
        }
        Thread({
            var d: Document? = null
            try {
                val doc = openLocal()
                d = doc
                var lastPost = SystemClock.uptimeMillis()
                for (i in 1 until pageCount) {
                    if (closed) break
                    try {
                        val p = doc.loadPage(i)
                        val b = p.getBounds()
                        pageWidths[i] = b.x1 - b.x0
                        pageHeights[i] = b.y1 - b.y0
                        p.destroy()
                    } catch (_: Throwable) {
                        // A damaged page keeps size 0; the viewer falls back to the first page's shape.
                    }
                    val now = SystemClock.uptimeMillis()
                    if (now - lastPost > 250) {
                        lastPost = now
                        main.post { onSizesChanged?.invoke() }
                    }
                }
                main.post { onSizesChanged?.invoke() }
            } catch (_: Throwable) {
            } finally {
                try { d?.destroy() } catch (_: Throwable) {}
            }
        }, "page-sizes").apply { isDaemon = true; start() }
    }

    private class Target(val page: Int, val y: Float)

    private fun resolve(d: Document, uri: String?): Target {
        if (uri.isNullOrEmpty()) return Target(-1, 0f)
        return try {
            val dest = d.resolveLinkDestination(uri)
            val page = d.pageNumberFromLocation(dest)
            if (page !in 0 until pageCount) return Target(-1, 0f)
            val hasTop = dest.type == LinkDestination.LINK_DEST_XYZ ||
                dest.type == LinkDestination.LINK_DEST_FIT_H || dest.type == LinkDestination.LINK_DEST_FIT_BH
            var y = 0f
            if (hasTop && !dest.y.isNaN()) {
                val p = d.loadPage(page)
                val b = p.getBounds()
                p.destroy()
                y = ((dest.y - b.y0) / (b.y1 - b.y0)).coerceIn(0f, 1f)
            }
            Target(page, y)
        } catch (_: Throwable) {
            Target(-1, 0f)
        }
    }

    suspend fun outline(): List<OutlineItem> = query { d -> OutlineReader.read(d) }

    suspend fun links(page: Int): List<PageLink> = query { d ->
        val p = d.loadPage(page)
        try {
            val b = p.getBounds()
            val w = b.x1 - b.x0
            val h = b.y1 - b.y0
            val raw: Array<Link>? = p.getLinks()
            raw?.mapNotNull { l ->
                val uri: String = l.getURI() ?: return@mapNotNull null
                if (uri.isEmpty()) return@mapNotNull null
                val r = l.getBounds()
                val external = Link.isExternal(uri)
                val t = if (external) null else resolve(d, uri)
                PageLink(
                    (r.x0 - b.x0) / w, (r.y0 - b.y0) / h, (r.x1 - b.x0) / w, (r.y1 - b.y0) / h,
                    if (external) uri else null, t?.page ?: -1, t?.y ?: 0f,
                )
            } ?: emptyList()
        } finally {
            p.destroy()
        }
    }

    /** Case-insensitive search of one page. Callers loop over pages so they can cancel between them. */
    suspend fun searchPage(page: Int, needle: String): List<SearchHit> = query { d ->
        val p = d.loadPage(page)
        try {
            val b = p.getBounds()
            val w = b.x1 - b.x0
            val h = b.y1 - b.y0
            val found = p.search(needle)
            found?.map { quads ->
                val out = FloatArray(quads.size * 8)
                quads.forEachIndexed { i, q ->
                    val k = i * 8
                    out[k] = (q.ul_x - b.x0) / w; out[k + 1] = (q.ul_y - b.y0) / h
                    out[k + 2] = (q.ur_x - b.x0) / w; out[k + 3] = (q.ur_y - b.y0) / h
                    out[k + 4] = (q.ll_x - b.x0) / w; out[k + 5] = (q.ll_y - b.y0) / h
                    out[k + 6] = (q.lr_x - b.x0) / w; out[k + 7] = (q.lr_y - b.y0) / h
                }
                SearchHit(page, out)
            } ?: emptyList()
        } finally {
            p.destroy()
        }
    }

    private val textCache = object : LinkedHashMap<Int, PageText>(16, 0.75f, true) { // query thread only
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PageText>?) = size > TEXT_CACHE
    }

    /** Text with per-character geometry for selection and extraction (annotation track). Cached. */
    suspend fun pageText(page: Int): PageText = query { d ->
        textCache[page] ?: run {
            val p = d.loadPage(page)
            try { PageTextLoader.load(p, page) } finally { p.destroy() }
        }.also { textCache[page] = it }
    }

    /** Text of the first and of the last page: input for the document fingerprint (annotation track). */
    suspend fun fingerprintTexts(): Pair<String, String> {
        val first = pageText(0).text
        val last = if (pageCount > 1) pageText(pageCount - 1).text else first
        return first to last
    }

    /**
     * One whole page as a white-backed bitmap [width] px wide (0-based [page]); null when out of range. Runs on the query
     * thread, so it never competes with the tile workers. Used by the live mirror for Obsidian.
     */
    suspend fun renderPage(page: Int, width: Int): Bitmap? = query { d ->
        if (page !in 0 until pageCount) return@query null
        val p = d.loadPage(page)
        PdfMarks.hideOurs(p, hiddenOriginals[page].orEmpty())
        try {
            val b = p.getBounds()
            val s = width / (b.x1 - b.x0)
            val h = ((b.y1 - b.y0) * s).roundToInt().coerceIn(1, 4 * width)
            val bmp = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            val dev = AndroidDrawDevice(bmp, 0, 0)
            try {
                p.run(dev, Matrix(s, 0f, 0f, s, -b.x0 * s, -b.y0 * s), null)
                dev.close()
            } finally {
                dev.destroy()
            }
            bmp
        } finally {
            p.destroy()
        }
    }

    suspend fun info(): DocInfo = query { d ->
        fun meta(key: String): String? {
            val v: String? = d.getMetaData(key)
            return v?.takeIf { it.isNotBlank() }
        }
        DocInfo(meta(Document.META_INFO_TITLE), meta(Document.META_INFO_AUTHOR), meta(Document.META_FORMAT))
    }

    /** Idempotent. Frees native memory on the owning threads. */
    fun close() {
        if (closed) return
        closed = true
        onSizesChanged = null
        renderer.close()
        synchronized(this) { thumbsInstance?.close() }
        queryThread.execute {
            try { queryDoc?.destroy() } catch (_: Throwable) {}
            queryDoc = null
            try { MuContext.emptyStore() } catch (_: Throwable) {}
        }
        queryThread.shutdown()
    }

    companion object {
        private const val TEXT_CACHE = 8

        /**
         * The first and last page text of a file, without opening a whole session (the fingerprint of a PDF whose pages were just
         * changed). Blocking.
         */
        fun fingerprintTexts(file: File, password: String?): Pair<String, String> {
            val d = Document.openDocument(file.absolutePath)
            try {
                if (d.needsPassword() && !d.authenticatePassword(password ?: "")) throw PasswordRequired()
                if (d.isReflowable()) d.layout(ReflowLayout.W, ReflowLayout.H, ReflowLayout.EM)
                val n = d.countPages()
                fun text(i: Int): String {
                    val p = d.loadPage(i)
                    try {
                        return PageTextLoader.load(p, i).text
                    } finally {
                        p.destroy()
                    }
                }
                val first = text(0)
                return first to (if (n > 1) text(n - 1) else first)
            } finally {
                d.destroy()
            }
        }

        /** Blocking. Throws [PasswordRequired] when the document needs a (new) password. */
        fun open(file: File, password: String?): DocSession {
            val d = Document.openDocument(file.absolutePath)
            try {
                if (d.needsPassword() && (password == null || !d.authenticatePassword(password))) throw PasswordRequired()
                val reflow = d.isReflowable()
                if (reflow) d.layout(ReflowLayout.W, ReflowLayout.H, ReflowLayout.EM)
                val n = d.countPages()
                require(n > 0) { "The document has no pages" }
                val p = d.loadPage(0)
                val b = p.getBounds()
                p.destroy()
                val s = DocSession(file, password, n, reflow)
                s.pageWidths[0] = b.x1 - b.x0
                s.pageHeights[0] = b.y1 - b.y0
                s.startMetrics()
                return s
            } finally {
                d.destroy()
            }
        }
    }
}
