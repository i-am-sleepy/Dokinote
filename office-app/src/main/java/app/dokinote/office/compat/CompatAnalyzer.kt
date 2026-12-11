package app.dokinote.office.compat

import java.io.File
import java.util.zip.ZipFile

enum class FontStatus { INSTALLED, LOOKALIKE, EMBEDDED, MISSING }
enum class Level { OK, PARTIAL, UNSUPPORTED, INFO }

class FontNeed(val name: String, val uses: Int, val status: FontStatus, val lookalike: String?)
class FeatureNote(val name: String, val count: Int, val level: Level, val note: String)

/** What a document needs to look right on this phone, found before the engine is started. */
class CompatReport(
    val kind: String,
    val generator: String?,
    val compatMode: Int?,
    val fonts: List<FontNeed>,
    val features: List<FeatureNote>,
) {
    fun missingFonts(): List<FontNeed> = fonts.filter { it.status == FontStatus.MISSING }

    fun problems(): List<FeatureNote> = features.filter { it.level == Level.UNSUPPORTED || it.level == Level.PARTIAL }

    fun fontsMessage(): String {
        val sb = StringBuilder()
        sb.append("This document uses fonts that are not on this phone:\n")
        for (f in missingFonts()) sb.append("  \u2022 ${f.name}  (${f.uses} uses)\n")
        sb.append("\nWithout them text can be wider or narrower than intended, so lines wrap and objects overlap. ")
        sb.append("Add the font files (.ttf or .otf) named above to see the document as its author did.")
        return sb.toString()
    }

    fun text(): String {
        val sb = StringBuilder()
        sb.append("Made with: ${generator ?: "unknown"}")
        if (compatMode != null) sb.append(", Word compatibility mode $compatMode")
        sb.append("\n\nFonts\n")
        if (fonts.isEmpty()) sb.append("  (none found)\n")
        for (f in fonts) {
            val st = when (f.status) {
                FontStatus.INSTALLED -> "installed"
                FontStatus.LOOKALIKE -> "look-alike ${f.lookalike} (same metrics)"
                FontStatus.EMBEDDED -> "embedded in the file (may not be used)"
                FontStatus.MISSING -> "MISSING"
            }
            sb.append("  ${f.name} (${f.uses}): $st\n")
        }
        sb.append("\nFeatures\n")
        if (features.isEmpty()) sb.append("  nothing unusual\n")
        for (n in features) {
            val mark = when (n.level) {
                Level.OK -> "ok"
                Level.PARTIAL -> "partly"
                Level.UNSUPPORTED -> "NOT SUPPORTED"
                Level.INFO -> "note"
            }
            sb.append("  ${n.name} x${n.count}: $mark. ${n.note}\n")
        }
        return sb.toString()
    }
}

object CompatAnalyzer {
    /** Fonts LibreOffice maps to a bundled font with the same metrics, so text lays out the same. */
    private val lookalikes = mapOf(
        "calibri" to "Carlito", "cambria" to "Caladea", "arial" to "Liberation Sans",
        "arial narrow" to "Liberation Sans Narrow", "times new roman" to "Liberation Serif",
        "courier new" to "Liberation Mono", "symbol" to "OpenSymbol", "wingdings" to "OpenSymbol",
        "wingdings 2" to "OpenSymbol", "wingdings 3" to "OpenSymbol", "webdings" to "OpenSymbol",
    )

    private fun cnt(s: String, needle: String): Int {
        var n = 0
        var i = s.indexOf(needle)
        while (i >= 0) {
            n++
            i = s.indexOf(needle, i + needle.length)
        }
        return n
    }

    /** Which non-Latin scripts the text really contains: (East Asian, complex script). Fonts for a script are only needed when it is used. */
    private fun scripts(textRe: Regex, xml: String): Pair<Boolean, Boolean> {
        var cjk = false
        var complex = false
        for (m in textRe.findAll(xml)) {
            val t = m.groupValues[1]
            var i = 0
            while (i < t.length) {
                val cp = t.codePointAt(i)
                i += Character.charCount(cp)
                if (cp in 0x2E80..0x9FFF || cp in 0xAC00..0xD7AF || cp in 0xFF00..0xFFEF || cp in 0x20000..0x2FFFF) {
                    cjk = true
                } else if (cp in 0x0590..0x08FF || cp in 0x0900..0x0DFF || cp in 0x0E00..0x0EFF || cp in 0x0F00..0x109F) {
                    complex = true
                }
            }
            if (cjk && complex) break
        }
        return Pair(cjk, complex)
    }

    private val langTag = Regex("^[a-z]{2,3}(-[A-Za-z0-9]{2,8})+$")

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")

