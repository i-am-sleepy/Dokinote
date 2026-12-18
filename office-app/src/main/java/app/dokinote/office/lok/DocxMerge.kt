package app.dokinote.office.lok

import java.io.File
import java.io.StringReader
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/**
 * Non-destructive save (layer L3 of docs/OFFICE_COMPAT_LAYER.md): keep the ORIGINAL package as the source of truth and
 * merge only what the user changed into it, instead of trusting LibreOffice's own export, which drops what it does not
 * model (WPS data, paragraph ids, drawing data, settings, theme ...).
 *
 *  - B0 = LibreOffice's export of the document right after it was loaded (before any edit)
 *  - B1 = LibreOffice's export of the edited document
 *  Both come from the same exporter, so whatever LibreOffice loses is lost in both and cancels in the comparison.
 *  Paragraphs that are identical in B0 and B1 stay byte-identical from the original. Changed paragraphs are patched
 *  into the original paragraph (text, tabs, line breaks, bold/italic/underline); paragraphs the user added, split,
 *  merged or deleted are rebuilt from the neighbouring original paragraph's properties.
 *
 *  On any doubt the merge refuses (Result.ok == false) and the caller keeps LibreOffice's export with a warning:
 *  changed tables/sections/shapes, changed styles, numbering, media or any other part, paragraph property changes,
 *  paragraphs that cannot be matched to the original, run structures it does not understand.
 */
object DocxMerge {
    class Result(
        val ok: Boolean,
        val note: String,
        val patched: Int = 0,
        val inserted: Int = 0,
        val deleted: Int = 0,
    )

    internal class Outcome(val xml: String?, val note: String, val patched: Int = 0, val inserted: Int = 0, val deleted: Int = 0, val numbering: String? = null)

    private const val DOC = "word/document.xml"
    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    private const val T_DRAWING = '\uE000'
    private const val T_PAGEBREAK = '\uE001'
    private const val T_OTHER = '\uE002'

    // ---------------------------------------------------------------- package level

