package app.dokinote.engine

import android.util.Log
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Outline
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Writes an edited outline (table of contents) into a PDF. Same safety rules as [PdfMarks]: the bytes are copied next to the
 * file, the copy gets an incremental update (the original bytes stay), the copy is opened again and its outline is compared
 * with what was asked, and only then does it replace the PDF with one atomic rename. An encrypted, damaged or
 * changed-meanwhile PDF is left alone.
 *
 * The whole outline tree is written as new objects (the old ones stay in the file, unused). An entry that came from the file
 * and whose page was not changed keeps the destination (or action, colour, flags) it had, so the exact position on the page
 * survives; an entry made or moved to another page here points to the top of its page.
 */
object PdfOutline {
    /**
     * A new numbered object holding an empty dictionary, returned as an indirect reference. (The Java binding's `addObject`
     * hands back the object it was given, not a reference to it, which made the entries point at each other directly and
     * sent MuPDF into endless recursion.)
     */
    private fun newObject(pdf: PDFDocument): PDFObject {
        val ref = pdf.createObject()
        ref.writeObject(pdf.newDictionary())
        return ref
    }

    private fun step(text: String) {
        Log.i("DK-OUTLINE", text)
    }

    /** One entry, in outline order. [num] is its object number in the file (0 = new); [page] is 0-based. */
    class Entry(val num: Int, val title: String, val level: Int, val page: Int, val keepDestination: Boolean)

    /**
     * The object numbers of the outline entries of [doc] in the order [Document.loadOutline] lists them (each entry, then its
     * children), or null when the outline cannot be read that way (no outline, not a PDF, a loop).
     */
    fun objectNumbers(doc: Document): List<Int>? = try {
        val pdf = doc.asPDF()
        val root = pdf?.getTrailer()?.get("Root")
        val outlines = root?.get("Outlines")
        if (pdf == null || outlines == null || !outlines.isDictionary) {
            null
        } else {
            val out = ArrayList<Int>()
            val seen = HashSet<Int>()
            fun chain(first: PDFObject?, depth: Int): Boolean {
                var n = first
                while (n != null && n.isDictionary) {
                    val num = n.asIndirect()
                    if (depth > 40 || num <= 0 || !seen.add(num)) return false
                    out.add(num)
                    if (!chain(n.get("First"), depth + 1)) return false
                    n = n.get("Next")
                }
                return true
            }
            if (chain(outlines.get("First"), 0)) out else null
        }
    } catch (_: Throwable) {
        null
    }

    /** Blocking; call from a background thread. */
    fun apply(file: File, entries: List<Entry>): PdfMarks.Result = synchronized(PdfMarks.writeLock) { applyLocked(file, entries) }

