package app.dokinote.office.slides

import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

/** How one slide is entered in a slide show. [dx]/[dy] is the direction the moving slide travels (-1, 0 or 1). */
class SlideTransition(
    val kind: Kind,
    val dx: Int = 0,
    val dy: Int = 0,
    /** For split: true = the cut runs along the horizontal axis. For zoom/split: true = opens from the centre. */
    val horizontal: Boolean = false,
    val outwards: Boolean = true,
    val durationMs: Int = 600,
    /** The file's own name for the effect, for display ("morph", "vortex", ...). */
    val name: String = "",
    /** The effect is approximated by a fade. */
    val approximated: Boolean = false,
) {
    enum class Kind { CUT, FADE, PUSH, WIPE, COVER, PULL, SPLIT, ZOOM }
}

/** What the engine does not tell us about a slide, read from the file itself. */
class SlideMeta(
    val title: String,
    val hidden: Boolean,
    val notes: String,
    val transition: SlideTransition?,
    /** Auto-advance after this many ms in a slide show (kiosk decks); null = on tap only. */
    val advanceAfterMs: Int?,
)

/**
 * Reads slide order, titles, hidden flags, speaker notes and transitions from a .pptx / .pptm / .ppsx. Plain JDK, no
 * Android classes, so it can be tested on a desktop. Returns null for anything that is not an OOXML presentation
 * (.ppt, .odp); the viewer then works without this information.
 */
object PptxMeta {
    private const val NS_P = "http://schemas.openxmlformats.org/presentationml/2006/main"
    private const val NS_A = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val NS_R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val NS_MC = "http://schemas.openxmlformats.org/markup-compatibility/2006"
    private const val NS_P14 = "http://schemas.microsoft.com/office/powerpoint/2010/main"
    private const val MAX_SLIDES = 600
    private const val MAX_PART_BYTES = 2_000_000L

    fun read(file: File): List<SlideMeta>? {
        val ext = file.extension.lowercase()
        if (ext != "pptx" && ext != "pptm" && ext != "ppsx" && ext != "potx") return null
        return try {
            ZipFile(file).use { zip -> readZip(zip) }
        } catch (_: Exception) {
            null
        }
    }

    private fun readZip(zip: ZipFile): List<SlideMeta>? {
        val presentation = bytes(zip, "ppt/presentation.xml") ?: return null
        val rels = relationships(bytes(zip, "ppt/_rels/presentation.xml.rels"))
        val order = parseSlideList(presentation)
        if (order.isEmpty()) return null
        val out = ArrayList<SlideMeta>()
        for (rid in order.take(MAX_SLIDES)) {
            val target = rels[rid]?.target
            val path = target?.let { resolve("ppt/", it) }
            val slideXml = path?.let { bytes(zip, it) }
            if (path == null || slideXml == null) {
                out.add(SlideMeta("", false, "", null, null))
                continue
            }
            val s = parseSlide(slideXml)
            var notes = ""
            val slideRels = relationships(bytes(zip, relsPathOf(path)))
            val notesRel = slideRels.values.firstOrNull { it.type.endsWith("/notesSlide") }
            if (notesRel != null) {
                val notesPath = resolve(path.substringBeforeLast('/') + "/", notesRel.target)
                bytes(zip, notesPath)?.let { notes = parseNotes(it) }
            }
            out.add(SlideMeta(s.title, s.hidden, notes, s.transition, s.advanceAfterMs))
        }
        return out
    }

    // ------------------------------------------------------------------ zip helpers

    private fun bytes(zip: ZipFile, name: String): ByteArray? {
        val e = zip.getEntry(name) ?: return null
        if (e.size > MAX_PART_BYTES) return null
        return zip.getInputStream(e).use { it.readBytes() }
    }

    private class Rel(val type: String, val target: String)

