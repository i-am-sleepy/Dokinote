package app.dokinote.office.lok

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** What [DocxFixups.prepare] did, and the file that should be handed to LibreOffice. */
class FixupResult(
    val file: File,
    val changed: Boolean,
    val note: String,
)

/**
 * Load-time compatibility fixups for .docx files, applied to a COPY handed to the engine (the user's file is never
 * touched), in the same spirit as [ZipPreflight].
 *
 * Fixup 1: trailing page break. Some documents (MRCP.docx and the user's anatomy notes) end with a paragraph that
 * holds only an explicit page break, followed by an empty paragraph. LibreOffice honours the break and appends a
 * blank last page (desktop 24.2 renders MRCP.docx as 10 pages; the reference viewer shows 9). Only the page-break
 * character is removed, and only from empty paragraphs at the very end of the body; every paragraph stays, because a
 * table must be followed by a paragraph. Anything else (text, shapes, fields, section breaks) is left alone.
 *
 * Fixup 2: stacking order of plain rectangles. LibreOffice 26.2 (reproduced on desktop 26.2.7.3) orders every anchored
 * shape that has no text ABOVE all anchored text boxes, and in reverse document order, as soon as the document holds a
 * text box. A grey rectangle meant to sit under two text boxes (relativeHeight order) then covers them: the box looks
 * empty and typing goes into the rectangle. Giving such a rectangle an empty text box makes the importer order it
 * like the text boxes, i.e. by relativeHeight. Verified on desktop 26.2: all 9 shapes of MRCP.docx come out in
 * relativeHeight order and the box text shows; desktop 24.2 renders every page identically before and after.
 *
 * Fixup 3: table rows stay whole on a page, for documents made by WPS Office only. WPS Writer never splits a table row
 * across pages, but LibreOffice does unless a row is marked `cantSplit`, so every page break after the first split row
 * drifts (MRCP.docx: the High Yield box and the pituitary row of the hormone table split; the original moves them to
 * the next page). Checked against the original WPS PDF with the 26.2 engine: with `cantSplit` the page contents of
 * pages 3 to 8 match; the row heights already match without any change.
 */
object DocxFixups {
    private const val DOC_XML = "word/document.xml"
    private const val MAX_DOC_XML_BYTES = 64L * 1024 * 1024
    private const val MAX_TRAILING_PARAGRAPHS = 50

    fun prepare(src: File, workDir: File): FixupResult =
        try {
            fixCopy(src, workDir)
        } catch (t: Throwable) {
            // Never block opening a document because a fixup failed: hand the original file to the engine.
            FixupResult(src, false, "fixup skipped: $t")
        }