    private fun applyLocked(file: File, entries: List<Entry>): PdfMarks.Result {
        if (!file.isFile) return PdfMarks.Result.Skipped("The PDF file is not there any more.")
        val dir = file.absoluteFile.parentFile ?: return PdfMarks.Result.Skipped("The PDF has no folder.")
        if (!file.canWrite() || !dir.canWrite()) return PdfMarks.Result.Skipped("Dokinote may not change this PDF or its folder.")
        val tmp = File(dir, "." + file.nameWithoutExtension + ".dokinote-tmp.pdf")
        val size = file.length()
        val stamp = file.lastModified()
        try {
            file.copyTo(tmp, overwrite = true)
            val r = edit(tmp, entries)
            if (r.failure != null) {
                tmp.delete()
                return if (r.skip) PdfMarks.Result.Skipped(r.failure) else PdfMarks.Result.Failed(r.failure)
            }
            step("verifying")
            verify(tmp, entries, r.pages)?.let {
                tmp.delete()
                return PdfMarks.Result.Failed(it)
            }
            if (file.length() != size || file.lastModified() != stamp) {
                tmp.delete()
                return PdfMarks.Result.Failed("Another app changed this PDF meanwhile, so nothing was written into it.")
            }
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return PdfMarks.Result.Done
        } catch (t: Throwable) {
            try { tmp.delete() } catch (_: Throwable) {}
            return PdfMarks.Result.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    private class Edited(val failure: String?, val skip: Boolean, val pages: Int)

    private fun edit(tmp: File, entries: List<Entry>): Edited {
        val doc = Document.openDocument(tmp.absolutePath)
        try {
            if (doc.needsPassword()) return Edited("This PDF is password protected, so its outline cannot be saved into it.", true, 0)
            val pdf = doc.asPDF() ?: return Edited("This is not a PDF, so its outline cannot be saved into it.", true, 0)
            if (pdf.wasRepaired()) return Edited("This PDF is damaged (it had to be repaired to open), so its outline cannot be saved into it.", true, 0)
            if (!pdf.canBeSavedIncrementally()) return Edited("This PDF cannot be saved without rewriting it, so its outline cannot be saved into it.", true, 0)
            val count = pdf.countPages()
            val root = pdf.getTrailer()?.get("Root")
            if (root == null || !root.isDictionary) return Edited("The PDF has no catalog.", false, 0)

            val n = entries.size
            step("edit: $n entries, $count pages")
            val pageRefs = HashMap<Int, PDFObject>()
            fun pageRef(i: Int): PDFObject? {
                if (i !in 0 until count) return null
                return pageRefs.getOrPut(i) { pdf.findPage(i) }
            }

            // the shape: parent of every entry, and the children of every entry (index n = the outline itself)
            val parent = IntArray(n) { -1 }
            val kids = Array(n + 1) { ArrayList<Int>() }
            val stack = ArrayList<Int>()
            for (i in 0 until n) {
                while (stack.isNotEmpty() && entries[stack[stack.size - 1]].level >= entries[i].level) stack.removeAt(stack.size - 1)
                parent[i] = if (stack.isEmpty()) -1 else stack[stack.size - 1]
                kids[if (parent[i] < 0) n else parent[i]].add(i)
                stack.add(i)
            }

            // which entries were open in the file (a positive /Count)
            val wasOpen = BooleanArray(n)
            for (i in 0 until n) {
                val e = entries[i]
                if (e.num <= 0) continue
                val old = pdf.newIndirect(e.num, 0)
                if (!old.isDictionary || old.get("Parent") == null) {
                    return Edited("The outline in the file is not what it was when it was opened, so nothing was changed. Open the PDF again.", false, 0)
                }
                val c = old.get("Count")
                wasOpen[i] = c != null && c.isNumber && c.asInteger() > 0
            }
            // visible descendants of each entry, counted as if it were open
            val visible = IntArray(n + 1)
            for (i in n downTo 0) {
                var v = 0
                for (c in kids[i]) v += 1 + (if (wasOpen[c]) visible[c] else 0)
                visible[i] = v
            }

            step("old outline checked")
            val outlines = newObject(pdf)
            step("outlines made, indirect=${outlines.isIndirect}")
            outlines.put("Type", pdf.newName("Outlines"))
            val refs = Array(n) { newObject(pdf) }
            step("entry objects made")
            for (i in 0 until n) {
                val e = entries[i]
                val d = refs[i]
                step("entry $i keep=${e.keepDestination} num=${e.num} page=${e.page}")
                d.put("Title", pdf.newString(e.title))
                val up = if (parent[i] < 0) n else parent[i]
                d.put("Parent", if (parent[i] < 0) outlines else refs[parent[i]])
                val sib = kids[up]
                val at = sib.indexOf(i)
                if (at > 0) d.put("Prev", refs[sib[at - 1]])
                if (at < sib.size - 1) d.put("Next", refs[sib[at + 1]])
                val own = kids[i]
                if (own.isNotEmpty()) {
                    d.put("First", refs[own[0]])
                    d.put("Last", refs[own[own.size - 1]])
                    d.put("Count", pdf.newInteger(if (wasOpen[i]) visible[i] else -visible[i]))
                }
                if (e.keepDestination && e.num > 0) {
                    val old = pdf.newIndirect(e.num, 0)
                    for (k in KEPT) {
                        val v = old.get(k)
                        if (v != null && !v.isNull) d.put(k, v)
                    }
                } else {
                    val target = pageRef(e.page) ?: return Edited("Page ${e.page + 1} is not in this PDF.", false, 0)
                    if (!target.isIndirect) return Edited("A page of this PDF cannot be addressed, so its outline was not changed.", false, 0)
                    val dest = pdf.newArray()
                    dest.push(target)
                    dest.push(pdf.newName("Fit"))
                    d.put("Dest", dest)
                }
            }
            val top = kids[n]
            if (top.isNotEmpty()) {
                outlines.put("First", refs[top[0]])
                outlines.put("Last", refs[top[top.size - 1]])
                outlines.put("Count", pdf.newInteger(visible[n]))
            }
            step("entries done")
            root.put("Outlines", outlines)
            step("root updated")
            if (!pdf.hasUnsavedChanges()) return Edited(null, false, count)
            step("saving")
            pdf.save(tmp.absolutePath, "incremental")
            step("saved")
            return Edited(null, false, count)
        } finally {
            try { doc.destroy() } catch (_: Throwable) {}
        }
    }

    private val KEPT = listOf("Dest", "A", "C", "F", "SE")

    private fun plain(s: String) = s.replace(Regex("\\s+"), " ").trim()

    /** Opens the saved copy again and checks its outline against [entries]. Null = fine. */
    private fun verify(tmp: File, entries: List<Entry>, pageCount: Int): String? {
        val doc = try {
            Document.openDocument(tmp.absolutePath)
        } catch (t: Throwable) {
            return "The changed copy of the PDF does not open again, so the PDF was left as it is."
        }
        try {
            val pdf = doc.asPDF() ?: return "The changed copy is not a PDF any more, so the PDF was left as it is."
            if (pdf.wasRepaired()) return "The changed copy needed repair, so the PDF was left as it is."
            if (pdf.countPages() != pageCount) return "The changed copy has a different number of pages, so the PDF was left as it is."
            val flat = ArrayList<Triple<Int, String, Int>>()
            fun walk(items: Array<Outline>?, level: Int) {
                if (items == null) return
                for (o in items) {
                    val page = try {
                        doc.pageNumberFromLocation(doc.resolveLinkDestination(o.uri))
                    } catch (_: Throwable) {
                        -1
                    }
                    flat.add(Triple(level, plain(o.title ?: ""), page))
                    if (level < 40) walk(o.down, level + 1)
                }
            }
            walk(doc.loadOutline(), 0)
            if (flat.size != entries.size) return "The outline of the changed copy has ${flat.size} entries instead of ${entries.size}, so the PDF was left as it is."
            for (i in entries.indices) {
                val e = entries[i]
                val got = flat[i]
                if (got.first != e.level || got.second != plain(e.title)) {
                    return "An outline entry (${e.title.take(40)}) was saved wrongly, so the PDF was left as it is."
                }
                if (!(e.keepDestination && e.num > 0) && got.third != e.page) {
                    return "An outline entry (${e.title.take(40)}) points to the wrong page in the changed copy, so the PDF was left as it is."
                }
            }
            return null
        } finally {
            try { doc.destroy() } catch (_: Throwable) {}
        }
    }
}
