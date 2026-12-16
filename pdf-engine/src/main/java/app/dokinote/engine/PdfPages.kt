package app.dokinote.engine

import app.dokinote.annot.BlankPage
import app.dokinote.annot.PagePlan
import app.dokinote.annot.PageSource
import app.dokinote.annot.PageTemplate
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFGraftMap
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.Rect
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * Page tools: changes the pages of a PDF (delete, turn, reorder, new blank pages, pages from another PDF, pictures) and
 * makes new PDFs from some of its pages.
 *
 * Same safety pipeline as [PdfMarks] and [PdfOutline]: the PDF is never edited in place. The bytes are copied next to
 * it, the copy is changed, the result is opened again and checked (page count, which page stands where, turns), and
 * only then does it replace the PDF with one atomic rename. Encrypted, damaged or meanwhile-changed files are left alone.
 * All writes share [PdfMarks.writeLock].
 *
 * How the copy is saved: when pages are DELETED the file is written whole with unused objects dropped (`garbage=compact`),
 * because an incremental update can only add bytes, so a deleted page (and the pictures and fonts only it used) would stay
 * in the file for ever and the size would never go down. The deleted pages are also emptied first (contents, resources,
 * annotations), because links and contents entries that still point at a deleted page would otherwise keep all of it alive.
 * Edits that only turn, reorder or add pages are written as an incremental update, which is quick and keeps the old bytes.
 *
 * Pages that stay keep their page objects, so links, the outline and Dokinote's marks that point at them follow them.
 * Inherited page attributes (size, turn, resources) are copied onto a page before it moves between page-tree nodes.
 */
object PdfPages {
    private val INHERITED = listOf("MediaBox", "CropBox", "Rotate", "Resources")

    /** Blocking; call from a background thread. [plan] must have been made from this very file (its page count). */
    fun apply(file: File, plan: PagePlan): PdfMarks.Result = synchronized(PdfMarks.writeLock) { applyLocked(file, plan) }