    private fun relationships(xml: ByteArray?): Map<String, Rel> {
        if (xml == null) return emptyMap()
        val map = LinkedHashMap<String, Rel>()
        sax(xml, object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) {
                if (localName == "Relationship") {
                    val id = a.getValue("Id") ?: return
                    map[id] = Rel(a.getValue("Type") ?: "", a.getValue("Target") ?: return)
                }
            }
        })
        return map
    }

    private fun relsPathOf(part: String): String =
        part.substringBeforeLast('/') + "/_rels/" + part.substringAfterLast('/') + ".rels"

    /** "ppt/" + "slides/slide1.xml" -> "ppt/slides/slide1.xml"; "../notesSlides/n.xml" is resolved against the folder. */
    fun resolve(baseDir: String, target: String): String {
        if (target.startsWith("/")) return target.removePrefix("/")
        val parts = ArrayList<String>()
        for (p in (baseDir + target).split('/')) {
            when (p) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(p)
            }
        }
        return parts.joinToString("/")
    }

    // ------------------------------------------------------------------ XML

    private fun sax(xml: ByteArray, handler: DefaultHandler) {
        val f = SAXParserFactory.newInstance()
        f.isNamespaceAware = true
        runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        val parser = f.newSAXParser()
        val reader = parser.xmlReader
        reader.entityResolver = EntityResolver { _, _ -> InputSource(ByteArrayInputStream(ByteArray(0))) }
        reader.contentHandler = handler
        reader.errorHandler = handler
        reader.parse(InputSource(ByteArrayInputStream(xml) as InputStream))
    }

    private fun parseSlideList(xml: ByteArray): List<String> {
        val ids = ArrayList<String>()
        try {
            sax(xml, object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) {
                    if (localName == "sldId" && uri == NS_P) a.getValue(NS_R, "id")?.let { ids.add(it) }
                }
            })
        } catch (_: Exception) {
        }
        return ids
    }

    private class SlideParse {
        var title = ""
        var hidden = false
        var transition: SlideTransition? = null
        var advanceAfterMs: Int? = null
    }

    private fun parseSlide(xml: ByteArray): SlideParse {
        val r = SlideParse()
        var plain: SlideTransition? = null
        var fallback: SlideTransition? = null
        var choice: SlideTransition? = null
        var plainAdv: Int? = null
        var fallbackAdv: Int? = null
        var choiceAdv: Int? = null
        try {
            sax(xml, object : DefaultHandler() {
                var depth = 0
                var inChoice = 0
                var inFallback = 0
                var inShape = 0
                var shapeIsTitle = false
                var inTrans = 0
                var transDur = -1
                var transSpd = ""
                var transAdv: Int? = null
                var transSeen = false
                var inText = false
                val text = StringBuilder()
                val titleText = StringBuilder()
                var firstTitleDone = false
                var paraOpen = false

                override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) {
                    depth++
                    val ln = localName ?: return
                    when {
                        depth == 1 && ln == "sld" -> r.hidden = a.getValue("show") == "0"
                        uri == NS_MC && ln == "Choice" -> inChoice++
                        uri == NS_MC && ln == "Fallback" -> inFallback++
                        uri == NS_P && ln == "sp" -> {
                            inShape++
                            shapeIsTitle = false
                            text.setLength(0)
                        }
                        uri == NS_P && ln == "ph" && inShape > 0 -> {
                            val t = a.getValue("type")
                            if (t == "title" || t == "ctrTitle") shapeIsTitle = true
                        }
                        uri == NS_A && ln == "p" && inShape > 0 && shapeIsTitle -> {
                            if (paraOpen && text.isNotEmpty()) text.append(' ')
                            paraOpen = true
                        }
                        uri == NS_A && ln == "t" && inShape > 0 -> inText = true
                        uri == NS_P && ln == "transition" -> {
                            inTrans++
                            transSeen = false
                            transSpd = a.getValue("spd") ?: "fast"
                            transDur = a.getValue(NS_P14, "dur")?.toIntOrNull() ?: -1
                            transAdv = a.getValue("advTm")?.toIntOrNull()
                            val adv = transAdv
                            when {
                                inFallback > 0 -> fallbackAdv = adv
                                inChoice > 0 -> choiceAdv = adv
                                else -> plainAdv = adv
                            }
                        }
                        inTrans > 0 && !transSeen && depth > 0 -> {
                            transSeen = true
                            val t = buildTransition(uri, ln, a, transSpd, transDur)
                            when {
                                inFallback > 0 -> if (fallback == null) fallback = t
                                inChoice > 0 -> if (choice == null) choice = t
                                else -> if (plain == null) plain = t
                            }
                        }
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (inText && shapeIsTitle && !firstTitleDone) text.append(ch, start, length)
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    val ln = localName
                    when {
                        uri == NS_A && ln == "t" -> inText = false
                        uri == NS_MC && ln == "Choice" -> inChoice--
                        uri == NS_MC && ln == "Fallback" -> inFallback--
                        uri == NS_P && ln == "transition" -> inTrans--
                        uri == NS_P && ln == "sp" -> {
                            inShape--
                            if (shapeIsTitle && !firstTitleDone && text.isNotBlank()) {
                                titleText.append(text.toString().trim())
                                firstTitleDone = true
                            }
                            shapeIsTitle = false
                            paraOpen = false
                        }
                    }
                    depth--
                }

                override fun endDocument() {
                    r.title = titleText.toString().replace(Regex("\\s+"), " ").trim()
                }
            })
        } catch (_: Exception) {
            // keep whatever was read
        }
        r.transition = plain ?: fallback ?: choice
        r.advanceAfterMs = plainAdv ?: fallbackAdv ?: choiceAdv
        return r
    }

    private fun buildTransition(uri: String?, name: String, a: Attributes, spd: String, dur: Int): SlideTransition {
        val ms = (if (dur > 0) dur else when (spd) { "slow" -> 1000; "med" -> 750; else -> 500 }).coerceIn(250, 1400)
        fun dir(): Pair<Int, Int> {
            val d = a.getValue("dir") ?: "l"
            var dx = 0
            var dy = 0
            for (c in d) {
                when (c) {
                    'l' -> dx = -1
                    'r' -> dx = 1
                    'u' -> dy = -1
                    'd' -> dy = 1
                }
            }
            return if (dx == 0 && dy == 0) (-1 to 0) else (dx to dy)
        }
        return when (name) {
            "cut" -> SlideTransition(SlideTransition.Kind.CUT, durationMs = 0, name = name)
            "fade" -> SlideTransition(SlideTransition.Kind.FADE, durationMs = ms, name = name)
            "push" -> dir().let { SlideTransition(SlideTransition.Kind.PUSH, it.first, it.second, durationMs = ms, name = name) }
            "wipe" -> dir().let { SlideTransition(SlideTransition.Kind.WIPE, it.first, it.second, durationMs = ms, name = name) }
            "cover" -> dir().let { SlideTransition(SlideTransition.Kind.COVER, it.first, it.second, durationMs = ms, name = name) }
            "pull" -> dir().let { SlideTransition(SlideTransition.Kind.PULL, it.first, it.second, durationMs = ms, name = name) }
            "split" -> SlideTransition(
                SlideTransition.Kind.SPLIT,
                horizontal = a.getValue("orient") != "vert",
                outwards = a.getValue("dir") != "in",
                durationMs = ms, name = name,
            )
            "zoom" -> SlideTransition(
                SlideTransition.Kind.ZOOM, outwards = a.getValue("dir") != "in", durationMs = ms, name = name,
            )
            // Everything else (dissolve, blinds, checker, circle, vortex, morph, ...) is shown as a fade.
            else -> SlideTransition(SlideTransition.Kind.FADE, durationMs = ms, name = name, approximated = true)
        }
    }

    private fun parseNotes(xml: ByteArray): String {
        val paragraphs = ArrayList<String>()
        try {
            sax(xml, object : DefaultHandler() {
                var inShape = 0
                var isBody = false
                var inText = false
                val cur = StringBuilder()
                var inPara = false

                override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) {
                    when {
                        uri == NS_P && localName == "sp" -> { inShape++; isBody = false }
                        uri == NS_P && localName == "ph" && inShape > 0 -> if (a.getValue("type") == "body") isBody = true
                        uri == NS_A && localName == "p" && inShape > 0 -> { inPara = true; cur.setLength(0) }
                        uri == NS_A && localName == "t" && inShape > 0 -> inText = true
                        uri == NS_A && localName == "br" && inPara -> cur.append('\n')
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (inText && isBody) cur.append(ch, start, length)
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    when {
                        uri == NS_A && localName == "t" -> inText = false
                        uri == NS_A && localName == "p" && inShape > 0 -> {
                            if (isBody) paragraphs.add(cur.toString())
                            inPara = false
                            cur.setLength(0)
                        }
                        uri == NS_P && localName == "sp" -> { inShape--; isBody = false }
                    }
                }
            })
        } catch (_: Exception) {
        }
        return paragraphs.joinToString("\n").trim()
    }
}