    /** Writes the merged package to [out]. The three inputs are only read. */
    fun merge(original: File, b0: File, b1: File, out: File): Result {
        try {
            ZipFile(original).use { zo ->
                ZipFile(b0).use { z0 ->
                    ZipFile(b1).use { z1 ->
                        val n0 = z0.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toSet()
                        val n1 = z1.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toSet()
                        if (n0 != n1) return Result(false, "parts differ between before and after")
                        var fontAdds: List<String> = emptyList()
                        for (n in n0) {
                            if (n == NUMBERING) continue // list definitions are carried by NumberingMerge, only where a paragraph uses them
                            if (n == DOC || n.startsWith("docProps/")) continue
                            val a = z0.getInputStream(z0.getEntry(n)).use { it.readBytes() }
                            val b = z1.getInputStream(z1.getEntry(n)).use { it.readBytes() }
                            if (!a.contentEquals(b)) {
                                // Using a new font makes LibreOffice add it to the font table: carry just those entries.
                                if (n == FONT_TABLE) fontAdds = fontTableAdditions(String(a, Charsets.UTF_8), String(b, Charsets.UTF_8)) ?: return Result(false, "part changed: $n")
                                else if (n == STYLES && stylesOnlyAdded(String(a, Charsets.UTF_8), String(b, Charsets.UTF_8))) continue // LibreOffice lists its own helper styles (Bullets, Numbering Symbols ...)
                                else return Result(false, "part changed: $n")
                            }
                        }
                        val eo = zo.getEntry(DOC) ?: return Result(false, "no $DOC in the original")
                        val xo = zo.getInputStream(eo).use { String(it.readBytes(), Charsets.UTF_8) }
                        val x0 = z0.getInputStream(z0.getEntry(DOC)).use { String(it.readBytes(), Charsets.UTF_8) }
                        val x1 = z1.getInputStream(z1.getEntry(DOC)).use { String(it.readBytes(), Charsets.UTF_8) }
                        val text = { z: ZipFile -> z.getEntry(NUMBERING)?.let { e -> z.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) } } }
                        val nmerge = NumberingMerge(text(zo), text(z0), text(z1))
                        val r = mergeXml(xo, x0, x1, nmerge)
                        val merged = r.xml ?: return Result(false, r.note)
                        out.parentFile?.mkdirs()
                        ZipOutputStream(out.outputStream().buffered(256 * 1024)).use { zos ->
                            zos.setLevel(java.util.zip.Deflater.BEST_SPEED) // speed matters here, not the last few percent of size
                            val en = zo.entries()
                            while (en.hasMoreElements()) {
                                val e = en.nextElement()
                                val ne = ZipEntry(e.name)
                                if (e.time != -1L) ne.time = e.time
                                zos.putNextEntry(ne)
                                if (!e.isDirectory) {
                                    if (e.name == DOC) zos.write(merged.toByteArray(Charsets.UTF_8))
                                    else if (e.name == NUMBERING && r.numbering != null) zos.write(r.numbering.toByteArray(Charsets.UTF_8))
                                    else if (e.name == FONT_TABLE && fontAdds.isNotEmpty()) {
                                        val ft = zo.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
                                        zos.write(addFontEntries(ft, fontAdds).toByteArray(Charsets.UTF_8))
                                    } else zo.getInputStream(e).use { it.copyTo(zos) }
                                }
                                zos.closeEntry()
                            }
                        }
                        return Result(true, r.note, r.patched, r.inserted, r.deleted)
                    }
                }
            }
        } catch (t: Throwable) {
            return Result(false, "merge failed: $t")
        }
    }

    private const val FONT_TABLE = "word/fontTable.xml"
    private const val NUMBERING = "word/numbering.xml"
    private const val STYLES = "word/styles.xml"

    /** The `<w:style ...>...</w:style>` elements of a styles part by styleId. */
    private fun styleEntries(x: String): LinkedHashMap<String, String> {
        val m = LinkedHashMap<String, String>()
        var i = x.indexOf("<w:style ")
        while (i >= 0) {
            val end = x.indexOf("</w:style>", i)
            if (end < 0) return m
            val tag = x.substring(i, x.indexOf('>', i))
            val k = tag.indexOf("w:styleId=\"")
            if (k >= 0) m[tag.substring(k + 11, tag.indexOf('"', k + 11))] = x.substring(i, end + "</w:style>".length)
            i = x.indexOf("<w:style ", end)
        }
        return m
    }

    /**
     * True when B1's styles part only ADDS styles to B0's (nothing existing changed, nothing removed, the rest of the part
     * equal). The added styles are not copied: nothing the editor writes into the document refers to them.
     */
    internal fun stylesOnlyAdded(b0: String, b1: String): Boolean {
        val e0 = styleEntries(b0)
        val e1 = styleEntries(b1)
        for ((id, xml) in e0) if (e1[id] != xml) return false
        val strip = { t: String -> Regex("<w:style [^>]*>.*?</w:style>", RegexOption.DOT_MATCHES_ALL).replace(t, "") }
        return strip(b0) == strip(b1)
    }

    /** The `<w:font w:name="...">...</w:font>` entries of a font table, by lower-case name, in order. */
    private fun fontEntries(x: String): LinkedHashMap<String, String> {
        val m = LinkedHashMap<String, String>()
        var i = x.indexOf("<w:font ")
        while (i >= 0) {
            val gt = x.indexOf('>', i)
            if (gt < 0) break
            val end = if (x[gt - 1] == '/') gt + 1 else x.indexOf("</w:font>", gt).let { if (it < 0) return m else it + "</w:font>".length }
            val tag = x.substring(i, gt)
            val k = tag.indexOf("w:name=\"")
            if (k >= 0) {
                val q = tag.indexOf('"', k + 8)
                if (q > k) m[tag.substring(k + 8, q).lowercase()] = x.substring(i, end)
            }
            i = x.indexOf("<w:font ", end)
        }
        return m
    }

    /**
     * The entries B1's font table has and B0's lacks. Changes inside an existing entry (LibreOffice rewrites the charset
     * hint of a font it just used) are only hints for the reader and are ignored: the original keeps its own entry.
     */
    internal fun fontTableAdditions(b0: String, b1: String): List<String>? {
        val e0 = fontEntries(b0)
        val e1 = fontEntries(b1)
        if (e1.isEmpty() && e0.isNotEmpty()) return null // not a font table we understand
        return e1.filter { it.key !in e0 }.values.toList()
    }

    /** Adds the entries the original's font table does not have yet, before its closing tag. */
    internal fun addFontEntries(original: String, entries: List<String>): String {
        val have = fontEntries(original).keys
        val add = entries.filter { e ->
            val k = e.indexOf("w:name=\"")
            val q = if (k >= 0) e.indexOf('"', k + 8) else -1
            q > k && e.substring(k + 8, q).lowercase() !in have
        }
        val close = original.lastIndexOf("</w:fonts>")
        if (add.isEmpty() || close < 0) return original
        return original.substring(0, close) + add.joinToString("") + original.substring(close)
    }

    // ---------------------------------------------------------------- document.xml level

    internal class Para(val start: Int, val end: Int)

    private fun isWs(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'

    /**
     * Paragraph spans in document order, without the copies inside mc:Fallback (which LibreOffice never reads).
     * Plain indexOf scanning: the regex version needed about a second per MB on the phone (0.4.5).
     */
    internal fun scan(xml: String): List<Para> {
        val res = ArrayList<Para>()
        val stack = ArrayList<Int>()
        var fb = 0
        val n = xml.length
        var i = xml.indexOf('<')
        while (i >= 0) {
            var p = i + 1
            val closing = p < n && xml[p] == '/'
            if (closing) p++
            val isFallback: Boolean
            val nameEnd: Int
            if (xml.startsWith("w:p", p)) { isFallback = false; nameEnd = p + 3 }
            else if (xml.startsWith("mc:Fallback", p)) { isFallback = true; nameEnd = p + 11 }
            else { i = xml.indexOf('<', i + 1); continue }
            val after = xml.getOrNull(nameEnd)
            if (after == null || !(isWs(after) || after == '>' || after == '/')) { i = xml.indexOf('<', i + 1); continue }
            val gt = xml.indexOf('>', nameEnd)
            if (gt < 0) break
            val selfClosing = xml[gt - 1] == '/'
            if (isFallback) {
                if (closing) fb-- else if (!selfClosing) fb++
            } else if (fb == 0) {
                if (closing) {
                    if (stack.isNotEmpty()) res.add(Para(stack.removeAt(stack.size - 1), gt + 1))
                } else if (selfClosing) {
                    res.add(Para(i, gt + 1))
                } else {
                    stack.add(i)
                }
            }
            i = xml.indexOf('<', gt + 1)
        }
        res.sortBy { it.start }
        return res
    }

    private fun outermost(ps: List<Para>): List<Para> {
        val res = ArrayList<Para>()
        var end = -1
        for (p in ps) if (p.start >= end) { res.add(p); end = p.end }
        return res
    }

    private fun skeleton(xml: String, ps: List<Para>): String {
        val sb = StringBuilder()
        var pos = 0
        for (p in outermost(ps)) { sb.append(xml, pos, p.start).append('\u00B6'); pos = p.end }
        sb.append(xml, pos, xml.length)
        // adjacent paragraphs form one group, so adding or removing a paragraph is not a structure change
        return sb.toString().replace(Regex("(?:\u00B6\\s*)+"), "\u00B6")
    }

    private fun rootDecl(xml: String): String {
        val i = xml.indexOf("<w:document")
        val e = if (i >= 0) xml.indexOf('>', i) else -1
        if (i < 0 || e < 0) return ""
        return Regex("""xmlns(?::\w+)?="[^"]*"""").findAll(xml.substring(i, e)).joinToString(" ") { it.value }
    }

    internal fun mergeXml(o: String, b0: String, b1: String, nm: NumberingMerge? = null): Outcome {
        val po = scan(o); val p0 = scan(b0); val p1 = scan(b1)
        if (po.isEmpty() || p0.isEmpty()) return Outcome(null, "no paragraphs found")
        if (skeleton(b0, p0) != skeleton(b1, p1)) return Outcome(null, "structure changed (tables, sections or shapes)")
        val nsO = rootDecl(o); val ns0 = rootDecl(b0); val ns1 = rootDecl(b1)
        val r0 = p0.map { b0.substring(it.start, it.end) }
        val r1 = p1.map { b1.substring(it.start, it.end) }
        val listWork = nm != null && nm.usable
        var pairs01 = if (listWork) align(r0.map { maskNum(it) }, r1.map { maskNum(it) }) else align(r0, r1)
        if (nm != null && listWork) {
            // LibreOffice renumbers its lists on every export: paragraphs equal but for the list ids are the same paragraphs
            for ((i, j) in pairs01) {
                val y = numIdOf(r0[i]); val x = numIdOf(r1[j])
                if (y != null && x != null) nm.vote(y, x)
            }
            nm.settle()
            // ... unless one of them moved to another list or a list with another definition
            pairs01 = pairs01.filter { (i, j) ->
                val y = numIdOf(r0[i]); val x = numIdOf(r1[j])
                (y == null && x == null) || (y != null && x != null && nm.sameList(y, x))
            }
        }
        // hunks between B0 and B1
        class Hunk(val a: Int, val b: Int, val c: Int, val d: Int) // b0 [a,b) -> b1 [c,d)
        val hunks = ArrayList<Hunk>()
        var pi = -1; var pj = -1
        for ((i, j) in pairs01 + listOf(r0.size to r1.size)) {
            if (i - pi > 1 || j - pj > 1) hunks.add(Hunk(pi + 1, i, pj + 1, j))
            pi = i; pj = j
        }
        if (hunks.isEmpty() && !listWork) return Outcome(o, "no changes", 0, 0, 0)

        // align the original with B0 by paragraph text
        val sigO = po.map { quickSig(o.substring(it.start, it.end)) }
        val sig0 = p0.map { quickSig(b0.substring(it.start, it.end)) }
        val pairsO0 = align(sigO, sig0)
        val b0ToO = IntArray(p0.size) { -1 }
        for ((io, ib) in pairsO0) b0ToO[ib] = io
        if (nm != null && listWork) {
            // which B0 list is which original list: from the paragraphs that exist in both
            for ((io, ib) in pairsO0) {
                val a = numIdOf(o.substring(po[io].start, po[io].end))
                val b = numIdOf(b0.substring(p0[ib].start, p0[ib].end))
                if (a != null && b != null) nm.learn(b, a)
            }
            if (!nm.redefineAll()) return Outcome(null, "a list definition could not be carried")
        }
        if (hunks.isEmpty()) {
            val numOnly = nm?.result()
            return Outcome(o, if (numOnly != null) "merged: list definitions only" else "no changes", 0, 0, 0, numOnly)
        }

        class Rep(val start: Int, val end: Int, val text: String)
        val reps = ArrayList<Rep>()
        var patched = 0; var inserted = 0; var deleted = 0

        fun between(a: Para, b: Para): Boolean = o.substring(a.end, b.start).isBlank()

        for (h in hunks) {
            val n0 = h.b - h.a; val n1 = h.d - h.c
            if (n0 == n1 && n0 > 0) {
                for (k in 0 until n0) {
                    val io = b0ToO[h.a + k]
                    if (io < 0) return Outcome(null, "a changed paragraph was not found in the original")
                    val ps = po[io]
                    val orig = o.substring(ps.start, ps.end)
                    val before = b0.substring(p0[h.a + k].start, p0[h.a + k].end)
                    val after = b1.substring(p1[h.c + k].start, p1[h.c + k].end)
                    val res = patchParagraph(orig, nsO, before, ns0, after, ns1, nm) ?: return Outcome(null, "paragraph not mergeable")
                    if (res != orig) { reps.add(Rep(ps.start, ps.end, res)); patched++ }
                }
            } else if (n0 == 0) {
                // paragraphs inserted after the one matched to the previous B0 paragraph
                val anchorB0 = h.a - 1
                if (anchorB0 < 0) return Outcome(null, "paragraph inserted before the first paragraph")
                val io = b0ToO[anchorB0]
                if (io < 0) return Outcome(null, "insert anchor not found in the original")
                val tpl = po[io]
                val sb = StringBuilder()
                for (k in 0 until n1) {
                    val after = b1.substring(p1[h.c + k].start, p1[h.c + k].end)
                    sb.append(buildParagraph(o.substring(tpl.start, tpl.end), nsO, after, ns1, false) ?: return Outcome(null, "inserted paragraph not buildable"))
                }
                reps.add(Rep(tpl.end, tpl.end, sb.toString())); inserted += n1
            } else {
                // n0 != n1: delete the matched original paragraphs and rebuild the new ones from the first one
                val ios = (h.a until h.b).map { b0ToO[it] }
                if (ios.any { it < 0 }) return Outcome(null, "a changed paragraph was not found in the original")
                for (x in 1 until ios.size) if (ios[x] != ios[x - 1] + 1 || !between(po[ios[x - 1]], po[ios[x]])) return Outcome(null, "changed paragraphs are not adjacent in the original")
                val first = po[ios.first()]; val last = po[ios.last()]
                val tplXml = o.substring(first.start, first.end)
                val sb = StringBuilder()
                for (k in 0 until n1) {
                    val after = b1.substring(p1[h.c + k].start, p1[h.c + k].end)
                    sb.append(buildParagraph(tplXml, nsO, after, ns1, k == 0) ?: return Outcome(null, "rebuilt paragraph not buildable"))
                }
                reps.add(Rep(first.start, last.end, sb.toString()))
                if (n1 > n0) inserted += n1 - n0 else deleted += n0 - n1
                patched += minOf(n0, n1)
            }
        }
        // apply from the end so offsets stay valid; refuse overlapping replacements
        reps.sortBy { it.start }
        for (x in 1 until reps.size) if (reps[x].start < reps[x - 1].end) return Outcome(null, "overlapping changes")
        val sb = StringBuilder(o)
        for (r in reps.asReversed()) sb.replace(r.start, r.end, r.text)
        return Outcome(sb.toString(), "merged: $patched paragraph(s) patched, $inserted added, $deleted removed", patched, inserted, deleted, nm?.result())
    }

    // ---------------------------------------------------------------- alignment (patience diff with LCS fallback)

    internal fun align(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        alignRange(a, 0, a.size, b, 0, b.size, out)
        return out
    }

    private fun alignRange(a: List<String>, a0: Int, a1: Int, b: List<String>, b0: Int, b1: Int, out: MutableList<Pair<Int, Int>>) {
        var i0 = a0; var j0 = b0; var i1 = a1; var j1 = b1
        val head = ArrayList<Pair<Int, Int>>()
        while (i0 < i1 && j0 < j1 && a[i0] == b[j0]) { head.add(i0 to j0); i0++; j0++ }
        val tail = ArrayList<Pair<Int, Int>>()
        while (i1 > i0 && j1 > j0 && a[i1 - 1] == b[j1 - 1]) { i1--; j1--; tail.add(i1 to j1) }
        out.addAll(head)
        if (i0 < i1 && j0 < j1) {
            val ca = HashMap<String, Int>(); for (i in i0 until i1) ca[a[i]] = (ca[a[i]] ?: 0) + 1
            val cb = HashMap<String, Int>(); for (j in j0 until j1) cb[b[j]] = (cb[b[j]] ?: 0) + 1
            val posB = HashMap<String, Int>(); for (j in j0 until j1) if (cb[b[j]] == 1) posB[b[j]] = j
            val cand = ArrayList<IntArray>()
            for (i in i0 until i1) if (ca[a[i]] == 1) posB[a[i]]?.let { cand.add(intArrayOf(i, it)) }
            val lis = increasing(cand)
            if (lis.isEmpty()) {
                if ((i1 - i0).toLong() * (j1 - j0) <= 4_000_000L) lcs(a, i0, i1, b, j0, j1, out)
            } else {
                var pi = i0; var pj = j0
                for (c in lis) {
                    alignRange(a, pi, c[0], b, pj, c[1], out)
                    out.add(c[0] to c[1]); pi = c[0] + 1; pj = c[1] + 1
                }
                alignRange(a, pi, i1, b, pj, j1, out)
            }
        }
        out.addAll(tail.asReversed())
    }

    /** Longest subsequence of [cand] (sorted by a) whose second values increase. */
    private fun increasing(cand: List<IntArray>): List<IntArray> {
        if (cand.isEmpty()) return cand
        val tails = ArrayList<Int>(); val prev = IntArray(cand.size) { -1 }
        for (k in cand.indices) {
            var lo = 0; var hi = tails.size
            while (lo < hi) { val mid = (lo + hi) / 2; if (cand[tails[mid]][1] < cand[k][1]) lo = mid + 1 else hi = mid }
            if (lo > 0) prev[k] = tails[lo - 1]
            if (lo == tails.size) tails.add(k) else tails[lo] = k
        }
        val res = ArrayList<IntArray>()
        var k = tails.last()
        while (k >= 0) { res.add(cand[k]); k = prev[k] }
        res.reverse()
        return res
    }

    private fun lcs(a: List<String>, a0: Int, a1: Int, b: List<String>, b0: Int, b1: Int, out: MutableList<Pair<Int, Int>>) {
        val n = a1 - a0; val m = b1 - b0
        val dp = IntArray((n + 1) * (m + 1))
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            dp[i * (m + 1) + j] = if (a[a0 + i] == b[b0 + j]) dp[(i + 1) * (m + 1) + j + 1] + 1
            else maxOf(dp[(i + 1) * (m + 1) + j], dp[i * (m + 1) + j + 1])
        }
        var i = 0; var j = 0
        while (i < n && j < m) {
            if (a[a0 + i] == b[b0 + j]) { out.add((a0 + i) to (b0 + j)); i++; j++ }
            else if (dp[(i + 1) * (m + 1) + j] >= dp[i * (m + 1) + j + 1]) i++ else j++
        }
    }

    // ---------------------------------------------------------------- paragraph text signature (regex, no DOM)

    /** Replaces every outermost drawing/pict/object/AlternateContent block by an empty `<w:drawing/>`. */
    internal fun stripHeavy(s: String): String {
        if (!s.contains("<w:drawing") && !s.contains("<w:pict") && !s.contains("<w:object") && !s.contains("<mc:Alt")) return s
        val sb = StringBuilder()
        var depth = 0; var pos = 0
        val n = s.length
        var i = s.indexOf('<')
        while (i >= 0) {
            var p = i + 1
            val closing = p < n && s[p] == '/'
            if (closing) p++
            val nameEnd = when {
                s.startsWith("mc:AlternateContent", p) -> p + 19
                s.startsWith("w:drawing", p) -> p + 9
                s.startsWith("w:pict", p) -> p + 6
                s.startsWith("w:object", p) -> p + 8
                else -> -1
            }
            val after = if (nameEnd >= 0) s.getOrNull(nameEnd) else null
            if (after == null || !(isWs(after) || after == '>' || after == '/')) { i = s.indexOf('<', i + 1); continue }
            val gt = s.indexOf('>', nameEnd)
            if (gt < 0) break
            val selfClosing = gt > nameEnd && s[gt - 1] == '/'
            if (depth == 0) {
                if (closing) { i = s.indexOf('<', gt + 1); continue }
                sb.append(s, pos, i)
                if (selfClosing) { sb.append("<w:drawing/>"); pos = gt + 1; i = s.indexOf('<', gt + 1); continue }
                depth = 1
            } else if (closing) {
                depth--
                if (depth == 0) { sb.append("<w:drawing/>"); pos = gt + 1 }
            } else if (!selfClosing) depth++
            i = s.indexOf('<', gt + 1)
        }
        if (depth != 0) return s // unbalanced: leave untouched, the DOM check will refuse it
        sb.append(s, pos, s.length)
        return sb.toString()
    }

    private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private fun unescape(t: String): String {
        if (t.indexOf('&') < 0) return t
        val sb = StringBuilder(t.length)
        var pos = 0
        var i = t.indexOf('&')
        while (i >= 0) {
            val semi = t.indexOf(';', i + 1)
            if (semi < 0) break
            val g = t.substring(i + 1, semi)
            val rep: String? = when {
                g == "amp" -> "&"; g == "lt" -> "<"; g == "gt" -> ">"; g == "quot" -> "\""; g == "apos" -> "'"
                g.length > 2 && g.startsWith("#x") && g.substring(2).all { isHex(it) } -> String(Character.toChars(g.substring(2).toInt(16)))
                g.length > 1 && g[0] == '#' && g.substring(1).all { it in '0'..'9' } -> String(Character.toChars(g.substring(1).toInt()))
                else -> null
            }
            if (rep != null) {
                sb.append(t, pos, i).append(rep)
                pos = semi + 1
                i = t.indexOf('&', pos)
            } else {
                i = t.indexOf('&', i + 1)
            }
        }
        if (pos == 0) return t
        return sb.append(t, pos, t.length).toString()
    }

    /** True when the tag text of s[from, gt) ends with "/>" (gt is the index of '>'). */
    private fun endsSlash(s: String, gt: Int, from: Int) = gt > from && s[gt - 1] == '/'

    /** The paragraph's visible sequence as characters: text, tab, line break, and private-use characters for objects. */
    internal fun quickSig(paraXml: String): String {
        val h = stripHeavy(paraXml)
        // drop every <w:pPr>...</w:pPr> (a start tag without a matching end tag stays)
        var s = h
        var k = h.indexOf("<w:pPr>")
        if (k >= 0) {
            val cut = StringBuilder(h.length)
            var pos = 0
            while (k >= 0) {
                val e = h.indexOf("</w:pPr>", k + 7)
                if (e < 0) break
                cut.append(h, pos, k)
                pos = e + 8
                k = h.indexOf("<w:pPr>", pos)
            }
            s = cut.append(h, pos, h.length).toString()
        }
        val sb = StringBuilder()
        val n = s.length
        var i = s.indexOf('<')
        while (i >= 0) {
            if (!s.startsWith("w:", i + 1)) { i = s.indexOf('<', i + 1); continue }
            val t = i + 3 // after "<w:"
            var next = i + 1 // where the search for the next '<' resumes when there is no token
            when (s.getOrNull(t)) {
                't' -> {
                    val c = s.getOrNull(t + 1)
                    if (c == 'a') {
                        // <w:tab\s*/>
                        if (s.startsWith("ab", t + 1)) {
                            var q = t + 3
                            while (q < n && isWs(s[q])) q++
                            if (s.startsWith("/>", q)) { sb.append('\t'); next = q + 2 }
                        }
                    } else if (c != null && (c == '>' || c == '/' || isWs(c))) {
                        val gt = if (c == '>') t + 1 else s.indexOf('>', t + 1)
                        if (gt >= 0) {
                            var done = false
                            if (c == '>' || isWs(c)) {
                                // <w:t(\s[^>]*)?>text</w:t>
                                val lt = s.indexOf('<', gt + 1)
                                if (lt >= 0 && s.startsWith("</w:t>", lt)) {
                                    sb.append(unescape(s.substring(gt + 1, lt)))
                                    next = lt + 6
                                    done = true
                                }
                            }
                            if (!done) {
                                // <w:t(\s[^>]*)?/>  (empty text, nothing appended)
                                if (c == '/') {
                                    if (gt == t + 2) next = gt + 1
                                } else if (c != '>' && s[gt - 1] == '/') {
                                    next = gt + 1
                                }
                            }
                        }
                    }
                }
                'b' -> if (s.startsWith("br", t)) {
                    // <w:br(\s[^>]*)?/>
                    val c = s.getOrNull(t + 2)
                    if (c != null && (c == '/' || isWs(c))) {
                        val gt = s.indexOf('>', t + 2)
                        val ok = gt >= 0 && (if (c == '/') gt == t + 3 else s[gt - 1] == '/')
                        if (ok) {
                            val tag = s.substring(i, gt + 1)
                            sb.append(if (tag.contains("w:type=\"page\"") || tag.contains("w:type=\"column\"")) T_PAGEBREAK else '\n')
                            next = gt + 1
                        }
                    }
                }
                'c' -> if (s.startsWith("cr", t)) {
                    var q = t + 2
                    while (q < n && isWs(s[q])) q++
                    if (s.startsWith("/>", q)) { sb.append('\n'); next = q + 2 }
                }
                'n' -> if (s.startsWith("noBreakHyphen", t)) {
                    var q = t + 13
                    while (q < n && isWs(s[q])) q++
                    if (s.startsWith("/>", q)) { sb.append('\u2011'); next = q + 2 }
                }
                's' -> if (s.startsWith("softHyphen", t)) {
                    var q = t + 10
                    while (q < n && isWs(s[q])) q++
                    if (s.startsWith("/>", q)) { sb.append('\u00AD'); next = q + 2 }
                } else if (wordAt(s, t, "sym")) { sb.append(T_OTHER); next = t + 3 }
                'd' -> if (s.startsWith("drawing/>", t)) { sb.append(T_DRAWING); next = t + 9 }
                    else if (wordAt(s, t, "delText")) { sb.append(T_OTHER); next = t + 7 }
                'f' -> if (wordAt(s, t, "footnoteReference")) { sb.append(T_OTHER); next = t + 17 }
                    else if (wordAt(s, t, "fldChar")) { sb.append(T_OTHER); next = t + 7 }
                    else if (wordAt(s, t, "fldSimple")) { sb.append(T_OTHER); next = t + 9 }
                'i' -> if (wordAt(s, t, "instrText")) { sb.append(T_OTHER); next = t + 9 }
                'e' -> if (wordAt(s, t, "endnoteReference")) { sb.append(T_OTHER); next = t + 16 }
                'p' -> if (wordAt(s, t, "ptab")) { sb.append(T_OTHER); next = t + 4 }
                    else if (wordAt(s, t, "pgNum")) { sb.append(T_OTHER); next = t + 5 }
                'a' -> if (wordAt(s, t, "annotationRef")) { sb.append(T_OTHER); next = t + 13 }
            }
            if (next < i + 1) next = i + 1
            i = s.indexOf('<', next)
        }
        return sb.toString()
    }

    /** True when [word] is at s[t] and is followed by a non-word character (the regex \b). */
    private fun wordAt(s: String, t: Int, word: String): Boolean {
        if (!s.startsWith(word, t)) return false
        val c = s.getOrNull(t + word.length) ?: return true
        return !(Character.isLetterOrDigit(c) || c == '_')
    }

    // ---------------------------------------------------------------- DOM helpers

    private fun parse(paraXml: String, ns: String): Element? = try {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Throwable) {}
        val doc = f.newDocumentBuilder().parse(InputSource(StringReader("<w:wrap $ns>$paraXml</w:wrap>")))
        var c = doc.documentElement.firstChild
        while (c != null && c.nodeType != Node.ELEMENT_NODE) c = c.nextSibling
        c as? Element
    } catch (t: Throwable) { null }

    private fun esc(s: String, attr: Boolean): String {
        val sb = StringBuilder(s.length + 8)
        for (ch in s) when (ch) {
            '&' -> sb.append("&amp;"); '<' -> sb.append("&lt;"); '>' -> sb.append("&gt;")
            '"' -> if (attr) sb.append("&quot;") else sb.append(ch)
            '\n' -> if (attr) sb.append("&#10;") else sb.append(ch)
            '\r' -> if (attr) sb.append("&#13;") else sb.append(ch)
            '\t' -> if (attr) sb.append("&#9;") else sb.append(ch)
            else -> sb.append(ch)
        }
        return sb.toString()
    }

    private fun ser(n: Node, sb: StringBuilder) {
        when (n.nodeType) {
            Node.ELEMENT_NODE -> {
                sb.append('<').append(n.nodeName)
                val at = n.attributes
                for (i in 0 until at.length) { val a = at.item(i); sb.append(' ').append(a.nodeName).append("=\"").append(esc(a.nodeValue, true)).append('"') }
                if (!n.hasChildNodes()) sb.append("/>")
                else { sb.append('>'); var c = n.firstChild; while (c != null) { ser(c, sb); c = c.nextSibling }; sb.append("</").append(n.nodeName).append('>') }
            }
            Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> sb.append(esc(n.nodeValue, false))
            else -> {}
        }
    }

    private fun serialize(e: Element): String { val sb = StringBuilder(); ser(e, sb); return sb.toString() }

    private fun local(n: Node) = n.localName ?: n.nodeName.substringAfter(':')
    private fun isW(n: Node, name: String) = n.nodeType == Node.ELEMENT_NODE && n.namespaceURI == W && local(n) == name
    private fun kids(e: Node): List<Node> { val r = ArrayList<Node>(); var c = e.firstChild; while (c != null) { r.add(c); c = c.nextSibling }; return r }
    private fun child(e: Node, name: String): Element? = kids(e).firstOrNull { isW(it, name) } as? Element

    // ---------------------------------------------------------------- items

    /** One visible unit of a paragraph. b/i/u are tri-state: null = not written, "T"/"F" for b and i, the value for u. */
    internal class Item(val ch: Char, val run: Element?, val node: Node?, val b: String?, val i: String?, val u: String?, val ext: List<String?> = emptyList()) {
        /** b, i, u, then the EXT_PROPS (all other run properties) as canonical attribute strings. */
        fun attrs() = listOf(b, i, u) + ext
    }

    /** Run properties besides b/i/u that the editor can change. Each is kept as its attributes, e.g. "val=FF0000". */
    /**
     * Every other run property of the schema (all children of w:rPr except the style reference, b, i and u, which are
     * handled on their own): font name, caps, spacing, effects, size, colour, highlight, shading ... Because ALL of them
     * are compared between B0 and B1, any change the editor makes to a run is carried, and "clear formatting" works.
     */
    private val EXT_PROPS: List<String> by lazy { RPR_ORDER.filter { it !in setOf("rStyle", "b", "i", "u") } }

    private fun propOf(rPr: Element?, name: String): String? {
        val e = rPr?.let { child(it, name) } ?: return null
        val m = java.util.TreeMap<String, String>()
        val at = e.attributes
        for (k in 0 until at.length) {
            val a = at.item(k)
            if (a.namespaceURI == W) m[a.localName ?: a.nodeName.substringAfter(':')] = a.nodeValue
        }
        return m.entries.joinToString(";") { it.key + "=" + it.value }
    }

    private fun extOf(rPr: Element?): List<String?> = EXT_PROPS.map { propOf(rPr, it) }

    private val ALLOWED_PARA_CHILDREN = setOf("pPr", "r", "bookmarkStart", "bookmarkEnd", "proofErr", "hyperlink", "permStart", "permEnd", "commentRangeStart", "commentRangeEnd")
    private val HEAVY_NAMES = setOf("drawing", "pict", "object")

    private fun onOff(rPr: Element?, name: String): String? {
        val e = rPr?.let { child(it, name) } ?: return null
        val v = e.getAttributeNS(W, "val")
        return if (v == "0" || v == "false" || v == "off") "F" else "T"
    }

    private fun underline(rPr: Element?): String? {
        val e = rPr?.let { child(it, "u") } ?: return null
        val v = e.getAttributeNS(W, "val")
        return if (v.isEmpty()) "single" else v
    }

    /** Items of a paragraph element, or null when it has a structure this merge does not understand. */
    internal fun extract(p: Element): List<Item>? {
        val res = ArrayList<Item>()
        fun run(r: Element) {
            val rPr = child(r, "rPr")
            val b = onOff(rPr, "b"); val i = onOff(rPr, "i"); val u = underline(rPr)
            val ext = extOf(rPr)
            for (c in kids(r)) {
                if (c.nodeType != Node.ELEMENT_NODE) continue
                val l = local(c)
                if (c.namespaceURI == W) { when {
                    l == "rPr" || l == "lastRenderedPageBreak" -> {}
                    l == "t" -> for (ch in c.textContent) res.add(Item(ch, r, c, b, i, u, ext))
                    l == "tab" -> res.add(Item('\t', r, c, b, i, u, ext))
                    l == "br" -> {
                        val t = (c as Element).getAttributeNS(W, "type")
                        res.add(Item(if (t == "page" || t == "column") T_PAGEBREAK else '\n', r, c, b, i, u, ext))
                    }
                    l == "cr" -> res.add(Item('\n', r, c, b, i, u, ext))
                    l == "noBreakHyphen" -> res.add(Item('\u2011', r, c, b, i, u, ext))
                    l == "softHyphen" -> res.add(Item('\u00AD', r, c, b, i, u, ext))
                    l in HEAVY_NAMES -> res.add(Item(T_DRAWING, r, c, b, i, u, ext))
                    else -> res.add(Item(T_OTHER, r, c, b, i, u, ext))
                } } else if (local(c) == "AlternateContent") { res.add(Item(T_DRAWING, r, c, b, i, u, ext)) }
                else { res.add(Item(T_OTHER, r, c, b, i, u, ext)) }
            }
        }
        for (c in kids(p)) {
            if (c.nodeType != Node.ELEMENT_NODE) continue
            if (c.namespaceURI != W || local(c) !in ALLOWED_PARA_CHILDREN) return null
            when (local(c)) {
                "r" -> run(c as Element)
                "hyperlink" -> for (h in kids(c)) {
                    if (h.nodeType != Node.ELEMENT_NODE) continue
                    if (isW(h, "r")) run(h as Element) else if (!isW(h, "bookmarkStart") && !isW(h, "bookmarkEnd") && !isW(h, "proofErr")) return null
                }
            }
        }
        return res
    }

    // ---------------------------------------------------------------- run building

    private val RPR_ORDER = listOf(
        "rStyle", "rFonts", "b", "bCs", "i", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline", "shadow", "emboss",
        "imprint", "noProof", "snapToGrid", "vanish", "webHidden", "color", "spacing", "w", "kern", "position", "sz", "szCs",
        "highlight", "u", "effect", "bdr", "shd", "fitText", "vertAlign", "rtl", "cs", "em", "lang", "eastAsianLayout", "specVanish", "oMath",
    )

    private fun setRprChild(rPr: Element, name: String, value: String?) {
        val doc = rPr.ownerDocument
        child(rPr, name)?.let { rPr.removeChild(it) }
        if (value == null) return
        val e = doc.createElementNS(W, (rPr.prefix ?: "w") + ":" + name)
        if (name == "u") e.setAttributeNS(W, (rPr.prefix ?: "w") + ":val", value)
        else if (value == "F") e.setAttributeNS(W, (rPr.prefix ?: "w") + ":val", "0")
        val myIdx = RPR_ORDER.indexOf(name)
        val before = kids(rPr).firstOrNull { n -> n.nodeType == Node.ELEMENT_NODE && RPR_ORDER.indexOf(local(n)).let { it > myIdx || it < 0 } }
        if (before != null) rPr.insertBefore(e, before) else rPr.appendChild(e)
    }

    /** Sets (or, for null, removes) one of the EXT_PROPS in schema order. [value] is the canonical "name=value;name=value" string. */
    private fun setRprProp(rPr: Element, name: String, value: String?) {
        val doc = rPr.ownerDocument
        child(rPr, name)?.let { rPr.removeChild(it) }
        if (value == null) return
        val pre = rPr.prefix ?: "w"
        val e = doc.createElementNS(W, "$pre:$name")
        if (value.isNotEmpty()) for (kv in value.split(';')) {
            val k = kv.substringBefore('='); val v = kv.substringAfter('=', "")
            e.setAttributeNS(W, "$pre:$k", v)
        }
        val myIdx = RPR_ORDER.indexOf(name)
        val before = kids(rPr).firstOrNull { n -> n.nodeType == Node.ELEMENT_NODE && RPR_ORDER.indexOf(local(n)).let { it > myIdx || it < 0 } }
        if (before != null) rPr.insertBefore(e, before) else rPr.appendChild(e)
    }

    /** A copy of [run] (attributes and run properties) with no content and the given b/i/u. */
    private fun emptyRunLike(run: Element?, p: Element, attrs: List<String?>, base: List<String?>?): Element {
        val doc = p.ownerDocument
        val pre = p.prefix ?: "w"
        val r: Element = if (run != null) run.cloneNode(false) as Element else doc.createElementNS(W, "$pre:r")
        val srcRpr = run?.let { child(it, "rPr") } ?: child(p, "pPr")?.let { child(it, "rPr") }
        val rPr: Element = if (srcRpr != null) srcRpr.cloneNode(true) as Element else doc.createElementNS(W, "$pre:rPr")
        // paragraph-mark only properties must not leak into runs
        for (n in listOf("ins", "del", "moveFrom", "moveTo", "rPrChange")) child(rPr, n)?.let { rPr.removeChild(it) }
        // only what differs from the original run is written; everything else stays as the original has it
        for (k in attrs.indices) {
            if (base != null && k < base.size && base[k] == attrs[k]) continue
            if (k < 3) setRprChild(rPr, listOf("b", "i", "u")[k], attrs[k]) else setRprProp(rPr, EXT_PROPS[k - 3], attrs[k])
        }
        if (rPr.hasChildNodes()) r.appendChild(rPr)
        return r
    }

    private fun addText(r: Element, sb: StringBuilder) {
        if (sb.isEmpty()) return
        val doc = r.ownerDocument
        val pre = r.prefix ?: "w"
        val t = doc.createElementNS(W, "$pre:t")
        val s = sb.toString()
        if (s.first().isWhitespace() || s.last().isWhitespace() || s.contains("  ")) t.setAttributeNS("http://www.w3.org/XML/1998/namespace", "xml:space", "preserve")
        t.appendChild(doc.createTextNode(s))
        r.appendChild(t)
        sb.setLength(0)
    }

    /** Emits runs for a sequence of (item, attrs) entries; consecutive entries with equal attrs share a run. */
    private fun emit(entries: List<Pair<Item?, Char>>, attrsOf: List<List<String?>>, tplRun: Element?, p: Element, baseAttrs: List<String?>?): List<Element> {
        val out = ArrayList<Element>()
        var cur: Element? = null
        var curAttrs: List<String?>? = null
        val text = StringBuilder()
        fun flush() { if (cur != null) { addText(cur!!, text); out.add(cur!!); cur = null } }
        for (k in entries.indices) {
            val (item, ch) = entries[k]
            val a = attrsOf[k]
            val tokenNode = if (item != null && (ch == T_DRAWING || ch == T_PAGEBREAK || ch == T_OTHER)) item.node else null
            if (tokenNode != null) {
                flush()
                val r = emptyRunLike(tplRun, p, a, baseAttrs)
                r.appendChild(tokenNode.cloneNode(true))
                out.add(r); curAttrs = null
                continue
            }
            if (cur == null || curAttrs != a) { flush(); cur = emptyRunLike(tplRun, p, a, baseAttrs); curAttrs = a }
            val doc = p.ownerDocument; val pre = p.prefix ?: "w"
            when (ch) {
                '\t' -> { addText(cur!!, text); cur!!.appendChild(doc.createElementNS(W, "$pre:tab")) }
                '\n' -> { addText(cur!!, text); cur!!.appendChild(doc.createElementNS(W, "$pre:br")) }
                '\u2011' -> { addText(cur!!, text); cur!!.appendChild(doc.createElementNS(W, "$pre:noBreakHyphen")) }
                '\u00AD' -> { addText(cur!!, text); cur!!.appendChild(doc.createElementNS(W, "$pre:softHyphen")) }
                else -> text.append(ch)
            }
        }
        flush()
        return out
    }

    // ---------------------------------------------------------------- patching one paragraph

    private fun charLcs(a: CharArray, b: CharArray): List<Pair<Int, Int>>? {
        var s = 0
        while (s < a.size && s < b.size && a[s] == b[s]) s++
        var ea = a.size; var eb = b.size
        while (ea > s && eb > s && a[ea - 1] == b[eb - 1]) { ea--; eb-- }
        val n = ea - s; val m = eb - s
        if (n.toLong() * m > 25_000_000L) return null
        val res = ArrayList<Pair<Int, Int>>()
        for (i in 0 until s) res.add(i to i)
        if (n > 0 && m > 0) {
            val dp = IntArray((n + 1) * (m + 1))
            for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
                dp[i * (m + 1) + j] = if (a[s + i] == b[s + j]) dp[(i + 1) * (m + 1) + j + 1] + 1 else maxOf(dp[(i + 1) * (m + 1) + j], dp[i * (m + 1) + j + 1])
            }
            var i = 0; var j = 0
            while (i < n && j < m) {
                if (a[s + i] == b[s + j]) { res.add((s + i) to (s + j)); i++; j++ }
                else if (dp[(i + 1) * (m + 1) + j] >= dp[i * (m + 1) + j + 1]) i++ else j++
            }
        }
        for (k in 0 until a.size - ea) res.add((ea + k) to (eb + k))
        return res
    }

    private fun pPrText(p: Element): String = child(p, "pPr")?.let { serialize(it) } ?: ""

    private fun markText(p: Element): String = child(p, "pPr")?.let { pp -> child(pp, "rPr")?.let { serialize(it) } } ?: ""

    private val PPR_ORDER = listOf(
        "pStyle", "keepNext", "keepLines", "pageBreakBefore", "framePr", "widowControl", "numPr", "suppressLineNumbers", "pBdr", "shd", "tabs",
        "suppressAutoHyphens", "kinsoku", "wordWrap", "overflowPunct", "topLinePunct", "autoSpaceDE", "autoSpaceDN", "bidi", "adjustRightInd",
        "snapToGrid", "spacing", "ind", "contextualSpacing", "mirrorIndents", "suppressOverlap", "jc", "textDirection", "textAlignment",
        "textboxTightWrap", "outlineLvl", "divId", "cnfStyle", "rPr", "sectPr", "pPrChange",
    )

    /** Paragraph properties the editor can change and the merge can carry over. */
    private val PPR_EDITABLE = setOf("jc", "ind", "spacing")

    /** Setting one attribute makes these others of the same element meaningless (character-unit and exclusive variants). */
    private val COMPANIONS = mapOf(
        "ind" to mapOf(
            "left" to listOf("leftChars"), "right" to listOf("rightChars"),
            "hanging" to listOf("hangingChars", "firstLine", "firstLineChars"), "firstLine" to listOf("firstLineChars", "hanging", "hangingChars"),
        ),
        "spacing" to mapOf("before" to listOf("beforeLines", "beforeAutospacing"), "after" to listOf("afterLines", "afterAutospacing")),
    )

    /** Paragraph properties that name something outside the paragraph (a style, a section): never carried, the save asks the user. */
    private val PPR_NEVER = setOf("pStyle", "sectPr", "pPrChange")

    /**
     * One changed paragraph property. jc / ind / spacing are merged attribute by attribute ([before] / [after]); every other
     * property (shading, borders, keep with next, tabs ...) is replaced as a whole by B1's element [node] ([whole]).
     */
    private class PDelta(
        val name: String,
        val before: Map<String, String>?,
        val after: Map<String, String>?,
        val node: Element? = null,
        val whole: Boolean = false,
        /** "numPr.set": the paragraph joins B1's list [listId] (null = leaves its list) at level [ilvl]; [resolved] is the original numId. */
        val listId: String? = null,
        val ilvl: String = "0",
        var resolved: String? = null,
    )

    private fun attrMap(e: Element?): Map<String, String>? {
        if (e == null) return null
        val m = java.util.TreeMap<String, String>()
        val at = e.attributes
        for (k in 0 until at.length) {
            val a = at.item(k)
            if (a.namespaceURI == W) m[a.localName ?: a.nodeName.substringAfter(':')] = a.nodeValue
        }
        return m
    }

    /** What changed between B0 and B1 in the paragraph properties (mark run properties excluded); null if something else changed. */
    private fun pPrDelta(bP: Element, aP: Element, numbering: NumberingMerge? = null): List<PDelta>? {
        val pb = child(bP, "pPr"); val pa = child(aP, "pPr")
        val names = LinkedHashSet<String>()
        for (pp in listOfNotNull(pb, pa)) for (n in kids(pp)) if (n.nodeType == Node.ELEMENT_NODE && local(n) != "rPr") names.add(local(n))
        val res = ArrayList<PDelta>()
        for (nm in names) {
            val eb = pb?.let { child(it, nm) }; val ea = pa?.let { child(it, nm) }
            if ((eb?.let { serialize(it) }) == (ea?.let { serialize(it) })) continue
            if (nm == "numPr") {
                val idB = eb?.let { child(it, "numId")?.getAttributeNS(W, "val") }
                val idA = ea?.let { child(it, "numId")?.getAttributeNS(W, "val") }
                val sameList = eb != null && ea != null &&
                    (attrMap(child(eb, "numId")) == attrMap(child(ea, "numId")) || (numbering != null && !idB.isNullOrEmpty() && !idA.isNullOrEmpty() && numbering.sameList(idB, idA)))
                if (!sameList) {
                    // joins another list, starts a list or leaves its list: needs the numbering definitions
                    if (numbering == null || !numbering.usable) return null
                    val id = ea?.let { child(it, "numId")?.getAttributeNS(W, "val") }
                    if (ea != null && id.isNullOrEmpty()) return null
                    val lvl = ea?.let { child(it, "ilvl")?.getAttributeNS(W, "val") }.let { if (it.isNullOrEmpty()) "0" else it }
                    res.add(PDelta("numPr.set", null, null, listId = id, ilvl = lvl))
                    continue
                }
                // the list level of an item inside the same list (Increase / Decrease Indent)
                eb!!; ea!!
                val rest = { e: Element -> kids(e).filter { it.nodeType == Node.ELEMENT_NODE && local(it) != "ilvl" && local(it) != "numId" }.map { serialize(it as Element) } }
                if (rest(eb) != rest(ea)) return null
                res.add(PDelta("numPr.ilvl", attrMap(child(eb, "ilvl")), attrMap(child(ea, "ilvl"))))
                continue
            }
            if (nm in PPR_NEVER) return null
            if (nm !in PPR_EDITABLE) {
                res.add(PDelta(nm, null, null, ea, whole = true))
                continue
            }
            res.add(PDelta(nm, attrMap(eb), attrMap(ea)))
        }
        return res
    }

    /** Writes only the changed attributes into the original paragraph's pPr, in schema order. */
    private fun applyDelta(oP: Element, deltas: List<PDelta>) {
        if (deltas.isEmpty()) return
        val doc = oP.ownerDocument
        val pre = oP.prefix ?: "w"
        var pPr = child(oP, "pPr")
        if (pPr == null) {
            pPr = doc.createElementNS(W, "$pre:pPr")
            oP.insertBefore(pPr, oP.firstChild)
        }
        for (d in deltas) {
            if (d.name == "numPr.set") {
                val old = child(pPr, "numPr")
                if (d.listId == null) {
                    if (old != null) pPr.removeChild(old)
                    continue
                }
                val id = d.resolved ?: continue
                val np = doc.createElementNS(W, "$pre:numPr")
                val il = doc.createElementNS(W, "$pre:ilvl").also { it.setAttributeNS(W, "$pre:val", d.ilvl) }
                val ni = doc.createElementNS(W, "$pre:numId").also { it.setAttributeNS(W, "$pre:val", id) }
                np.appendChild(il)
                np.appendChild(ni)
                if (old != null) {
                    pPr.replaceChild(np, old)
                } else {
                    val myIdx = PPR_ORDER.indexOf("numPr")
                    val before = kids(pPr).firstOrNull { n -> n.nodeType == Node.ELEMENT_NODE && PPR_ORDER.indexOf(local(n)).let { it > myIdx || it < 0 } }
                    if (before != null) pPr.insertBefore(np, before) else pPr.appendChild(np)
                }
                continue
            }
            if (d.name == "numPr.ilvl") {
                val np = child(pPr, "numPr") ?: continue
                var il = child(np, "ilvl")
                if (d.after == null) { if (il != null) np.removeChild(il); continue }
                if (il == null) { il = doc.createElementNS(W, "$pre:ilvl"); np.insertBefore(il, np.firstChild) }
                for ((k, v) in d.after) il.setAttributeNS(W, "$pre:$k", v)
                continue
            }
            if (d.whole) {
                child(pPr, d.name)?.let { pPr.removeChild(it) }
                val src = d.node ?: continue
                val copy = doc.importNode(src, true) as Element
                val myIdx = PPR_ORDER.indexOf(d.name)
                val before = kids(pPr).firstOrNull { n -> n.nodeType == Node.ELEMENT_NODE && PPR_ORDER.indexOf(local(n)).let { it > myIdx || it < 0 } && local(n) != d.name }
                if (before != null && myIdx >= 0) pPr.insertBefore(copy, before) else pPr.appendChild(copy)
                continue
            }
            var e = child(pPr, d.name)
            val after = d.after
            if (after == null) { if (e != null) pPr.removeChild(e); continue }
            if (e == null) {
                e = doc.createElementNS(W, "$pre:${d.name}")
                val myIdx = PPR_ORDER.indexOf(d.name)
                val before = kids(pPr).firstOrNull { n -> n.nodeType == Node.ELEMENT_NODE && PPR_ORDER.indexOf(local(n)).let { it > myIdx || it < 0 } }
                if (before != null) pPr.insertBefore(e, before) else pPr.appendChild(e)
            }
            for (k in (d.before?.keys ?: emptySet()) + after.keys) {
                val bv = d.before?.get(k); val av = after[k]
                if (bv == av) continue
                if (av == null) e.removeAttributeNS(W, k) else e.setAttributeNS(W, "$pre:$k", av)
                for (c in COMPANIONS[d.name]?.get(k) ?: emptyList()) if (av != null) e.removeAttributeNS(W, c)
            }
            if (e.attributes.length == 0) pPr.removeChild(e)
        }
    }

    private fun pPrNoMark(p: Element): String {
        val pPr = child(p, "pPr")?.cloneNode(true) as? Element ?: return ""
        child(pPr, "rPr")?.let { pPr.removeChild(it) }
        return serialize(pPr)
    }

    /** The original item's attributes with only the properties replaced that the user changed between B0 and B1. */
    private fun merged(orig: List<String?>, b0: List<String?>, b1: List<String?>): List<String?> =
        List(orig.size) { k -> if (k < b0.size && k < b1.size && b0[k] != b1[k]) b1[k] else orig[k] }

    /** Returns the patched original paragraph, or null when it cannot be merged safely. */
    /** The paragraph with its list id blanked, to compare paragraphs across LibreOffice exports (which renumber lists). */
    internal fun maskNum(p: String): String {
        val k = p.indexOf("<w:numId w:val=\"")
        if (k < 0) return p
        val q = p.indexOf('"', k + 16)
        return if (q < 0) p else p.substring(0, k + 16) + "#" + p.substring(q)
    }

    /** The numId of the paragraph's own `<w:pPr><w:numPr>`, or null. */
    internal fun numIdOf(paraXml: String): String? {
        val ppr = paraXml.indexOf("<w:pPr>")
        if (ppr < 0) return null
        val end = paraXml.indexOf("</w:pPr>", ppr)
        if (end < 0) return null
        val np = paraXml.indexOf("<w:numPr>", ppr)
        if (np < 0 || np > end) return null
        val k = paraXml.indexOf("<w:numId w:val=\"", np)
        if (k < 0 || k > end) return null
        val s = k + 16
        val q = paraXml.indexOf('"', s)
        return if (q > s) paraXml.substring(s, q) else null
    }

    internal fun patchParagraph(orig: String, nsO: String, before: String, ns0: String, after: String, ns1: String, nm: NumberingMerge? = null): String? {
        if (stripHeavy(before) == stripHeavy(after)) return orig
        val oP = parse(orig, nsO) ?: return null
        val bP = parse(stripHeavy(before), ns0) ?: return null
        val aP = parse(stripHeavy(after), ns1) ?: return null
        val io = extract(oP) ?: return null
        val ib = extract(bP) ?: return null
        val ia = extract(aP) ?: return null
        // Paragraph properties: alignment, indent and spacing changes are carried into the original paragraph (delta);
        // any other change is refused. The paragraph mark's own run properties (pPr/rPr) are ignored when the paragraph
        // has text, because formatting a whole paragraph also touches its mark and the text carries the change.
        val markDiffers = markText(bP) != markText(aP)
        if (markDiffers && io.isEmpty()) return null
        val delta: List<PDelta> = if (pPrNoMark(bP) != pPrNoMark(aP)) (pPrDelta(bP, aP, nm) ?: return null) else emptyList()
        if (delta.any { it.name == "numPr.ilvl" } && child(oP, "pPr")?.let { child(it, "numPr") } == null) return null
        for (d in delta) if (d.name == "numPr.set" && d.listId != null) d.resolved = nm?.resolve(d.listId) ?: return null
        if (io.size != ib.size || io.indices.any { io[it].ch != ib[it].ch }) return null
        val pairs = charLcs(CharArray(ib.size) { ib[it].ch }, CharArray(ia.size) { ia[it].ch }) ?: return null
        // tokens (objects, fields) must survive unchanged
        val keptB = BooleanArray(ib.size); val matchOf = IntArray(ib.size) { -1 }
        for ((x, y) in pairs) { keptB[x] = true; matchOf[x] = y }
        for (x in ib.indices) if (!keptB[x] && ib[x].ch >= T_DRAWING && ib[x].ch <= T_OTHER) return null
        val matchedA = BooleanArray(ia.size); for ((_, y) in pairs) matchedA[y] = true
        for (y in ia.indices) if (!matchedA[y] && ia[y].ch >= T_DRAWING && ia[y].ch <= T_OTHER) return null
        // newAttrs for kept items; inserted items after each original item (index -1 = at the start)
        val newAttrs = Array(io.size) { io[it].attrs() }
        val changed = BooleanArray(io.size)
        for (x in ib.indices) if (keptB[x] && ib[x].attrs() != ia[matchOf[x]].attrs()) {
            val m = merged(io[x].attrs(), ib[x].attrs(), ia[matchOf[x]].attrs())
            if (m != io[x].attrs()) { newAttrs[x] = m; changed[x] = true }
        }
        val inserts = HashMap<Int, MutableList<Item>>()
        run {
            var p0 = 0; var p1 = 0
            for ((x, y) in pairs + listOf(ib.size to ia.size)) {
                // B1 items p1 until y are inserted after B0 item (x - 1)
                for (k in p1 until y) inserts.getOrPut(x - 1) { ArrayList() }.add(ia[k])
                p0 = x + 1; p1 = y + 1
            }
        }
        if (changed.none { it } && keptB.all { it } && inserts.isEmpty()) {
            if (delta.isEmpty()) return orig
            applyDelta(oP, delta)
            return serialize(oP)
        }
        // paragraphs with no items at all: insert a fresh run at the end
        if (io.isEmpty()) {
            val add = inserts[-1]
            if (add == null) {
                if (delta.isEmpty()) return orig
                applyDelta(oP, delta)
                return serialize(oP)
            }
            val entries = add.map { Pair<Item?, Char>(it, it.ch) }
            val runs = emit(entries, add.map { it.attrs() }, null, oP, null)
            for (r in runs) oP.appendChild(r)
            applyDelta(oP, delta)
            return serialize(oP)
        }
        // group items per run
        val order = ArrayList<Element>(); val byRun = HashMap<Element, MutableList<Int>>()
        for (k in io.indices) { val r = io[k].run!!; if (r !in byRun) { order.add(r); byRun[r] = ArrayList() }; byRun[r]!!.add(k) }
        for ((ri, r) in order.withIndex()) {
            val idx = byRun[r]!!
            val touched = idx.any { !keptB[it] || changed[it] || inserts.containsKey(it) } || (ri == 0 && inserts.containsKey(-1))
            if (!touched) continue
            val entries = ArrayList<Pair<Item?, Char>>(); val attrs = ArrayList<List<String?>>()
            if (ri == 0) inserts[-1]?.forEach { entries.add(Pair(it, it.ch)); attrs.add(merged(io[0].attrs(), ib[0].attrs(), it.attrs())) }
            for (k in idx) {
                if (keptB[k]) { entries.add(Pair(io[k], io[k].ch)); attrs.add(newAttrs[k].toList()) }
                inserts[k]?.forEach { entries.add(Pair(it, it.ch)); attrs.add(merged(io[k].attrs(), ib[k].attrs(), it.attrs())) }
            }
            // objects/fields must not be re-created from B1 items (they have no node in the original)
            val first = io[idx.first()]
            val base = first.attrs()
            val newRuns = emit(entries.map { e -> if (e.first != null && e.first!!.run == r) e else Pair<Item?, Char>(null, e.second) }, attrs, r, oP, base)
            val parent = r.parentNode
            for (nr in newRuns) parent.insertBefore(nr, r)
            parent.removeChild(r)
        }
        applyDelta(oP, delta)
        return serialize(oP)
    }

    /** A new paragraph with the properties of [tplXml] and the text of [afterXml] (a LibreOffice paragraph). */
    internal fun buildParagraph(tplXml: String, nsT: String, afterXml: String, nsA: String, keepIds: Boolean): String? {
        val t = parse(tplXml, nsT) ?: return null
        val a = parse(stripHeavy(afterXml), nsA) ?: return null
        val ia = extract(a) ?: return null
        if (ia.any { it.ch >= T_DRAWING && it.ch <= T_OTHER }) return null
        val np = t.cloneNode(false) as Element
        if (!keepIds) {
            val at = np.attributes
            val drop = ArrayList<String>()
            for (i in 0 until at.length) { val n = at.item(i).nodeName; if (n.endsWith(":paraId") || n.endsWith(":textId")) drop.add(n) }
            for (n in drop) np.removeAttribute(n)
        }
        child(t, "pPr")?.let {
            val c = it.cloneNode(true) as Element
            child(c, "sectPr")?.let { s -> if (!keepIds) c.removeChild(s) }
            np.appendChild(c)
        }
        // runs: template = first run of the template paragraph
        val tplRun = kids(t).firstOrNull { isW(it, "r") } as? Element
        val tplAttrs = tplRun?.let { r -> val rp = child(r, "rPr"); listOf(onOff(rp, "b"), onOff(rp, "i"), underline(rp)) }
        val runs = emit(ia.map { Pair<Item?, Char>(it, it.ch) }, ia.map { it.attrs() }, tplRun, np, tplAttrs)
        for (r in runs) np.appendChild(r)
        return serialize(np)
    }
}
