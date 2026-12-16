package app.dokinote.engine

import app.dokinote.annot.External
import app.dokinote.annot.Ids
import app.dokinote.annot.Marks
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFPage
import java.io.File

/**
 * Finds the text-markup annotations (highlight, underline, strikeout, squiggly) that other PDF apps put into a PDF, so they can
 * become Dokinote marks (see [External]). Reading only: nothing in the file is changed here. [PdfMarks] replaces or takes out
 * the original when the user changes or deletes the mark, and [PdfMarks.hideOurs] keeps it from being painted twice.
 */
object ForeignMarks {
    /** One annotation of another app. [page] is 0-based; [quads] are page-normalised (8 per quad: ul, ur, ll, lr; origin top-left). */
    class Found(
        val page: Int, val type: String, val quads: FloatArray, val rgb: Int, val opacity: Float, val comment: String, val sig: String,
    )

    private val subtypes = setOf("Highlight", "Underline", "StrikeOut", "Squiggly")

    /**
     * How an annotation is found again in the file: its subtype and its `/QuadPoints` as they are stored (rounded to a tenth of a
     * point), hashed. Not the page number or the position in the page's list, and not the page-space quads: those change when
     * pages are moved or turned. Null for an annotation that is not text markup.
     */
    fun sigOf(a: PDFAnnotation): String? {
        val o = try { a.getObject() } catch (_: Throwable) { null } ?: return null
        val st = o.get("Subtype")
        if (st == null || st.isNull || !st.isName) return null
        val name = st.asName()
        if (name !in subtypes) return null
        val qp = o.get("QuadPoints")
        if (qp == null || qp.isNull || !qp.isArray) return null
        val sb = StringBuilder(name)
        for (i in 0 until qp.size()) sb.append(',').append(Math.round(qp.get(i).asFloat() * 10f))
        return Ids.sha1Hex(sb.toString()).take(16)
    }

    private fun isOurs(a: PDFAnnotation): Boolean {
        val nm = try { a.getObject()?.get("NM") } catch (_: Throwable) { null } ?: return false
        return nm.isString && nm.asString().startsWith(PdfMarks.NM_PREFIX)
    }

    private fun typeOf(a: PDFAnnotation): String? = when (a.getType()) {
        PDFAnnotation.TYPE_HIGHLIGHT -> Marks.HIGHLIGHT
        PDFAnnotation.TYPE_UNDERLINE -> Marks.UNDERLINE
        PDFAnnotation.TYPE_STRIKE_OUT -> Marks.STRIKE
        PDFAnnotation.TYPE_SQUIGGLY -> Marks.SQUIGGLY
        else -> null
    }

    /** `/C` as 0xRRGGBB (gray, RGB or CMYK); null when the annotation has no colour. */
    private fun rgbOf(c: FloatArray?): Int? {
        fun b(v: Float) = Math.round(v.coerceIn(0f, 1f) * 255f)
        if (c == null) return null
        return when (c.size) {
            1 -> (b(c[0]) shl 16) or (b(c[0]) shl 8) or b(c[0])
            3 -> (b(c[0]) shl 16) or (b(c[1]) shl 8) or b(c[2])
            4 -> {
                val k = 1f - c[3]
                (b((1f - c[0]) * k) shl 16) or (b((1f - c[1]) * k) shl 8) or b((1f - c[2]) * k)
            }
            else -> null
        }
    }

    /** Blocking, read-only; call from a background thread. A damaged or password-protected PDF has nothing to find. */
    fun scan(file: File): List<Found> {
        val doc = try { Document.openDocument(file.absolutePath) } catch (_: Throwable) { return emptyList() }
        try {
            if (doc.needsPassword()) return emptyList()
            val pdf = doc.asPDF() ?: return emptyList()
            val out = ArrayList<Found>()
            for (i in 0 until pdf.countPages()) {
                // Pages without annotations are skipped by looking at the page dictionary only (cheap for a big book).
                val dict = pdf.findPage(i)
                val annots = dict?.get("Annots")
                if (annots == null || annots.isNull || !annots.isArray || annots.size() == 0) continue
                val page = try { pdf.loadPage(i) as? PDFPage } catch (_: Throwable) { null } ?: continue
                try {
                    scanPage(page, i, out)
                } finally {
                    try { page.destroy() } catch (_: Throwable) {}
                }
            }
            return out
        } catch (_: Throwable) {
            return emptyList()
        } finally {
            try { doc.destroy() } catch (_: Throwable) {}
        }
    }

    private fun scanPage(page: PDFPage, index: Int, out: MutableList<Found>) {
        val b = page.getBounds()
        val w = b.x1 - b.x0
        val h = b.y1 - b.y0
        if (w <= 0f || h <= 0f) return
        val seen = HashMap<String, Int>() // a mark drawn twice in the same place is one mark
        for (a in page.annotations.orEmpty()) {
            val type = typeOf(a) ?: continue
            if (isOurs(a)) continue
            if (a.getFlags() and (PDFAnnotation.IS_HIDDEN or PDFAnnotation.IS_NO_VIEW) != 0) continue
            val sig = sigOf(a) ?: continue
            val comment = (a.getContents() ?: "").trim()
            val at = seen[sig]
            if (at != null) {
                val first = out[at]
                if (first.comment.isEmpty() && comment.isNotEmpty()) {
                    out[at] = Found(first.page, first.type, first.quads, first.rgb, first.opacity, comment, first.sig)
                }
                continue
            }
            val raw = ArrayList<Float>()
            for (q in a.getQuadPoints()) {
                for ((x, y) in listOf(q.ul_x to q.ul_y, q.ur_x to q.ur_y, q.ll_x to q.ll_y, q.lr_x to q.lr_y)) {
                    raw.add((x - b.x0) / w)
                    raw.add((y - b.y0) / h)
                }
            }
            val quads = External.orderQuads(raw.toFloatArray())
            if (quads.isEmpty()) continue
            val rgb = rgbOf(try { a.getColor() } catch (_: Throwable) { null }) ?: Marks.rgb(Marks.defaultColor(type))
            val opacity = try { a.getOpacity() } catch (_: Throwable) { 1f }
            seen[sig] = out.size
            out.add(Found(index, type, quads, rgb, if (opacity > 0f) opacity else 1f, comment, sig))
        }
    }
}
