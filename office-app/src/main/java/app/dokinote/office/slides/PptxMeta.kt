package app.dokinote.office.slides

import app.dokinote.office.slides.anim.IterSpec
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
    /** For wheel: the number of spokes. */
    val spokes: Int = 4,
) {
    /** EFFECT: one of the shapes / 3-D scenes of [TransitionMasks] and [TransitionScenes], picked by [name]. */
    enum class Kind { CUT, FADE, PUSH, WIPE, COVER, PULL, SPLIT, ZOOM, MORPH, EFFECT }
}

enum class ShapeKind { SHAPE, PICTURE, GROUP, TABLE, VIDEO, AUDIO }

/**
 * An object on a slide, positioned as fractions (0..1) of the slide. [key] is what makes two objects "the same" on
 * two slides besides their name: the picture file, or the text. [media] is the zip path of an embedded video / audio.
 */
class ShapeBox(
    val name: String,
    val kind: ShapeKind,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val rotation: Float,
    val key: String,
    val media: String?,
    /** The shape id, which the slide's animation timeline refers to (-1 = unknown). */
    val id: Int = -1,
) {
    /** How the file wants this video / audio clip played; null when it says nothing. */
    var cue: MediaCue? = null

    internal var trim0 = 0
    internal var trim1 = 0
}

/**
 * Playing instructions for a clip. [auto]: it starts by itself when the slide appears (the first animation step is
 * automatic and calls "play"); the trim values are milliseconds cut from the start and from the end of the clip.
 */
class MediaCue(
    val auto: Boolean,
    val loop: Boolean,
    val muted: Boolean,
    /** 0..1 */
    val volume: Float,
    val trimStartMs: Int,
    val trimEndMs: Int,
)

