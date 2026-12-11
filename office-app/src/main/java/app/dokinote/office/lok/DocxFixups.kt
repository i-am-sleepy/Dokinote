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
        // Plain indexOf scanning: a regex over the whole document took seconds on the phone (see 0.4.3 notes).
        val n = xml.length
        var changed = false
        var sb: StringBuilder? = null
        var pos = 0
        var i = xml.indexOf("<wp:anchor")
        while (i >= 0) {
            val q = i + "<wp:anchor".length
            if (q < n && (Character.isLetterOrDigit(xml[q]) || xml[q] == '_')) { // not the same word: no \b
                i = xml.indexOf("<wp:anchor", i + 1)
                continue
            }
            val close = xml.indexOf("</wp:anchor>", q)
            if (close < 0) break
            val end = close + "</wp:anchor>".length
            val b = xml.substring(i, end)
            val body = b.indexOf("<wps:bodyPr")
            if (body >= 0 && b.contains("<wps:wsp") && !b.contains("<wps:txbx") && !b.contains("<wps:linkedTxbx") &&
                RECT_GEOMETRY.containsMatchIn(b.substring(0, body))
            ) {
                changed = true
                val o = sb ?: StringBuilder(n + 4096).also { sb = it }
                o.append(xml, pos, i).append(b, 0, body).append(EMPTY_TXBX).append(b, body, b.length)
                pos = end
            }
            i = xml.indexOf("<wp:anchor", end)
        }
        if (!changed) return null
        return sb!!.append(xml, pos, n).toString()
    }

    private fun isWpsDocument(z: ZipFile): Boolean {
        val e = z.getEntry("docProps/app.xml") ?: return false
        if (e.size > 65536) return false
        val app = z.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
        return Regex("""<Application>[^<]*WPS""", RegexOption.IGNORE_CASE).containsMatchIn(app)
    }

    private fun isWs(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'

    /** Index of the first [needle] that lies completely inside [from, limit), or -1. For short ranges only. */
    private fun indexIn(s: String, needle: String, from: Int, limit: Int): Int {
        val last = minOf(limit, s.length) - needle.length
        val c0 = needle[0]
        var i = from
        while (i <= last) {
            i = s.indexOf(c0, i)
            if (i < 0 || i > last) return -1
            if (s.startsWith(needle, i)) return i
            i++
        }
        return -1
    }

    private fun tcFollows(xml: String, q: Int): Boolean {
        if (!xml.startsWith("<w:tc", q)) return false
        val c = xml.getOrNull(q + 5) ?: return false
        return isWs(c) || c == '>' || c == '/'
    }

    /**
     * Marks every table row `cantSplit`. Returns null when nothing changed. Pure function, no Android dependencies.
     * Written with indexOf scanning (the first version used two regexes over the whole document, which took seconds on
     * the phone); the result is identical, which the desktop test checks against the regex version.
     */
    internal fun makeRowsUnsplittable(xml: String): String? {
        if (!xml.contains("<w:tr")) return null
        var changed = false
        val n = xml.length

        // Pass 1: a row with no row properties gets <w:trPr><w:cantSplit/></w:trPr> right after its start tag
        // (and its optional <w:tblPrEx>), when the first cell follows.
        var cur = xml
        run {
            var sb: StringBuilder? = null
            var pos = 0
            var i = xml.indexOf("<w:tr")
            while (i >= 0) {
                val p = i + 5
                var tagEnd = -1
                if (p < n) {
                    val c = xml[p]
                    if (c == '>') tagEnd = p else if (isWs(c)) tagEnd = xml.indexOf('>', p + 1)
                }
                var groupEnd = -1
                if (tagEnd >= 0) {
                    val g = tagEnd + 1
                    if (xml.startsWith("<w:tblPrEx>", g)) {
                        val close = xml.indexOf("</w:tblPrEx>", g + "<w:tblPrEx>".length)
                        if (close >= 0 && tcFollows(xml, close + "</w:tblPrEx>".length)) groupEnd = close + "</w:tblPrEx>".length
                    } else if (tcFollows(xml, g)) {
                        groupEnd = g
                    }
                }
                if (groupEnd >= 0) {
                    changed = true
                    val o = sb ?: StringBuilder(n + 4096).also { sb = it }
                    o.append(xml, pos, groupEnd).append("<w:trPr><w:cantSplit/></w:trPr>")
                    pos = groupEnd
                    i = xml.indexOf("<w:tr", groupEnd)
                } else {
                    i = xml.indexOf("<w:tr", i + 1)
                }
            }
            if (sb != null) cur = sb!!.append(xml, pos, n).toString()
        }

        // Pass 2: existing row properties get <w:cantSplit/> unless they already have it.
        run {
            val m = cur.length
            var sb: StringBuilder? = null
            var pos = 0
            var i = cur.indexOf("<w:trPr>")
            while (i >= 0) {
                val inner = i + "<w:trPr>".length
                val end = cur.indexOf("</w:trPr>", inner)
                if (end < 0) break
                if (indexIn(cur, "<w:cantSplit", inner, end) < 0) {
                    changed = true
                    val o = sb ?: StringBuilder(m + 4096).also { sb = it }
                    o.append(cur, pos, inner).append("<w:cantSplit/>")
                    pos = inner
                }
                i = cur.indexOf("<w:trPr>", end + "</w:trPr>".length)
            }
            if (sb != null) cur = sb!!.append(cur, pos, m).toString()
        }
        if (cur.contains("<w:trPr/>")) {
            changed = true
            cur = cur.replace("<w:trPr/>", "<w:trPr><w:cantSplit/></w:trPr>")
        }
        return if (changed) cur else null
    }

    private val ABSTRACT_NUM = Regex("""<w:abstractNum\b[^>]*w:abstractNumId="(\d+)"[^>]*>(.*?)</w:abstractNum>""", RegexOption.DOT_MATCHES_ALL)
    private val LVL0 = Regex("""<w:lvl\b[^>]*w:ilvl="0"[^>]*>(.*?)</w:lvl>""", RegexOption.DOT_MATCHES_ALL)
    private val NUM_FMT = Regex("""<w:numFmt w:val="(\w+)"""")
    private val NUM_START = Regex("""<w:start w:val="(\d+)"""")
    private val NUM_DEF = Regex("""<w:num\b[^>]*w:numId="(\d+)"[^>]*>(.*?)</w:num>""", RegexOption.DOT_MATCHES_ALL)
    private val ABSTRACT_REF = Regex("""<w:abstractNumId w:val="(\d+)"""")
    private val START_OVERRIDE = Regex("""<w:lvlOverride w:ilvl="0">\s*<w:startOverride w:val="(\d+)"""")

    /** Paragraph spans of the main text, without text-box paragraphs and without mc:Fallback copies. */
    private fun bodyParagraphs(xml: String): List<IntRange> {
        val res = ArrayList<IntRange>()
        val stack = ArrayList<Int>()
        var tx = 0
        var fb = 0
        val n = xml.length
        var i = xml.indexOf('<')
        while (i >= 0) {
            var p = i + 1
            val closing = p < n && xml[p] == '/'
            if (closing) p++
            val kind: Int
            val nameEnd: Int
            if (xml.startsWith("w:p", p)) { kind = 0; nameEnd = p + 3 }
            else if (xml.startsWith("w:txbxContent", p)) { kind = 1; nameEnd = p + 13 }
            else if (xml.startsWith("mc:Fallback", p)) { kind = 2; nameEnd = p + 11 }
            else { i = xml.indexOf('<', i + 1); continue }
            val after = xml.getOrNull(nameEnd)
            if (after == null || !(isWs(after) || after == '>' || after == '/')) { i = xml.indexOf('<', i + 1); continue }
            val gt = xml.indexOf('>', nameEnd)
            if (gt < 0) break
            val selfClosing = xml[gt - 1] == '/'
            when (kind) {
                2 -> { if (closing) fb-- else if (!selfClosing) fb++ }
                1 -> { if (closing) tx-- else if (!selfClosing) tx++ }
                else -> {
                    if (closing) {
                        if (stack.isNotEmpty()) {
                            val st = stack.removeAt(stack.size - 1)
                            if (tx == 0 && fb == 0) res.add(st until gt + 1)
                        }
                    } else if (selfClosing) {
                        if (tx == 0 && fb == 0) res.add(i until gt + 1)
                    } else {
                        stack.add(i)
                    }
                }
            }
            i = xml.indexOf('<', gt + 1)
        }
        res.sortBy { it.first }
        return res
    }

    private class NumPara(val span: IntRange, val numId: String, val ilvl: Int, val npStart: Int, val npEnd: Int)

    /** First run of digits after [prefix] (and followed by a quote) that lies inside [from, limit). */
    private fun digitsAfter(xml: String, prefix: String, from: Int, limit: Int): String? {
        var f = from
        while (true) {
            val p = indexIn(xml, prefix, f, limit)
            if (p < 0) return null
            val ds = p + prefix.length
            var q = ds
            while (q < limit && xml[q] in '0'..'9') q++
            if (q > ds && q < limit && xml[q] == '"') return xml.substring(ds, q)
            f = p + 1
        }
    }

    /**
     * The list (numId, level) a body paragraph belongs to, read from its own `<w:pPr><w:numPr>` (a nested text-box
     * paragraph has its own properties, which must not count), or null. Scans only inside the paragraph.
     */
    private fun numberingOf(xml: String, span: IntRange): NumPara? {
        val s = span.first
        val end = span.last + 1
        if (!xml.startsWith("<w:p", s)) return null
        val c = xml.getOrNull(s + 4) ?: return null
        val tagEnd = if (c == '>') s + 4 else if (isWs(c)) xml.indexOf('>', s + 5) else return null
        if (tagEnd < 0 || tagEnd >= end) return null
        var k = tagEnd + 1
        while (k < end && isWs(xml[k])) k++
        if (!xml.startsWith("<w:pPr>", k) || k + 7 > end) return null
        val cs = k + 7
        val ce = indexIn(xml, "</w:pPr>", cs, end)
        if (ce < 0) return null
        val a = indexIn(xml, "<w:numPr>", cs, ce)
        if (a < 0) return null
        val b = indexIn(xml, "</w:numPr>", a + 9, ce)
        if (b < 0) return null
        val id = digitsAfter(xml, "<w:numId w:val=\"", a + 9, b) ?: return null
        val lvl = digitsAfter(xml, "<w:ilvl w:val=\"", a + 9, b)?.toInt() ?: 0
        return NumPara(span, id, lvl, a, b + "</w:numPr>".length)
    }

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
        for (span in bodyParagraphs(doc)) items.add(numberingOf(doc, span))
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
        class Rep(val para: NumPara, val oldId: String, val newId: Int)
        val reps = ArrayList<Rep>()
        for ((k, g) in groups.withIndex()) {
            val newId = maxId + 1 + k
            newNums.append("<w:num w:numId=\"").append(newId).append("\"><w:abstractNumId w:val=\"")
                .append(nums[g.numId]!!.abstractId).append("\"/><w:lvlOverride w:ilvl=\"0\"><w:startOverride w:val=\"")
                .append(g.start).append("\"/></w:lvlOverride></w:num>")
            for (pp in g.paras) reps.add(Rep(pp, g.numId, newId))
        }
        // One pass over the document: only each paragraph's <w:numPr> block is replaced (editing a multi-MB
        // StringBuilder once per paragraph was quadratic).
        val sb = StringBuilder(doc.length + reps.size * 8)
        var pos = 0
        for (r in reps.sortedBy { it.para.npStart }) {
            sb.append(doc, pos, r.para.npStart)
            val np = doc.substring(r.para.npStart, r.para.npEnd)
            sb.append(np.replaceFirst("<w:numId w:val=\"" + r.oldId + "\"", "<w:numId w:val=\"" + r.newId + "\""))
            pos = r.para.npEnd
        }
        sb.append(doc, pos, doc.length)
        var at = numbering.lastIndexOf("<w:numIdMacAtCleanup")
        if (at < 0) at = numbering.lastIndexOf("</w:numbering>")
        if (at < 0) return null
        return Pair(sb.toString(), numbering.substring(0, at) + newNums + numbering.substring(at))
    }
}