    fun analyze(file: File, installed: Set<String>): CompatReport? {
        val n = file.name.lowercase()
        val kind = when {
            n.endsWith(".docx") || n.endsWith(".dotx") || n.endsWith(".docm") -> "docx"
            n.endsWith(".pptx") || n.endsWith(".potx") || n.endsWith(".pptm") || n.endsWith(".ppsx") -> "pptx"
            else -> return null
        }
        val zip = try {
            ZipFile(file)
        } catch (e: Exception) {
            return null
        }
        return zip.use { z ->
            val names = ArrayList<String>()
            val en = z.entries()
            while (en.hasMoreElements()) names.add(en.nextElement().name)

            fun text(name: String): String {
                val e = z.getEntry(name) ?: return ""
                if (e.size > (32L shl 20)) return ""
                return try {
                    z.getInputStream(e).bufferedReader(Charsets.UTF_8).readText()
                } catch (x: Exception) {
                    ""
                }
            }

            // Each pattern is compiled once, not once per zip entry (a deck has hundreds of entries).
            fun cn(re: Regex): Int = names.count { re.matches(it) }

            val uses = HashMap<String, Int>()
            val display = HashMap<String, String>()
            fun addFont(raw: String, times: Int = 1) {
                val name = unescape(raw).trim()
                if (name.isEmpty() || name.startsWith("+") || langTag.matches(name)) return
                val k = name.lowercase()
                uses[k] = (uses[k] ?: 0) + times
                if (!display.containsKey(k)) display[k] = name
            }

            val generator = Regex("<Application>([^<]*)</Application>").find(text("docProps/app.xml"))?.groupValues?.get(1)
            val theme = text(if (kind == "docx") "word/theme/theme1.xml" else "ppt/theme/theme1.xml")
            val major = Regex("<a:majorFont>\\s*<a:latin typeface=\"([^\"]*)\"").find(theme)?.groupValues?.get(1) ?: ""
            val minor = Regex("<a:minorFont>\\s*<a:latin typeface=\"([^\"]*)\"").find(theme)?.groupValues?.get(1) ?: ""
            val embedded = HashSet<String>()
            val features = ArrayList<FeatureNote>()
            var compatMode: Int? = null

            if (kind == "docx") {
                val partRe = Regex("word/(document|styles|numbering|footnotes|endnotes|comments)\\.xml")
                val hfRe = Regex("word/(header|footer)\\d*\\.xml")
                val parts = names.filter { partRe.matches(it) || hfRe.matches(it) }
                val docXml = text("word/document.xml")
                val sc = scripts(Regex("<w:t(?: [^>]*)?>([^<]*)</w:t>"), docXml)
                val rFonts = Regex("<w:rFonts\\b([^>]*)>")
                val attr = Regex("w:(ascii|hAnsi|eastAsia|cs)=\"([^\"]+)\"")
                for (p in parts) {
                    val x = if (p == "word/document.xml") docXml else text(p)
                    for (m in rFonts.findAll(x)) {
                        for (a in attr.findAll(m.groupValues[1])) {
                            val k = a.groupValues[1]
                            if (k == "eastAsia" && !sc.first) continue
                            if (k == "cs" && !sc.second) continue
                            addFont(a.groupValues[2])
                        }
                    }
                }
                val doc = docXml
                val majors = cnt(doc, "Theme=\"major")
                val minors = cnt(doc, "Theme=\"minor")
                if (majors > 0) addFont(major, majors)
                if (minors > 0) addFont(minor, minors)
                if (uses.isEmpty() && minor.isNotEmpty()) addFont(minor, 1)
                val ft = text("word/fontTable.xml")
                for (m in Regex("<w:font w:name=\"([^\"]+)\">(.*?)</w:font>", RegexOption.DOT_MATCHES_ALL).findAll(ft)) {
                    if (m.groupValues[2].contains("w:embed")) embedded.add(unescape(m.groupValues[1]).lowercase())
                }
                compatMode = Regex("w:name=\"compatibilityMode\"[^>]*w:val=\"(\\d+)\"").find(text("word/settings.xml"))?.groupValues?.get(1)?.toIntOrNull()

                fun feat(name: String, count: Int, level: Level, note: String) {
                    if (count > 0) features.add(FeatureNote(name, count, level, note))
                }
                feat("Extended charts (Word 2016+)", names.count { it.startsWith("word/charts/chartEx") } + cnt(doc, "<cx:chart"), Level.UNSUPPORTED, "LibreOffice cannot draw them; the space stays empty.")
                feat("Charts", cn(Regex("word/charts/chart\\d+\\.xml")), Level.OK, "Drawn by LibreOffice.")
                feat("SmartArt diagrams", cn(Regex("word/diagrams/data\\d*\\.xml")), Level.PARTIAL, "Shown from the picture saved in the file, when there is one.")
                feat("Macros (VBA)", names.count { it == "word/vbaProject.bin" }, Level.UNSUPPORTED, "Not run; kept in the file.")
                feat("Embedded objects (OLE)", names.count { it.startsWith("word/embeddings/") }, Level.PARTIAL, "Shown as pictures.")
                feat("Content controls", cnt(doc, "<w:sdt>"), Level.PARTIAL, "Most are shown; form behaviour is limited.")
                feat("Text boxes and shapes", cnt(doc, "<wps:txbx>") + cnt(doc, "<w:txbxContent>"), Level.PARTIAL, "Usually fine; position and page breaks can differ from Word.")
                feat("Tracked changes", cnt(doc, "<w:ins ") + cnt(doc, "<w:del "), Level.OK, "Shown.")
                feat("Comments", names.count { it == "word/comments.xml" }, Level.OK, "Supported.")
                feat("Equations", cnt(doc, "<m:oMath>"), Level.OK, "Supported.")
                feat("Custom XML data", names.count { it.startsWith("customXml/") }, Level.INFO, "Lost on save by plain LibreOffice; kept by the Dokinote save path (planned).")
                feat("3D models", cnt(doc, "am3d:"), Level.UNSUPPORTED, "Not shown.")
            } else {
                val pptPartRe = Regex("ppt/(slides|slideLayouts|slideMasters|notesSlides|notesMasters)/[^/]+\\.xml")
                val parts = names.filter { pptPartRe.matches(it) }
                val fontRe = Regex("<a:(latin|ea|cs|sym) typeface=\"([^\"]*)\"")
                val slides = StringBuilder()
                val texts = HashMap<String, String>()
                for (p in parts) {
                    val x = text(p)
                    texts[p] = x
                    if (p.startsWith("ppt/slides/")) slides.append(x)
                }
                val sc = scripts(Regex("<a:t>([^<]*)</a:t>"), slides.toString())
                var tokenMajor = 0
                var tokenMinor = 0
                for (p in parts) {
                    val x = texts[p] ?: ""
                    for (m in fontRe.findAll(x)) {
                        val kind = m.groupValues[1]
                        val v = m.groupValues[2]
                        if (kind == "ea" && !sc.first) continue
                        if (kind == "cs" && !sc.second) continue
                        when {
                            v.startsWith("+mj") -> tokenMajor++
                            v.startsWith("+mn") -> tokenMinor++
                            else -> addFont(v)
                        }
                    }
                }
                if (tokenMajor > 0) addFont(major, tokenMajor)
                if (tokenMinor > 0) addFont(minor, tokenMinor)
                for (m in Regex("<p:embeddedFont>\\s*<p:font typeface=\"([^\"]+)\"").findAll(text("ppt/presentation.xml"))) {
                    embedded.add(unescape(m.groupValues[1]).lowercase())
                }
                val s = slides.toString()
                fun feat(name: String, count: Int, level: Level, note: String) {
                    if (count > 0) features.add(FeatureNote(name, count, level, note))
                }
                feat("Morph transitions", cnt(s, "morph"), Level.UNSUPPORTED, "Shown as a plain slide change.")
                feat("Transitions", cnt(s, "<p:transition"), Level.PARTIAL, "Not played in the viewer.")
                feat("Animations", cnt(s, "<p:timing"), Level.PARTIAL, "Not played in the viewer.")
                feat("Video and audio", cn(Regex(".*\\.(mp4|m4v|mov|wmv|avi|mp3|wav|m4a)$", RegexOption.IGNORE_CASE)), Level.PARTIAL, "Not played; the poster picture is shown.")
                feat("SmartArt diagrams", cn(Regex("ppt/diagrams/data\\d*\\.xml")), Level.PARTIAL, "Shown from the picture saved in the file, when there is one.")
                feat("Extended charts", names.count { it.startsWith("ppt/charts/chartEx") }, Level.UNSUPPORTED, "LibreOffice cannot draw them.")
                feat("Charts", cn(Regex("ppt/charts/chart\\d+\\.xml")), Level.OK, "Drawn by LibreOffice.")
                feat("3D models", cnt(s, "am3d:") + cnt(s, "model3d"), Level.UNSUPPORTED, "Not shown.")
                feat("Macros (VBA)", names.count { it == "ppt/vbaProject.bin" }, Level.UNSUPPORTED, "Not run; kept in the file.")
            }

            val fonts = ArrayList<FontNeed>()
            for ((k, u) in uses.entries.sortedByDescending { it.value }) {
                val name = display[k] ?: k
                val look = lookalikes[k]
                val st = when {
                    installed.contains(k) -> FontStatus.INSTALLED
                    look != null && installed.contains(look.lowercase()) -> FontStatus.LOOKALIKE
                    embedded.contains(k) -> FontStatus.EMBEDDED
                    else -> FontStatus.MISSING
                }
                fonts.add(FontNeed(name, u, st, if (st == FontStatus.LOOKALIKE) look else null))
            }
            CompatReport(kind, generator, compatMode, fonts, features)
        }
    }
}