/** What the engine does not tell us about a slide, read from the file itself. */
class SlideMeta(
    val title: String,
    val hidden: Boolean,
    val notes: String,
    val transition: SlideTransition?,
    /** Auto-advance after this many ms in a slide show (kiosk decks); null = on tap only. */
    val advanceAfterMs: Int?,
    /** Positioned top-level objects (those that carry their own position), for morph and for media buttons. */
    val shapes: List<ShapeBox> = emptyList(),
    /** The text builds (by paragraph / word / letter) of the slide's animations in file order, with their timing. */
    val iterates: List<IterSpec> = emptyList(),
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
    private const val NS_P159 = "http://schemas.microsoft.com/office/powerpoint/2015/09/main"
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
        val pres = parseSlideList(presentation)
        val order = pres.ids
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
            val slideRels = relationships(bytes(zip, relsPathOf(path)))
            val s = parseSlide(slideXml, slideRels, path.substringBeforeLast('/') + "/", pres.cx, pres.cy)
            var notes = ""
            val notesRel = slideRels.values.firstOrNull { it.type.endsWith("/notesSlide") }
            if (notesRel != null) {
                val notesPath = resolve(path.substringBeforeLast('/') + "/", notesRel.target)
                bytes(zip, notesPath)?.let { notes = parseNotes(it) }
            }
            out.add(SlideMeta(s.title, s.hidden, notes, s.transition, s.advanceAfterMs, s.shapes, s.iterates))
        }
        return out
    }

    // ------------------------------------------------------------------ zip helpers

    private fun bytes(zip: ZipFile, name: String): ByteArray? {
        val e = zip.getEntry(name) ?: return null
        if (e.size > MAX_PART_BYTES) return null
        return zip.getInputStream(e).use { it.readBytes() }
    }

    private class Rel(val type: String, val target: String, val external: Boolean = false)

    private fun relationships(xml: ByteArray?): Map<String, Rel> {
        if (xml == null) return emptyMap()
        val map = LinkedHashMap<String, Rel>()
        sax(xml, object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) {
                if (localName == "Relationship") {
                    val id = a.getValue("Id") ?: return
                    map[id] = Rel(a.getValue("Type") ?: "", a.getValue("Target") ?: return, a.getValue("TargetMode") == "External")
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

    private class PresInfo(val ids: List<String>, val cx: Long, val cy: Long)

    private fun parseSlideList(xml: ByteArray): PresInfo {
        val ids = ArrayList<String>()
        var cx = 0L
        var cy = 0L
        try {
            sax(xml, object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) {
                    if (uri != NS_P) return
                    if (localName == "sldId") a.getValue(NS_R, "id")?.let { ids.add(it) }
                    if (localName == "sldSz") {
                        cx = a.getValue("cx")?.toLongOrNull() ?: 0L
                        cy = a.getValue("cy")?.toLongOrNull() ?: 0L
                    }
                }
            })
        } catch (_: Exception) {
        }
        return PresInfo(ids, cx, cy)
    }

    private class SlideParse {
        var title = ""
        var hidden = false
        var transition: SlideTransition? = null
        var advanceAfterMs: Int? = null
        val shapes = ArrayList<ShapeBox>()
        val iterates = ArrayList<IterSpec>()
    }

    private class ShapeRec(var kind: ShapeKind, val depth: Int) {
        var name = ""
        var id = -1
        var trimStart = 0
        var trimEnd = 0
        var x = 0L
        var y = 0L
        var cx = 0L
        var cy = 0L
        var hasOff = false
        var hasExt = false
        var rot = 0f
        var blip: String? = null
        var mediaRid: String? = null
        var mediaRid2: String? = null
        val text = StringBuilder()
    }

    private fun parseSlide(xml: ByteArray, rels: Map<String, Rel>, slideDir: String, sldW: Long, sldH: Long): SlideParse {
        val r = SlideParse()
        var plain: SlideTransition? = null
        var fallback: SlideTransition? = null
        var choice: SlideTransition? = null
        var plainAdv: Int? = null
        var fallbackAdv: Int? = null
        var choiceAdv: Int? = null
        val played = HashMap<Int, Int>() // shape id -> first click group that plays it
        val nodeOpts = HashMap<Int, FloatArray>() // shape id -> volume, mute, loop
        var autoFirst = false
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
                val stack = ArrayList<String>()
                var rec: ShapeRec? = null

                // The animation timeline: which clips it plays, and whether it does so by itself.
                var tnDepth = 0
                var mainSeqDepth = -1
                var group = -1
                val groupAuto = ArrayList<Boolean>()
                var inCmdPlay = false
                var inIterate = false
                var iterType = "el"
                var iterAbs: Double? = null
                var iterPct: Double? = null
                var inMediaNode = 0
                var nodeVol = 0.5f
                var nodeMute = false
                var nodeLoop = false

                private fun trackStart(uri: String?, ln: String, a: Attributes) {
                    val parent = stack.lastOrNull()
                    stack.add(ln)
                    val cur = rec
                    if (cur == null) {
                        if (uri == NS_P && parent == "spTree") {
                            val kind = when (ln) {
                                "sp", "graphicFrame" -> ShapeKind.SHAPE
                                "pic" -> ShapeKind.PICTURE
                                "grpSp" -> ShapeKind.GROUP
                                else -> null
                            }
                            if (kind != null) rec = ShapeRec(kind, stack.size)
                        }
                        return
                    }
                    when {
                        uri == NS_P && ln == "cNvPr" && cur.id < 0 -> {
                            cur.name = a.getValue("name") ?: ""
                            cur.id = a.getValue("id")?.toIntOrNull() ?: -1
                        }
                        uri == NS_P14 && ln == "trim" -> {
                            cur.trimStart = a.getValue("st")?.toDoubleOrNull()?.toInt() ?: 0
                            cur.trimEnd = a.getValue("end")?.toDoubleOrNull()?.toInt() ?: 0
                        }
                        ln == "xfrm" && !cur.hasOff -> cur.rot = (a.getValue("rot")?.toFloatOrNull() ?: 0f) / 60000f
                        uri == NS_A && ln == "off" && !cur.hasOff -> {
                            cur.x = a.getValue("x")?.toLongOrNull() ?: 0L
                            cur.y = a.getValue("y")?.toLongOrNull() ?: 0L
                            cur.hasOff = true
                        }
                        uri == NS_A && ln == "ext" && cur.hasOff && !cur.hasExt && a.getValue("cx") != null -> {
                            cur.cx = a.getValue("cx")?.toLongOrNull() ?: 0L
                            cur.cy = a.getValue("cy")?.toLongOrNull() ?: 0L
                            cur.hasExt = true
                        }
                        uri == NS_A && ln == "blip" -> if (cur.blip == null) cur.blip = a.getValue(NS_R, "embed")
                        uri == NS_A && ln == "videoFile" -> { cur.kind = ShapeKind.VIDEO; cur.mediaRid = a.getValue(NS_R, "link") }
                        uri == NS_A && ln == "audioFile" -> { cur.kind = ShapeKind.AUDIO; cur.mediaRid = a.getValue(NS_R, "link") }
                        uri == NS_P14 && ln == "media" -> cur.mediaRid2 = a.getValue(NS_R, "embed")
                        uri == NS_A && ln == "tbl" -> cur.kind = ShapeKind.TABLE
                    }
                }

                private fun trackEnd() {
                    val cur = rec
                    if (cur != null && stack.size == cur.depth) {
                        rec = null
                        if (cur.hasOff && cur.hasExt && sldW > 0 && sldH > 0 && cur.cx > 0 && cur.cy > 0) {
                            r.shapes.add(finishShape(cur, rels, slideDir, sldW, sldH))
                        }
                    }
                    if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                }

                override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) {
                    depth++
                    val ln = localName ?: return
                    trackStart(uri, ln, a)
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
                        uri == NS_P && ln == "cTn" -> {
                            tnDepth++
                            if (a.getValue("nodeType") == "mainSeq") mainSeqDepth = tnDepth
                            else if (mainSeqDepth > 0 && tnDepth == mainSeqDepth + 1) {
                                group++
                                groupAuto.add(false)
                            }
                            if (inMediaNode > 0 && a.getValue("repeatCount") == "indefinite") nodeLoop = true
                        }
                        uri == NS_P && ln == "cond" && a.getValue("evt") == "onBegin" && group >= 0 && tnDepth == mainSeqDepth + 1 ->
                            groupAuto[group] = true
                        uri == NS_P && ln == "cmd" -> inCmdPlay = a.getValue("cmd")?.startsWith("play") == true
                        uri == NS_P && ln == "iterate" -> {
                            inIterate = true
                            iterType = a.getValue("type") ?: "el"
                            iterAbs = null
                            iterPct = null
                        }
                        // The gap between two pieces: a share (in 1/1000 %) of the effect's duration, or an absolute time (ms).
                        uri == NS_P && ln == "tmPct" && inIterate -> iterPct = (a.getValue("val")?.toDoubleOrNull() ?: 0.0) / 100000.0
                        uri == NS_P && ln == "tmAbs" && inIterate -> iterAbs = (a.getValue("val")?.toDoubleOrNull() ?: 0.0) / 1000.0
                        uri == NS_P && ln == "cMediaNode" -> {
                            inMediaNode++
                            nodeVol = (a.getValue("vol")?.toFloatOrNull() ?: 50000f) / 100000f
                            nodeMute = a.getValue("mute") == "1"
                            nodeLoop = false
                        }
                        uri == NS_P && ln == "spTgt" -> {
                            val spid = a.getValue("spid")?.toIntOrNull()
                            if (spid != null) {
                                if (inCmdPlay && (played[spid] ?: Int.MAX_VALUE) > group) played[spid] = group
                                if (inMediaNode > 0) nodeOpts[spid] = floatArrayOf(nodeVol, if (nodeMute) 1f else 0f, if (nodeLoop) 1f else 0f)
                            }
                        }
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
                    val cur = rec
                    if (inText && cur != null && cur.kind == ShapeKind.SHAPE) cur.text.append(ch, start, length)
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    val ln = localName
                    if (ln != null) trackEnd()
                    when {
                        uri == NS_A && ln == "t" -> inText = false
                        uri == NS_MC && ln == "Choice" -> inChoice--
                        uri == NS_MC && ln == "Fallback" -> inFallback--
                        uri == NS_P && ln == "transition" -> inTrans--
                        uri == NS_P && ln == "cTn" -> {
                            tnDepth--
                            if (tnDepth < mainSeqDepth) mainSeqDepth = -1
                        }
                        uri == NS_P && ln == "cmd" -> inCmdPlay = false
                        uri == NS_P && ln == "iterate" -> {
                            inIterate = false
                            r.iterates.add(IterSpec(iterType, iterAbs, iterPct))
                        }
                        uri == NS_P && ln == "cMediaNode" -> inMediaNode--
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
                    autoFirst = groupAuto.firstOrNull() == true
                }
            })
        } catch (_: Exception) {
            // keep whatever was read
        }
        // Morph is kept even though the file also offers a plain fade for old programs.
        // The 2010+ effect wins over its old-style fallback whenever we can draw it (or it is morph); if not, the fallback is
        // what PowerPoint itself chose for older readers.
        r.transition = plain ?: choice?.takeIf { it.kind == SlideTransition.Kind.MORPH || !it.approximated } ?: fallback ?: choice
        r.advanceAfterMs = plainAdv ?: fallbackAdv ?: choiceAdv
        for (sh in r.shapes) {
            if ((sh.kind != ShapeKind.VIDEO && sh.kind != ShapeKind.AUDIO) || sh.id < 0) continue
            val grp = played[sh.id]
            val opts = nodeOpts[sh.id]
            if (grp == null && opts == null && sh.trim0 == 0 && sh.trim1 == 0) continue
            sh.cue = MediaCue(
                auto = grp == 0 && autoFirst,
                loop = opts != null && opts[2] > 0f,
                muted = opts != null && opts[1] > 0f,
                volume = opts?.get(0) ?: 0.5f,
                trimStartMs = sh.trim0,
                trimEndMs = sh.trim1,
            )
        }
        return r
    }

    private val VIDEO_EXT = setOf("mp4", "m4v", "mov", "wmv", "avi", "mpg", "mpeg", "webm", "mkv", "3gp")

    private fun finishShape(cur: ShapeRec, rels: Map<String, Rel>, slideDir: String, sldW: Long, sldH: Long): ShapeBox {
        val picRel = cur.blip?.let { rels[it] }?.takeIf { !it.external }
        val picKey = picRel?.let { "img:" + resolve(slideDir, it.target) } ?: ""
        val mediaRel = cur.mediaRid?.let { rels[it] }?.takeIf { !it.external }
            ?: cur.mediaRid2?.let { rels[it] }?.takeIf { !it.external }
        val media = mediaRel?.let { resolve(slideDir, it.target) }
        var kind = cur.kind
        if (media != null && kind != ShapeKind.VIDEO && kind != ShapeKind.AUDIO) {
            kind = if (media.substringAfterLast('.', "").lowercase() in VIDEO_EXT) ShapeKind.VIDEO else ShapeKind.AUDIO
        }
        // A "video" that only links to a web address cannot be played here (no internet): it stays a picture.
        if ((kind == ShapeKind.VIDEO || kind == ShapeKind.AUDIO) && media == null) kind = ShapeKind.PICTURE
        val key = when (kind) {
            ShapeKind.SHAPE -> cur.text.toString().lowercase().replace(Regex("\\s+"), " ").trim().take(80)
            ShapeKind.PICTURE, ShapeKind.VIDEO, ShapeKind.AUDIO -> picKey
            else -> ""
        }
        return ShapeBox(
            cur.name, kind, cur.x.toFloat() / sldW, cur.y.toFloat() / sldH,
            cur.cx.toFloat() / sldW, cur.cy.toFloat() / sldH, cur.rot, key, media, cur.id,
        ).also { it.trim0 = cur.trimStart; it.trim1 = cur.trimEnd }
    }

    private fun buildTransition(uri: String?, name: String, a: Attributes, spd: String, dur: Int): SlideTransition {
        val raw = if (dur > 0) dur else when (spd) { "slow" -> 1000; "med" -> 750; else -> 500 }
        val ms = raw.coerceIn(250, 1400)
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
            "morph" -> SlideTransition(SlideTransition.Kind.MORPH, durationMs = raw.coerceIn(700, 2000), name = name)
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
            // PowerPoint 2010's pan and reveal are a push and a pull with a longer travel.
            "pan" -> dir().let { SlideTransition(SlideTransition.Kind.PUSH, it.first, it.second, durationMs = ms, name = name) }
            "reveal" -> dir().let { SlideTransition(SlideTransition.Kind.PULL, it.first, it.second, durationMs = ms, name = name) }
            else -> effect(name, a, ms, dir())
        }
    }

    /** Shapes and 3-D scenes (blinds, checker, circle, wheel, flip, doors, cube ...); anything unknown stays a fade. */
    private fun effect(name: String, a: Attributes, ms: Int, d: Pair<Int, Int>): SlideTransition {
        val dirName = a.getValue("dir")
        val known = name in TransitionMasks.names || name in TransitionScenes.names || name == "shred"
        if (!known) return SlideTransition(SlideTransition.Kind.FADE, durationMs = ms, name = name, approximated = true)
        // doors / window name the axis the other way round to the blinds family; shred is a pattern of bars.
        val horizontal = when (name) {
            "doors", "window" -> dirName == "horz"
            "shred" -> false
            else -> dirName != "vert"
        }
        val outwards = when (name) {
            "flythrough" -> dirName == "out"
            "warp" -> dirName != "in"
            else -> dirName != "in"
        }
        return SlideTransition(
            SlideTransition.Kind.EFFECT, d.first, d.second, horizontal = horizontal, outwards = outwards, durationMs = ms,
            name = if (name == "shred") "randomBar" else name,
            spokes = a.getValue("spokes")?.toIntOrNull() ?: 4,
        )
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
