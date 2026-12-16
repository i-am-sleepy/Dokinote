package app.dokinote.engine

import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.Quad
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Date

/**
 * Writes Dokinote's marks (highlight, underline, strikethrough, squiggly underline) into a PDF as real annotations, so
 * other readers show them. Safety rules (design section 7):
 *  - the PDF itself is never edited in place: the bytes are copied next to it, the copy gets an incremental update
 *    (the original bytes stay as they are), the copy is opened again and checked, and only then does it replace the PDF
 *    with one atomic rename;
 *  - a PDF that is encrypted, damaged, changed by another app meanwhile, or that cannot be saved incrementally is left alone
 *    ([Result.Skipped] / [Result.Failed]) and the marks stay in the vault only;
 *  - only annotations named `dokinote:<id>` (`/NM`) are ever added, replaced or removed, with one exception: the annotation
 *    of another app that a mark was imported from (see [ForeignMarks]) is taken out, by its signature, when the mark is
 *    changed (Dokinote's own annotation then stands in its place) or deleted. Other annotations are not touched.
 *
 * Inside Dokinote the marks are drawn by the viewer itself from the vault records, so [hideOurs] hides them from MuPDF's
 * own rendering (in memory only) to avoid painting them twice; the same goes for the originals of imported marks.
 */
object PdfMarks {
    const val NM_PREFIX = "dokinote:"
    private const val AUTHOR = "Dokinote"

    /** A mark to write. [page] is 0-based; [quads] holds 8 page-normalised floats per quad (ul, ur, ll, lr; origin top-left). */
    class Add(
        val id: String, val page: Int, val type: String, val quads: FloatArray,
        val rgb: Int, val opacity: Float, val comment: String,
        /** The signature of another app's annotation this mark was imported from: it is taken out as this one is written. */
        val replaces: String = "",
    )

    /** A mark to take out again; [page] is 0-based. [sig] is the signature of the other app's annotation it was imported from, if any. */
    class Remove(val id: String, val page: Int, val sig: String = "")

    sealed class Result {
        object Done : Result()

        /** The PDF cannot (or must not) be changed; [why] is a sentence for the user. */
        class Skipped(val why: String) : Result()

        /** Something went wrong; the PDF was not changed. */
        class Failed(val why: String) : Result()
    }

    private fun annotType(type: String): Int? = when (type) {
        "highlight" -> PDFAnnotation.TYPE_HIGHLIGHT
        "underline" -> PDFAnnotation.TYPE_UNDERLINE
        "strike" -> PDFAnnotation.TYPE_STRIKE_OUT
        "squiggly" -> PDFAnnotation.TYPE_SQUIGGLY
        else -> null
    }

    private fun nameOf(a: PDFAnnotation): String? {
        val nm = a.getObject()?.get("NM") ?: return null
        return if (nm.isString) nm.asString() else null
    }

    /** One write into a PDF at a time (marks and outline edits copy and replace the same file). */
    internal val writeLock = Any()

    /** Blocking; call from a background thread. */
    fun apply(file: File, adds: List<Add>, removes: List<Remove>): Result =
        synchronized(writeLock) { applyLocked(file, adds, removes) }