    private fun fixCopy(src: File, workDir: File): FixupResult {
        return ZipFile(src).use { z ->
            val entry = z.getEntry(DOC_XML) ?: return@use FixupResult(src, false, "no $DOC_XML")
            if (entry.size > MAX_DOC_XML_BYTES) return@use FixupResult(src, false, "document.xml too large")
            val xml = z.getInputStream(entry).use { String(it.readBytes(), Charsets.UTF_8) }
            val notes = ArrayList<String>()
            var cur = xml
            stripTrailingPageBreaks(cur)?.let { cur = it; notes.add("removed trailing page break") }
            addEmptyTextBoxToPlainShapes(cur)?.let { cur = it; notes.add("ordered plain rectangles under text boxes") }
            if (isWpsDocument(z)) {
                makeRowsUnsplittable(cur)?.let { cur = it; notes.add("kept table rows whole on a page (WPS)") }
            }
            if (notes.isEmpty()) return@use FixupResult(src, false, "nothing to fix")
            val fixed = cur

            workDir.mkdirs()
            val out = File(workDir, "fixed_" + src.name)
            ZipOutputStream(FileOutputStream(out).buffered()).use { zos ->
                val en = z.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    val ne = ZipEntry(e.name)
                    if (e.time != -1L) ne.time = e.time
                    ne.method = ZipEntry.DEFLATED
                    zos.putNextEntry(ne)
                    if (!e.isDirectory) {
                        if (e.name == DOC_XML) {
                            zos.write(fixed.toByteArray(Charsets.UTF_8))
                        } else {
                            z.getInputStream(e).use { it.copyTo(zos) }
                        }
                    }
                    zos.closeEntry()
                }
            }
            FixupResult(out, true, notes.joinToString("; "))
        }
    }

    private val PAGE_BREAK = Regex("""<w:br(?=[^>]*\sw:type="page")[^>]*?(?:/>|>\s*</w:br>)""")
    private val TEXT_RUN = Regex("""<w:t(?:\s[^>]*)?>([^<]*)</w:t>""")
    private val NOT_BLANK_MARKERS = listOf(
        "<w:drawing", "</w:drawing", "<w:pict", "</w:pict", "<w:object", "<mc:", "</mc:", "<w:txbxContent",
        "</w:txbxContent", "<w:fldChar", "<w:fldSimple", "<w:instrText", "<w:footnoteReference",
        "<w:endnoteReference", "<w:sym", "<w:sectPr", "</w:sectPr", "<w:ptab", "<w:tbl", "</w:tbl",
    )

    /**
     * Returns the document.xml text with page breaks removed from the empty paragraphs at the very end of the body,
     * or null when there is nothing to change. Pure function, no Android dependencies.
     */
    internal fun stripTrailingPageBreaks(xml: String): String? {
        val bodyEnd = xml.lastIndexOf("</w:body>")
        if (bodyEnd < 0) return null
        val sectClose = xml.lastIndexOf("</w:sectPr>", bodyEnd)
        if (sectClose < 0 || xml.substring(sectClose + "</w:sectPr>".length, bodyEnd).isNotBlank()) return null
        val sectStart = xml.lastIndexOf("<w:sectPr", sectClose)
        if (sectStart < 0) return null
        val c = xml.getOrNull(sectStart + "<w:sectPr".length)
        if (c != ' ' && c != '>') return null // self-closing or <w:sectPrChange>: leave the document alone
        val bodyStart = xml.indexOf("<w:body>")
        if (bodyStart < 0 || sectStart < bodyStart) return null

        var cursor = sectStart
        var tailStart = -1
        var hitContent = false
        var count = 0
        while (count < MAX_TRAILING_PARAGRAPHS) {
            var e = cursor
            while (e > 0 && xml[e - 1].isWhitespace()) e--
            if (e <= bodyStart + "<w:body>".length) break // reached the start of the body: only blank paragraphs
            val start: Int
            if (xml.regionMatches(e - 6, "<w:p/>", 0, 6)) {
                start = e - 6
            } else if (xml.regionMatches(e - 6, "</w:p>", 0, 6)) {
                // search from before the closing tag, so a paragraph that starts exactly at e is not picked up
                val s = maxOf(xml.lastIndexOf("<w:p>", e - 7), xml.lastIndexOf("<w:p ", e - 7))
                if (s < bodyStart) break
                val seg = xml.substring(s, e)
                if (seg.length > 6000) { hitContent = true; break }
                if (NOT_BLANK_MARKERS.any { seg.contains(it) }) { hitContent = true; break }
                if (TEXT_RUN.findAll(seg).any { it.groupValues[1].isNotBlank() }) { hitContent = true; break }
                if (seg.indexOf("<w:p>", 1) >= 0 || seg.indexOf("<w:p ", 1) >= 0) { hitContent = true; break }
                start = s
            } else {
                hitContent = true // a table or other block-level element: stop here
                break
            }
            tailStart = start
            cursor = start
            count++
        }
        if (!hitContent || tailStart < 0) return null

        val tail = xml.substring(tailStart, sectStart)
        val newTail = PAGE_BREAK.replace(tail, "")
        if (newTail == tail) return null
        return xml.substring(0, tailStart) + newTail + xml.substring(sectStart)
    }

    private const val EMPTY_TXBX = "<wps:txbx><w:txbxContent><w:p/></w:txbxContent></wps:txbx>"
    private val ANCHOR = Regex("""<wp:anchor\b.*?</wp:anchor>""", RegexOption.DOT_MATCHES_ALL)
    private val RECT_GEOMETRY = Regex("""<a:prstGeom\s+prst="(?:rect|roundRect)(?=")""")

    /**
     * Adds an empty text box to anchored rectangles that have none, when the document contains at least one text box.
     * Returns null when nothing changed. Pure function, no Android dependencies.
     */
    internal fun addEmptyTextBoxToPlainShapes(xml: String): String? {
        if (!xml.contains("<wps:txbx>")) return null
        var changed = false
        val out = ANCHOR.replace(xml) { m ->
            val b = m.value
            val body = b.indexOf("<wps:bodyPr")
            if (body < 0 || !b.contains("<wps:wsp") || b.contains("<wps:txbx") || b.contains("<wps:linkedTxbx")) {
                b
            } else if (!RECT_GEOMETRY.containsMatchIn(b.substring(0, body))) {
                b
            } else {
                changed = true
                b.substring(0, body) + EMPTY_TXBX + b.substring(body)
            }
        }
        return if (changed) out else null
    }

    private fun isWpsDocument(z: ZipFile): Boolean {
        val e = z.getEntry("docProps/app.xml") ?: return false
        if (e.size > 65536) return false
        val app = z.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
        return Regex("""<Application>[^<]*WPS""", RegexOption.IGNORE_CASE).containsMatchIn(app)
    }

    // A row with no row properties: <w:tr ...>, an optional <w:tblPrEx>, and then straight into the first cell.
    private val ROW_WITHOUT_PROPS =
        Regex("""(<w:tr(?:\s[^>]*)?>(?:<w:tblPrEx>(?:(?!</w:tblPrEx>).)*</w:tblPrEx>)?)(?=<w:tc[\s>/])""", RegexOption.DOT_MATCHES_ALL)
    private val ROW_PROPS = Regex("""<w:trPr>(.*?)</w:trPr>""", RegexOption.DOT_MATCHES_ALL)

    /** Marks every table row `cantSplit`. Returns null when nothing changed. Pure function, no Android dependencies. */
    internal fun makeRowsUnsplittable(xml: String): String? {
        if (!xml.contains("<w:tr")) return null
        var changed = false
        var cur = ROW_WITHOUT_PROPS.replace(xml) { m ->
            changed = true
            m.groupValues[1] + "<w:trPr><w:cantSplit/></w:trPr>"
        }
        cur = ROW_PROPS.replace(cur) { m ->
            if (m.groupValues[1].contains("<w:cantSplit")) {
                m.value
            } else {
                changed = true
                "<w:trPr><w:cantSplit/>" + m.groupValues[1] + "</w:trPr>"
            }
        }
        if (cur.contains("<w:trPr/>")) {
            changed = true
            cur = cur.replace("<w:trPr/>", "<w:trPr><w:cantSplit/></w:trPr>")
        }
        return if (changed) cur else null
    }
}
