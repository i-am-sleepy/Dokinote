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
            val fixed = stripTrailingPageBreaks(xml) ?: return@use FixupResult(src, false, "nothing to fix")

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
            FixupResult(out, true, "removed trailing page break")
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
}