    private fun applyLocked(file: File, adds: List<Add>, removes: List<Remove>): Result {
        if (adds.isEmpty() && removes.isEmpty()) return Result.Done
        if (!file.isFile) return Result.Skipped("The PDF file is not there any more.")
        val dir = file.absoluteFile.parentFile ?: return Result.Skipped("The PDF has no folder.")
        if (!file.canWrite() || !dir.canWrite()) return Result.Skipped("Dokinote may not change this PDF or its folder.")
        // The copy keeps a .pdf name so MuPDF opens it as a PDF whatever the original is called.
        val tmp = File(dir, "." + file.nameWithoutExtension + ".dokinote-tmp.pdf")
        val size = file.length()
        val stamp = file.lastModified()
        try {
            file.copyTo(tmp, overwrite = true)
            val pageCount = edit(tmp, adds, removes).let { r ->
                if (r.failure != null) {
                    tmp.delete()
                    return if (r.skip) Result.Skipped(r.failure) else Result.Failed(r.failure)
                }
                r.pages
            }
            verify(tmp, adds, removes, pageCount)?.let {
                tmp.delete()
                return Result.Failed(it)
            }
            if (file.length() != size || file.lastModified() != stamp) {
                tmp.delete()
                return Result.Failed("Another app changed this PDF meanwhile, so nothing was written into it.")
            }
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return Result.Done
        } catch (t: Throwable) {
            try { tmp.delete() } catch (_: Throwable) {}
            return Result.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    private class Edited(val failure: String?, val skip: Boolean, val pages: Int)

    /** Applies the changes to the copy [tmp] and saves them incrementally into it. */
    private fun edit(tmp: File, adds: List<Add>, removes: List<Remove>): Edited {
        val doc = Document.openDocument(tmp.absolutePath)
        val pages = HashMap<Int, PDFPage>()
        try {
            if (doc.needsPassword()) return Edited("This PDF is password protected, so its marks stay in the vault only.", true, 0)
            val pdf = doc.asPDF() ?: return Edited("This is not a PDF, so its marks stay in the vault only.", true, 0)
            if (pdf.wasRepaired()) return Edited("This PDF is damaged (it had to be repaired to open), so its marks stay in the vault only.", true, 0)
            if (!pdf.canBeSavedIncrementally()) return Edited("This PDF cannot be saved without rewriting it, so its marks stay in the vault only.", true, 0)
            val count = pdf.countPages()

            fun pageOf(i: Int): PDFPage? {
                pages[i]?.let { return it }
                if (i !in 0 until count) return null
                val p = pdf.loadPage(i) as? PDFPage ?: return null
                pages[i] = p
                return p
            }

            fun find(p: PDFPage, id: String): PDFAnnotation? =
                p.annotations?.firstOrNull { nameOf(it) == NM_PREFIX + id }

            /** Takes out the annotation(s) of another app with signature [sig] (a mark imported from them is being changed or deleted). */
            fun dropForeign(p: PDFPage, sig: String) {
                if (sig.isEmpty()) return
                for (x in p.annotations.orEmpty()) {
                    val nm = nameOf(x)
                    if (nm != null && nm.startsWith(NM_PREFIX)) continue
                    if (ForeignMarks.sigOf(x) == sig) p.deleteAnnotation(x)
                }
            }

            for (r in removes) {
                val p = pageOf(r.page) ?: continue
                find(p, r.id)?.let { p.deleteAnnotation(it) }
                dropForeign(p, r.sig)
            }
            for (a in adds) {
                val type = annotType(a.type) ?: return Edited("Unknown mark type ${a.type}", false, 0)
                val p = pageOf(a.page) ?: return Edited("Page ${a.page + 1} is not in this PDF.", false, 0)
                find(p, a.id)?.let { p.deleteAnnotation(it) } // rewriting a mark replaces it
                dropForeign(p, a.replaces)
                val b = p.getBounds()
                val w = b.x1 - b.x0
                val h = b.y1 - b.y0
                val quads = Array(a.quads.size / 8) { k ->
                    val q = a.quads
                    fun x(i: Int) = b.x0 + q[k * 8 + i] * w
                    fun y(i: Int) = b.y0 + q[k * 8 + i] * h
                    Quad(x(0), y(1), x(2), y(3), x(4), y(5), x(6), y(7))
                }
                if (quads.isEmpty()) return Edited("A mark without a position.", false, 0)
                val annot = p.createAnnotation(type)
                annot.setColor(floatArrayOf(((a.rgb shr 16) and 0xff) / 255f, ((a.rgb shr 8) and 0xff) / 255f, (a.rgb and 0xff) / 255f))
                annot.setOpacity(a.opacity)
                annot.setQuadPoints(quads)
                annot.setAuthor(AUTHOR)
                if (a.comment.isNotBlank()) annot.setContents(a.comment.trim())
                val now = Date()
                annot.setCreationDate(now)
                annot.setModificationDate(now)
                annot.getObject().put("NM", NM_PREFIX + a.id)
                annot.update()
            }
            for (p in pages.values) p.update()
            if (!pdf.hasUnsavedChanges()) return Edited(null, false, count)
            pdf.save(tmp.absolutePath, "incremental")
            return Edited(null, false, count)
        } finally {
            for (p in pages.values) try { p.destroy() } catch (_: Throwable) {}
            try { doc.destroy() } catch (_: Throwable) {}
        }
    }

    /** Opens the saved copy again and checks that it holds exactly what was asked. Null = fine. */
    private fun verify(tmp: File, adds: List<Add>, removes: List<Remove>, pageCount: Int): String? {
        val doc = try {
            Document.openDocument(tmp.absolutePath)
        } catch (t: Throwable) {
            return "The changed copy of the PDF does not open again, so the PDF was left as it is."
        }
        try {
            val pdf = doc.asPDF() ?: return "The changed copy is not a PDF any more, so the PDF was left as it is."
            if (pdf.wasRepaired()) return "The changed copy needed repair, so the PDF was left as it is."
            if (pdf.countPages() != pageCount) return "The changed copy has a different number of pages, so the PDF was left as it is."
            val byPage = (adds.map { it.page } + removes.map { it.page }).toSet()
            for (i in byPage) {
                val p = pdf.loadPage(i) as? PDFPage ?: return "A page of the changed copy cannot be read, so the PDF was left as it is."
                try {
                    val names = HashMap<String, PDFAnnotation>()
                    for (a in p.annotations.orEmpty()) nameOf(a)?.let { names[it] = a }
                    for (a in adds) if (a.page == i) {
                        val found = names[NM_PREFIX + a.id]
                            ?: return "A mark is missing in the changed copy, so the PDF was left as it is."
                        if (found.quadPointCount != a.quads.size / 8) return "A mark was saved wrongly, so the PDF was left as it is."
                    }
                    for (r in removes) if (r.page == i && names.containsKey(NM_PREFIX + r.id)) {
                        return "A mark is still in the changed copy, so the PDF was left as it is."
                    }
                    val gone = adds.filter { it.page == i && it.replaces.isNotEmpty() }.map { it.replaces } +
                        removes.filter { it.page == i && it.sig.isNotEmpty() }.map { it.sig }
                    if (gone.isNotEmpty()) {
                        for (a in p.annotations.orEmpty()) {
                            val nm = nameOf(a)
                            if (nm != null && nm.startsWith(NM_PREFIX)) continue
                            if (ForeignMarks.sigOf(a) in gone) return "The original of an imported mark is still in the changed copy, so the PDF was left as it is."
                        }
                    }
                } finally {
                    p.destroy()
                }
            }
            return null
        } finally {
            try { doc.destroy() } catch (_: Throwable) {}
        }
    }

    /**
     * Hides the annotations that Dokinote wrote from MuPDF's rendering of [page] (in memory only: the file is never
     * saved from a render document), and the originals of imported marks whose signatures are in [imported]. The viewer paints
     * them itself from the vault.
     */
    fun hideOurs(page: Page, imported: Set<String> = emptySet()) {
        try {
            val p = page as? PDFPage ?: return
            for (a in p.annotations.orEmpty()) {
                val nm = nameOf(a)
                if (nm != null && nm.startsWith(NM_PREFIX)) {
                    a.setFlags(a.getFlags() or PDFAnnotation.IS_HIDDEN)
                } else if (imported.isNotEmpty()) {
                    // The original of a mark imported from another app (its signature is in [imported]): Dokinote paints the mark.
                    val sig = ForeignMarks.sigOf(a)
                    if (sig != null && sig in imported) a.setFlags(a.getFlags() or PDFAnnotation.IS_HIDDEN)
                }
            }
        } catch (_: Throwable) {
            // A page that cannot be inspected is drawn as MuPDF draws it.
        }
    }
}
