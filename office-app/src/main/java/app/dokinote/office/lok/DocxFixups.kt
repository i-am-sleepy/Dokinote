package app.dokinote.office.lok

import java.io.File
import java.io.FileOutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** What [DocxFixups.prepare] did, and the file that should be handed to LibreOffice. */
class FixupResult(
    val file: File,
    val changed: Boolean,
    val note: String,
    /** Where the time went, for the status line; empty when nothing was done. */
    val detail: String = "",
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
 *
 * Fixup 4: numbered lists continue like in Word and WPS. A list (one `w:numId`) that is interrupted by other content
 * keeps counting in Word/WPS, but LibreOffice restarts or mis-continues it in some table layouts (MRCP.docx: the four
 * High Yield boxes read 1-3, 4-7, 8-12, 13-16 in the original and 1-3, 4-7, 4-8, 5-8 in LibreOffice). Every later group of
 * paragraphs of a numbered list (level 0 only) gets its own list instance with an explicit start value, computed the way
 * Word counts. Verified on desktop 24.2: the numbers match the original.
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
        val tStart = System.nanoTime()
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
            var numberingXml: String? = null
            val ne = z.getEntry("word/numbering.xml")
            if (ne != null && ne.size < MAX_DOC_XML_BYTES) {
                val numXml = z.getInputStream(ne).use { String(it.readBytes(), Charsets.UTF_8) }
                continueLists(cur, numXml)?.let { (d2, n2) ->
                    cur = d2; numberingXml = n2; notes.add("numbered lists continue like in Word")
                }
            }
            val tEdited = System.nanoTime()
            if (notes.isEmpty()) return@use FixupResult(src, false, "nothing to fix", "read+checks %.0f ms".format((tEdited - tStart) / 1e6))
            val fixed = cur
            val fixedNumbering = numberingXml

            workDir.mkdirs()
            val out = File(workDir, "fixed_" + src.name)
            ZipOutputStream(FileOutputStream(out).buffered(256 * 1024)).use { zos ->
                // The copy is read once by LibreOffice and thrown away, so size does not matter but time does:
                // fastest deflate level for the parts we rewrite, and pictures (already compressed) are copied
                // uncompressed instead of being deflated again for nothing.
                zos.setLevel(Deflater.BEST_SPEED)
                val en = z.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    val ne = ZipEntry(e.name)
                    if (e.time != -1L) ne.time = e.time
                    val untouched = e.name != DOC_XML && !(e.name == "word/numbering.xml" && fixedNumbering != null)
                    if (untouched && !e.isDirectory && e.size >= 0 && e.crc != -1L && (e.method == ZipEntry.STORED || isPicture(e.name))) {
                        ne.method = ZipEntry.STORED
                        ne.size = e.size
                        ne.compressedSize = e.size
                        ne.crc = e.crc
                    } else {
                        ne.method = ZipEntry.DEFLATED
                    }
                    zos.putNextEntry(ne)
                    if (!e.isDirectory) {
                        if (e.name == DOC_XML) {
                            zos.write(fixed.toByteArray(Charsets.UTF_8))
                        } else if (e.name == "word/numbering.xml" && fixedNumbering != null) {
                            zos.write(fixedNumbering.toByteArray(Charsets.UTF_8))
                        } else {
                            z.getInputStream(e).use { it.copyTo(zos) }
                        }
                    }
                    zos.closeEntry()
                }
            }
            val tWritten = System.nanoTime()
            FixupResult(
                out, true, notes.joinToString("; "),
                "read+edit %.0f ms, rewrite %.0f ms".format((tEdited - tStart) / 1e6, (tWritten - tEdited) / 1e6),
            )
        }
    }

    private fun isPicture(name: String): Boolean {
        val n = name.lowercase()
        return n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".gif") || n.endsWith(".webp")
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

    private val BODY_TAGS = Regex("""<(/?)(w:p|w:txbxContent|mc:Fallback)(?=[\s>/])([^>]*)>""")
    private val ABSTRACT_NUM = Regex("""<w:abstractNum\b[^>]*w:abstractNumId="(\d+)"[^>]*>(.*?)</w:abstractNum>""", RegexOption.DOT_MATCHES_ALL)
    private val LVL0 = Regex("""<w:lvl\b[^>]*w:ilvl="0"[^>]*>(.*?)</w:lvl>""", RegexOption.DOT_MATCHES_ALL)
    private val NUM_FMT = Regex("""<w:numFmt w:val="(\w+)"""")
    private val NUM_START = Regex("""<w:start w:val="(\d+)"""")
    private val NUM_DEF = Regex("""<w:num\b[^>]*w:numId="(\d+)"[^>]*>(.*?)</w:num>""", RegexOption.DOT_MATCHES_ALL)
    private val ABSTRACT_REF = Regex("""<w:abstractNumId w:val="(\d+)"""")
    private val START_OVERRIDE = Regex("""<w:lvlOverride w:ilvl="0">\s*<w:startOverride w:val="(\d+)"""")
    // the paragraph's own properties come first; a nested text-box paragraph has its own, which must not count
    private val PPR = Regex("""^<w:p(?:\s[^>]*)?>\s*<w:pPr>(.*?)</w:pPr>""", RegexOption.DOT_MATCHES_ALL)
    private val NUM_PR = Regex("""<w:numPr>(.*?)</w:numPr>""", RegexOption.DOT_MATCHES_ALL)
    private val NUM_ID = Regex("""<w:numId w:val="(\d+)"""")
    private val ILVL = Regex("""<w:ilvl w:val="(\d+)"""")

    /** Paragraph spans of the main text, without text-box paragraphs and without mc:Fallback copies. */
    private fun bodyParagraphs(xml: String): List<IntRange> {
        val res = ArrayList<IntRange>()
        val stack = ArrayList<Int>()
        var tx = 0
        var fb = 0
        for (m in BODY_TAGS.findAll(xml)) {
            val closing = m.groupValues[1] == "/"
            val selfClosing = m.value.endsWith("/>")
            when (m.groupValues[2]) {
                "mc:Fallback" -> { if (closing) fb-- else if (!selfClosing) fb++ }
                "w:txbxContent" -> { if (closing) tx-- else if (!selfClosing) tx++ }
                else -> {
                    if (closing) {
                        if (stack.isNotEmpty()) {
                            val st = stack.removeAt(stack.size - 1)
                            if (tx == 0 && fb == 0) res.add(st until m.range.last + 1)
                        }
                    } else if (selfClosing) {
                        if (tx == 0 && fb == 0) res.add(m.range.first until m.range.last + 1)
                    } else {
                        stack.add(m.range.first)
                    }
                }
            }
        }
        res.sortBy { it.first }
        return res
    }

    private class NumPara(val span: IntRange, val numId: String, val ilvl: Int)

    /**
     * Returns the new (document.xml, numbering.xml), or null when no list needs a new start value.
     * Pure function, no Android dependencies.
     */
    internal fun continueLists(doc: String, numbering: String): Pair<String, String>? {
        if (!doc.contains("<w:numPr>") || !numbering.contains("<w:num ")) return null
        val abstractInfo = HashMap<String, Pair<String?, Int>>()
        for (m in ABSTRACT_NUM.findAll(numbering)) {
            val lv = LVL0.find(m.groupValues[2])
            val fmt = lv?.let { NUM_FMT.find(it.groupValues[1])?.groupValues?.get(1) }
            val st = lv?.let { NUM_START.find(it.groupValues[1])?.groupValues?.get(1)?.toInt() } ?: 1
            abstractInfo[m.groupValues[1]] = Pair(fmt, st)
        }
        class NumInfo(val abstractId: String, val fmt: String?, val start: Int)
        val nums = HashMap<String, NumInfo>()
        for (m in NUM_DEF.findAll(numbering)) {
            val a = ABSTRACT_REF.find(m.groupValues[2]) ?: continue
            val ov = START_OVERRIDE.find(m.groupValues[2])?.groupValues?.get(1)?.toInt()
            val (fmt, st) = abstractInfo[a.groupValues[1]] ?: Pair(null, 1)
            nums[m.groupValues[1]] = NumInfo(a.groupValues[1], fmt, ov ?: st)
        }
        if (nums.isEmpty()) return null

        val items = ArrayList<NumPara?>()
        for (span in bodyParagraphs(doc)) {
            val p = doc.substring(span.first, span.last + 1)
            val ppr = PPR.find(p)
            val np = ppr?.let { NUM_PR.find(it.groupValues[1]) }
            val id = np?.let { NUM_ID.find(it.groupValues[1])?.groupValues?.get(1) }
            if (id == null) items.add(null)
            else items.add(NumPara(span, id, np.let { ILVL.find(it.groupValues[1])?.groupValues?.get(1)?.toInt() } ?: 0))
        }
        val counters = HashMap<String, Int>()
        class Group(val numId: String, val start: Int, val paras: List<NumPara>)
        val groups = ArrayList<Group>()
        var i = 0
        while (i < items.size) {
            val first = items[i]
            if (first == null) { i++; continue }
            var j = i
            val grp = ArrayList<NumPara>()
            while (j < items.size && items[j] != null && items[j]!!.numId == first.numId) { grp.add(items[j]!!); j++ }
            val info = nums[first.numId]
            if (info != null && info.fmt != null && info.fmt != "bullet" && info.fmt != "none") {
                val done = counters[first.numId] ?: 0
                if (done > 0 && grp.all { it.ilvl == 0 }) groups.add(Group(first.numId, info.start + done, grp))
                counters[first.numId] = done + grp.count { it.ilvl == 0 }
            }
            i = j
        }
        if (groups.isEmpty()) return null

        val maxId = nums.keys.maxOf { it.toInt() }
        val newNums = StringBuilder()
        class Rep(val span: IntRange, val oldId: String, val newId: Int)
        val reps = ArrayList<Rep>()
        for ((k, g) in groups.withIndex()) {
            val newId = maxId + 1 + k
            newNums.append("<w:num w:numId=\"").append(newId).append("\"><w:abstractNumId w:val=\"")
                .append(nums[g.numId]!!.abstractId).append("\"/><w:lvlOverride w:ilvl=\"0\"><w:startOverride w:val=\"")
                .append(g.start).append("\"/></w:lvlOverride></w:num>")
            for (pp in g.paras) reps.add(Rep(pp.span, g.numId, newId))
        }
        val sb = StringBuilder(doc)
        for (r in reps.sortedByDescending { it.span.first }) {
            val p = sb.substring(r.span.first, r.span.last + 1)
            val np = NUM_PR.find(p) ?: continue
            val replaced = np.value.replaceFirst("<w:numId w:val=\"" + r.oldId + "\"", "<w:numId w:val=\"" + r.newId + "\"")
            val newP = p.substring(0, np.range.first) + replaced + p.substring(np.range.last + 1)
            sb.replace(r.span.first, r.span.last + 1, newP)
        }
        var at = numbering.lastIndexOf("<w:numIdMacAtCleanup")
        if (at < 0) at = numbering.lastIndexOf("</w:numbering>")
        if (at < 0) return null
        return Pair(sb.toString(), numbering.substring(0, at) + newNums + numbering.substring(at))
    }
}
