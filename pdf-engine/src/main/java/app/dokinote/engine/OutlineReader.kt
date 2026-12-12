package app.dokinote.engine

import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.LinkDestination
import com.artifex.mupdf.fitz.Outline
import java.io.File

/** Reads a document's outline (table of contents) as a flat list in reading order, each entry with its level. */
object OutlineReader {
    private const val MAX_LEVEL = 12

    /** Blocking; call from a background thread (or inside a [DocSession] query). */
    fun read(d: Document): List<OutlineItem> {
        val count = d.countPages()
        val res = ArrayList<OutlineItem>()
        fun walk(items: Array<Outline>, level: Int) {
            for (o in items) {
                val t = resolve(d, o.uri, count)
                res.add(OutlineItem(o.title ?: "", t.first, t.second, level))
                val down = o.down
                if (down != null && level < MAX_LEVEL) walk(down, level + 1)
            }
        }
        val top: Array<Outline>? = d.loadOutline()
        if (top != null) walk(top, 0)
        // Object numbers, when the file's own outline walks the same way (else the outline cannot be edited).
        val nums = PdfOutline.objectNumbers(d)
        return if (nums != null && nums.size == res.size) res.mapIndexed { i, it -> it.copy(num = nums[i]) } else res
    }

    /** Opens [file] on its own and reads its outline (used to see what was written). Blocking. */
    fun readFile(file: File): List<OutlineItem> {
        val d = Document.openDocument(file.absolutePath)
        try {
            if (d.needsPassword()) return emptyList()
            return read(d)
        } finally {
            try { d.destroy() } catch (_: Throwable) {}
        }
    }

    private fun resolve(d: Document, uri: String?, count: Int): Pair<Int, Float> {
        if (uri.isNullOrEmpty()) return -1 to 0f
        return try {
            val dest = d.resolveLinkDestination(uri)
            val page = d.pageNumberFromLocation(dest)
            if (page !in 0 until count) return -1 to 0f
            val hasTop = dest.type == LinkDestination.LINK_DEST_XYZ ||
                dest.type == LinkDestination.LINK_DEST_FIT_H || dest.type == LinkDestination.LINK_DEST_FIT_BH
            var y = 0f
            if (hasTop && !dest.y.isNaN()) {
                val p = d.loadPage(page)
                val b = p.getBounds()
                p.destroy()
                y = ((dest.y - b.y0) / (b.y1 - b.y0)).coerceIn(0f, 1f)
            }
            page to y
        } catch (_: Throwable) {
            -1 to 0f
        }
    }
}