    private fun applyLocked(file: File, plan: PagePlan): PdfMarks.Result {
        if (!file.isFile) return PdfMarks.Result.Skipped("The PDF file is not there any more.")
        val dir = file.absoluteFile.parentFile ?: return PdfMarks.Result.Skipped("The PDF has no folder.")
        if (!file.canWrite() || !dir.canWrite()) return PdfMarks.Result.Skipped("Dokinote may not change this PDF or its folder.")
        val base = "." + file.nameWithoutExtension
        val tmp = File(dir, "$base.dokinote-pages.pdf")
        val tmp2 = File(dir, "$base.dokinote-pages2.pdf")
        val size = file.length()
        val stamp = file.lastModified()
        try {
            file.copyTo(tmp, overwrite = true)
            val ed = edit(tmp, tmp2, plan)
            if (ed.failure != null) {
                tmp.delete(); tmp2.delete()
                return if (ed.skip) PdfMarks.Result.Skipped(ed.failure) else PdfMarks.Result.Failed(ed.failure)
            }
            val result = ed.out ?: tmp
            verify(result, plan, ed)?.let {
                tmp.delete(); tmp2.delete()
                return PdfMarks.Result.Failed(it)
            }
            if (file.length() != size || file.lastModified() != stamp) {
                tmp.delete(); tmp2.delete()
                return PdfMarks.Result.Failed("Another app changed this PDF meanwhile, so its pages were left as they are.")
            }
            try {
                Files.move(result.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(result.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            tmp.delete(); tmp2.delete()
            return PdfMarks.Result.Done
        } catch (t: Throwable) {
            try { tmp.delete(); tmp2.delete() } catch (_: Throwable) {}
            return PdfMarks.Result.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    private class Edited(
        val failure: String?, val skip: Boolean,
        /** Page object number of each original page that stays (-1 for the others). */
        val nums: IntArray = IntArray(0),
        /** The turn (degrees) every page of the plan should have in the result. */
        val turns: IntArray = IntArray(0),
        val incremental: Boolean = true,
        /** The file that holds the result when it is not the edited copy itself (full save). */
        val out: File? = null,
        /** Page size (MediaBox width and height) of each original page, to tell the pages apart when object numbers change. */
        val sizes: Array<FloatArray?> = emptyArray(),
    )

    /** What a deleted page gives up so that nothing it alone used stays in the file (links to it may still point at the husk). */
    private val DEAD_PAGE_KEYS = listOf("Contents", "Resources", "Annots", "Thumb", "B", "PieceInfo", "Metadata", "AA", "Group", "StructParents")

    private fun empty(page: PDFObject) {
        for (key in DEAD_PAGE_KEYS) {
            val own = page.get(key)
            if (own != null && !own.isNull) page.delete(key)
        }
    }

    private fun sizeOf(page: PDFObject): FloatArray? {
        val b = page.getInheritable("MediaBox")
        if (b == null || b.isNull || !b.isArray || b.size() < 4) return null
        val x0 = b.get(0).asFloat()
        val y0 = b.get(1).asFloat()
        val x1 = b.get(2).asFloat()
        val y1 = b.get(3).asFloat()
        return floatArrayOf(Math.abs(x1 - x0), Math.abs(y1 - y0))
    }

    /** True when the file keeps its objects in object streams (then a full rewrite does too, so it does not grow). */
    private fun usesObjectStreams(file: File): Boolean = try {
        java.io.RandomAccessFile(file, "r").use { f ->
            val n = minOf(f.length(), 262_144L).toInt()
            val buf = ByteArray(n)
            f.seek(f.length() - n)
            f.readFully(buf)
            String(buf, Charsets.ISO_8859_1).contains("/XRef")
        }
    } catch (_: Exception) {
        false
    }

    /**
     * A new page that shows what [src] shows. It points at the same contents and resources, so no bytes are copied (duplicating
     * a scanned page does not double the file). Links and marks (annotations) stay on the original.
     */
    private fun copyOf(pdf: PDFDocument, src: PDFObject): PDFObject {
        val d = pdf.newDictionary()
        d.put("Type", pdf.newName("Page"))
        for (key in listOf("MediaBox", "CropBox", "BleedBox", "TrimBox", "ArtBox")) {
            val box = src.getInheritable(key)
            if (box == null || box.isNull || !box.isArray) continue
            val copy = pdf.newArray()
            for (i in 0 until box.size()) copy.push(box.get(i).asFloat())
            d.put(key, copy)
        }
        for (key in listOf("Resources", "Group")) {
            val v = src.getInheritable(key)
            if (v != null && !v.isNull) d.put(key, v)
        }
        val contents = src.get("Contents")
        if (contents != null && !contents.isNull) d.put("Contents", contents)
        val unit = src.get("UserUnit")
        if (unit != null && !unit.isNull) d.put("UserUnit", unit)
        val turn = rotationOf(src)
        if (turn != 0) d.put("Rotate", turn)
        val ref = pdf.createObject()
        ref.writeObject(d)
        return ref
    }

    private fun rotationOf(page: PDFObject): Int {
        val r = page.getInheritable("Rotate")
        return if (r != null && !r.isNull && r.isNumber) Math.floorMod(r.asInteger(), 360) else 0
    }

    /** Copies the attributes a page inherits onto the page itself, so it can move to another node of the page tree. */
    private fun flatten(pdf: PDFDocument, page: PDFObject) {
        for (key in INHERITED) {
            val own = page.get(key)
            if (own != null && !own.isNull) continue
            val inh = page.getInheritable(key)
            if (inh == null || inh.isNull) continue
            if (key == "MediaBox" || key == "CropBox") {
                val copy = pdf.newArray()
                for (i in 0 until inh.size()) copy.push(inh.get(i).asFloat())
                page.put(key, copy)
            } else {
                page.put(key, inh)
            }
        }
    }

    private fun edit(tmp: File, tmp2: File, plan: PagePlan): Edited {
        val doc = Document.openDocument(tmp.absolutePath)
        val others = HashMap<String, Pair<Document, PDFDocument>>()
        val maps = HashMap<String, PDFGraftMap>()
        try {
            if (doc.needsPassword()) return Edited("This PDF is password protected, so its pages cannot be changed.", true)
            val pdf = doc.asPDF() ?: return Edited("This is not a PDF, so its pages cannot be changed.", true)
            if (pdf.wasRepaired()) return Edited("This PDF is damaged (it had to be repaired to open), so its pages were not changed.", true)
            val incremental = pdf.canBeSavedIncrementally()
            val n = pdf.countPages()
            val slots = plan.slots
            val origs = slots.mapNotNull { (it.source as? PageSource.Original)?.index }
            if (origs.any { it !in 0 until n } || origs.toSet().size != origs.size) {
                return Edited("The page list does not fit this PDF (it changed meanwhile).", false)
            }
            if (plan.isUntouched(n)) return Edited(null, false, IntArray(n) { it }, IntArray(n), incremental)

            fun other(path: String): PDFDocument = others.getOrPut(path) {
                val d = Document.openDocument(path)
                if (d.needsPassword()) {
                    d.destroy()
                    throw IllegalStateException("A PDF to copy pages from is password protected.")
                }
                val p = d.asPDF()
                if (p == null) {
                    d.destroy()
                    throw IllegalStateException("A file to copy pages from is not a PDF.")
                }
                d to p
            }.second

            val nums = IntArray(n) { -1 }
            for (i in origs) {
                val num = pdf.findPage(i).asIndirect()
                if (num <= 0) return Edited("A page of this PDF has no object number, so its pages were not changed.", true)
                nums[i] = num
            }
            val sizes = arrayOfNulls<FloatArray>(n)
            for (i in origs) sizes[i] = sizeOf(pdf.findPage(i))
            // Copies of pages ("duplicate page") are made before anything is emptied or deleted: the page they copy may be deleted too.
            val copies = HashMap<Long, PDFObject>()
            for (s in slots) {
                val c = s.source as? PageSource.Copy ?: continue
                if (c.index !in 0 until n) return Edited("The page list does not fit this PDF (it changed meanwhile).", false)
                copies[s.id] = copyOf(pdf, pdf.findPage(c.index))
            }
            // Deleted pages give up their contents now (before the page tree changes, while page numbers still mean what they did).
            val removed = plan.removed(n)
            val kept = nums.filter { it > 0 }.toSet()
            for (i in removed) {
                val dead = pdf.findPage(i)
                val num = dead.asIndirect()
                if (num > 0 && num !in kept) empty(dead)
            }
            val rot = IntArray(n)
            // Turns of pages that stay are written first (they follow the page object wherever it goes).
            for (i in origs) {
                val page = pdf.findPage(i)
                rot[i] = rotationOf(page)
            }
            for (s in slots) {
                val o = (s.source as? PageSource.Original)?.index ?: continue
                if (s.turn != 0) pdf.findPage(o).put("Rotate", Math.floorMod(rot[o] + s.turn, 360))
            }

            // The turn each new page ends up with (its own /Rotate plus the plan's turn), for the check afterwards.
            val made = HashMap<Long, Int>()
            fun makeAt(pos: Int, s: app.dokinote.annot.PageSlot) {
                when (val src = s.source) {
                    is PageSource.Copy -> pdf.insertPage(pos, copies.getValue(s.id))
                    is PageSource.Blank -> pdf.insertPage(pos, makeBlank(pdf, src.spec))
                    is PageSource.FromImage -> pdf.insertPage(pos, makePicture(pdf, src.file))
                    is PageSource.FromPdf -> maps.getOrPut(src.file) { pdf.newPDFGraftMap() }.graftPage(pos, other(src.file), src.index)
                    is PageSource.Original -> throw IllegalStateException("not a new page")
                }
                val pg = pdf.findPage(pos)
                if (s.turn != 0) pg.put("Rotate", Math.floorMod(rotationOf(pg) + s.turn, 360))
                made[s.id] = rotationOf(pg)
            }

            if (plan.keepsOrder()) {
                // The pages that stay keep their order: delete the others (from the back), then put the new ones in place.
                for (i in plan.removed(n).sortedDescending()) pdf.deletePage(i)
                for ((pos, s) in slots.withIndex()) if (s.source !is PageSource.Original) makeAt(pos, s)
            } else {
                // New order: stand every page at the end in the order wanted, then delete the old run in front.
                val refs = HashMap<Int, PDFObject>()
                for (i in origs) {
                    flatten(pdf, pdf.findPage(i))
                    refs[i] = pdf.newIndirect(nums[i], 0)
                }
                var total = n
                for (s in slots) {
                    val o = (s.source as? PageSource.Original)?.index
                    if (o != null) pdf.insertPage(total, refs.getValue(o)) else makeAt(total, s)
                    total++
                }
                for (k in 0 until n) pdf.deletePage(0)
            }

            if (pdf.countPages() != slots.size) return Edited("The page tree came out with ${pdf.countPages()} pages instead of ${slots.size}.", false)
            val turns = IntArray(slots.size) { i ->
                val s = slots[i]
                val o = (s.source as? PageSource.Original)?.index
                if (o != null) Math.floorMod(rot[o] + s.turn, 360) else made[s.id] ?: Math.floorMod(s.turn, 360)
            }
            // Deleting pages needs a whole new file (see the class comment); so does a file that cannot take an update.
            return if (incremental && removed.isEmpty()) {
                pdf.save(tmp.absolutePath, "incremental")
                Edited(null, false, nums, turns, true, null, sizes)
            } else {
                val options = if (usesObjectStreams(tmp)) "garbage=compact,objstms" else "garbage=compact"
                pdf.save(tmp2.absolutePath, options)
                Edited(null, false, nums, turns, false, tmp2, sizes)
            }
        } catch (t: Throwable) {
            return Edited("Could not change the pages: ${t.message ?: t.javaClass.simpleName}", false)
        } finally {
            for (m in maps.values) try { m.destroy() } catch (_: Throwable) {}
            for (o in others.values) try { o.first.destroy() } catch (_: Throwable) {}
            try { doc.destroy() } catch (_: Throwable) {}
        }
    }

    private fun f(x: Float) = String.format(Locale.US, "%.2f", x)

    /** A new page as [BlankPage] says: background, then the ruling. */
    private fun makeBlank(pdf: PDFDocument, spec: BlankPage): PDFObject {
        val w = spec.width.coerceIn(36f, 14400f)
        val h = spec.height.coerceIn(36f, 14400f)
        val r = ((spec.rgb shr 16) and 255) / 255f
        val g = ((spec.rgb shr 8) and 255) / 255f
        val b = (spec.rgb and 255) / 255f
        val dark = 0.299f * r + 0.587f * g + 0.114f * b < 0.4f
        val sb = StringBuilder()
        if (spec.rgb != 0xFFFFFF) sb.append("${f(r)} ${f(g)} ${f(b)} rg 0 0 ${f(w)} ${f(h)} re f\n")
        val line = if (dark) "0.40 0.42 0.46 RG" else "0.62 0.70 0.82 RG"
        when (spec.template) {
            PageTemplate.LINED -> {
                sb.append("$line 0.6 w\n")
                var y = h - 72f
                while (y > 36f) {
                    sb.append("36 ${f(y)} m ${f(w - 36f)} ${f(y)} l S\n")
                    y -= 24f
                }
                sb.append(if (dark) "0.75 0.35 0.35 RG" else "0.88 0.45 0.45 RG").append(" 0.8 w\n")
                sb.append("62 36 m 62 ${f(h - 36f)} l S\n")
            }
            PageTemplate.GRID -> {
                sb.append("$line 0.4 w\n")
                val step = 14.17f
                var x = 0f
                while (x <= w) {
                    sb.append("${f(x)} 0 m ${f(x)} ${f(h)} l S\n")
                    x += step
                }
                var y = 0f
                while (y <= h) {
                    sb.append("0 ${f(y)} m ${f(w)} ${f(y)} l S\n")
                    y += step
                }
            }
            PageTemplate.BLANK -> Unit
        }
        return pdf.addPage(Rect(0f, 0f, w, h), 0, pdf.newDictionary(), sb.toString())
    }

    /** A page the size of the picture (its longer side at most an A4 long side) with the picture filling it. */
    private fun makePicture(pdf: PDFDocument, path: String): PDFObject {
        val pic = Pictures.forPdf(File(path)) ?: throw IllegalStateException("The picture $path cannot be read.")
        val img = Image(pic.jpeg)
        try {
            val ref = pdf.addImage(img)
            val long = BlankPage.A4_H
            val short = BlankPage.A4_W
            val pw = pic.width.toFloat()
            val ph = pic.height.toFloat()
            val scale = minOf(maxOf(pw, ph).let { long / it }, minOf(pw, ph).let { short / it })
            val w = pw * scale
            val h = ph * scale
            val xo = pdf.newDictionary()
            xo.put("Im0", ref)
            val res = pdf.newDictionary()
            res.put("XObject", xo)
            return pdf.addPage(Rect(0f, 0f, w, h), 0, res, "q ${f(w)} 0 0 ${f(h)} 0 0 cm /Im0 Do Q")
        } finally {
            try { img.destroy() } catch (_: Throwable) {}
        }
    }

    /** Opens the result again and checks that it has the pages the plan asked for. Null = fine. */
    private fun verify(result: File, plan: PagePlan, ed: Edited): String? {
        val doc = try {
            Document.openDocument(result.absolutePath)
        } catch (t: Throwable) {
            return "The changed copy of the PDF does not open again, so the PDF was left as it is."
        }
        try {
            val pdf = doc.asPDF() ?: return "The changed copy is not a PDF any more, so the PDF was left as it is."
            if (pdf.wasRepaired()) return "The changed copy needed repair, so the PDF was left as it is."
            if (pdf.countPages() != plan.size) return "The changed copy has a different number of pages, so the PDF was left as it is."
            if (plan.isUntouched(ed.nums.size)) return null
            for ((pos, s) in plan.slots.withIndex()) {
                val page = pdf.findPage(pos)
                val o = (s.source as? PageSource.Original)?.index
                // A page that stays is still the same page object (numbers are kept by an incremental update).
                if (o != null && ed.incremental && page.asIndirect() != ed.nums[o]) {
                    return "A page came out in the wrong place, so the PDF was left as it is."
                }
                // The size of a page that stays is the same wherever it stands (a full rewrite renumbers the objects).
                val want = if (o != null) ed.sizes.getOrNull(o) else null
                if (want != null) {
                    val got = sizeOf(page)
                    if (got == null || Math.abs(got[0] - want[0]) > 0.5f || Math.abs(got[1] - want[1]) > 0.5f) {
                        return "A page came out in the wrong place, so the PDF was left as it is."
                    }
                }
                if (rotationOf(page) != ed.turns[pos]) return "A page was turned wrongly, so the PDF was left as it is."
            }
            return null
        } finally {
            try { doc.destroy() } catch (_: Throwable) {}
        }
    }

    /**
     * Makes a new PDF at [out] from the pages [pages] (0-based, in the order given) of [src]. [src] is not touched. Pages keep
     * their marks and links inside the new file; the outline and bookmarks are not carried over. Blocking.
     */
    fun extract(src: File, pages: List<Int>, out: File): PdfMarks.Result {
        if (pages.isEmpty()) return PdfMarks.Result.Skipped("No pages are chosen.")
        val dir = out.absoluteFile.parentFile ?: return PdfMarks.Result.Skipped("The new PDF has no folder.")
        if (!dir.canWrite()) return PdfMarks.Result.Skipped("Dokinote may not write into this folder.")
        val tmp = File(dir, "." + out.nameWithoutExtension + ".dokinote-tmp.pdf")
        val doc = try {
            Document.openDocument(src.absolutePath)
        } catch (t: Throwable) {
            return PdfMarks.Result.Failed("The PDF cannot be opened: ${t.message}")
        }
        var dst: PDFDocument? = null
        var map: PDFGraftMap? = null
        try {
            if (doc.needsPassword()) return PdfMarks.Result.Skipped("This PDF is password protected, so pages cannot be taken out of it.")
            val pdf = doc.asPDF() ?: return PdfMarks.Result.Skipped("This is not a PDF.")
            val n = pdf.countPages()
            if (pages.any { it !in 0 until n }) return PdfMarks.Result.Failed("A chosen page is not in this PDF.")
            val d = PDFDocument()
            dst = d
            val m = d.newPDFGraftMap()
            map = m
            for (p in pages) m.graftPage(-1, pdf, p)
            d.save(tmp.absolutePath, "garbage=compact")
            // check
            val check = Document.openDocument(tmp.absolutePath)
            try {
                val c = check.asPDF() ?: return PdfMarks.Result.Failed("The new PDF is not a PDF.")
                if (c.wasRepaired() || c.countPages() != pages.size) {
                    tmp.delete()
                    return PdfMarks.Result.Failed("The new PDF did not come out right, so it was not kept.")
                }
            } finally {
                try { check.destroy() } catch (_: Throwable) {}
            }
            try {
                Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return PdfMarks.Result.Done
        } catch (t: Throwable) {
            try { tmp.delete() } catch (_: Throwable) {}
            return PdfMarks.Result.Failed(t.message ?: t.javaClass.simpleName)
        } finally {
            try { map?.destroy() } catch (_: Throwable) {}
            try { dst?.destroy() } catch (_: Throwable) {}
            try { doc.destroy() } catch (_: Throwable) {}
        }
    }
}
