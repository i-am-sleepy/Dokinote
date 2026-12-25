package app.dokinote.office.slides.anim

/** When a node starts, relative to its parent. */
sealed class Begin {
    data class At(val seconds: Double) : Begin()
    data object Indefinite : Begin()
    /** [ref] is the id of the node or shape the event comes from (null = the slide show itself: next click). */
    data class Event(val ref: String?, val trigger: String, val offset: Double) : Begin()
}

/**
 * How a text build ("by word", "by letter", ...) is timed, as the pptx file states it: the engine's JSON leaves the gap
 * between two words out. [type] is the file's own letter code: el (paragraph), wd (word), lt (letter). [pct] is a fraction
 * of the effect's duration (PowerPoint's "% delay between letters"), [abs] seconds.
 */
class IterSpec(val type: String, val abs: Double?, val pct: Double?)

/**
 * One node of the animation timeline as LibreOffice exports it (SMIL: par, seq, iterate, set, animate, animateMotion,
 * animateTransform, animateColor, transitionFilter). Parsed from the engine's `animations` JSON.
 */
class AnimNode(
    val id: String,
    /** Lower case: par, seq, iterate, animate, set, animatemotion, animatecolor, animatetransform, transitionfilter. */
    val kind: String,
    val begin: List<Begin>,
    /** Seconds; infinity for "indefinite" / "media"; null when not given. */
    val dur: Double?,
    val fill: String?,
    val fillDefault: String?,
    val accelerate: Double,
    val decelerate: Double,
    val autoReverse: Boolean,
    val repeatCount: Double,
    val repeatDur: Double?,
    /** MainSequence, InteractiveSequence, OnClick, WithPrevious, AfterPrevious, TimingRoot. */
    val nodeType: String?,
    /** Entrance, Exit, Emphasis, MotionPath, ... */
    val presetClass: String?,
    val presetId: String?,
    /** A shape hash, or "hash_N" for paragraph N of a shape. */
    val target: String?,
    val subItem: String?,
    val attribute: String?,
    val values: List<String>,
    val from: String?,
    val to: String?,
    val by: String?,
    val keyTimes: List<Double>,
    val calcMode: String?,
    val additive: String?,
    val path: String?,
    val transformType: String?,
    val filterType: String?,
    val filterSubType: String?,
    val filterOut: Boolean,
    val filterReverse: Boolean,
    val iterateType: String?,
    /** Seconds between two pieces of a text build; 0 when the engine gave none. */
    val iterateInterval: Double,
    /** The engine says there is a gap between pieces but not how long it is (its JSON writes an empty string). */
    val iterateIntervalLost: Boolean,
    /** From the pptx file when it was read: seconds / fraction of the effect's duration. */
    val iterateAbs: Double?,
    val iteratePct: Double?,
    /** For colour animations: "rgb" / "hsl", and "clockwise" / "counterClockwise". */
    val colorSpace: String?,
    val colorDirection: String?,
    val children: List<AnimNode>,
) {
    val isHold: Boolean get() = fill.equals("hold", true) || fill.equals("freeze", true)
}

object AnimTree {
    /**
     * [json] is the `animations` object of a slide (it has a `root`). [iterates] are the text builds of the same slide
     * as the pptx file lists them, in order; they are used only when they match the engine's builds one to one.
     */
    fun parse(json: String, iterates: List<IterSpec> = emptyList()): AnimNode? {
        val m = MiniJson.parse(json) as? Map<*, *> ?: return null
        val root = m["root"] as? Map<*, *> ?: return null
        val kinds = ArrayList<String?>()
        collectIterateTypes(root, kinds)
        val usable = iterates.size == kinds.size && iterates.indices.all { codeOf(kinds[it]) == iterates[it].type }
        return node(root, null, if (usable) ArrayDeque(iterates) else null)
    }

    /** The shapes (or paragraphs) whose text builds by word or by letter: their pictures have to be cut into pieces. */
    fun textBuildTargets(root: AnimNode): Set<String> {
        val out = LinkedHashSet<String>()
        fun walk(n: AnimNode) {
            if ((n.iterateType.equals("ByWord", true) || n.iterateType.equals("ByLetter", true))) n.target?.let { out.add(it) }
            for (c in n.children) walk(c)
        }
        walk(root)
        return out
    }

    private fun codeOf(engine: String?): String? = when (engine) {
        "ByParagraph" -> "el"
        "ByWord" -> "wd"
        "ByLetter" -> "lt"
        else -> null
    }

    private fun collectIterateTypes(m: Map<*, *>, out: MutableList<String?>) {
        if (str(m, "iterateType") != null) out.add(str(m, "iterateType"))
        for (c in (m["children"] as? List<*>).orEmpty()) if (c is Map<*, *>) collectIterateTypes(c, out)
    }

    private fun str(m: Map<*, *>, k: String): String? = (m[k] as? String)?.takeIf { it.isNotEmpty() }
    private fun dbl(m: Map<*, *>, k: String, d: Double): Double = when (val v = m[k]) {
        is Double -> v
        is String -> seconds(v) ?: v.toDoubleOrNull() ?: d
        else -> d
    }

    fun seconds(s: String): Double? {
        val t = s.trim()
        if (t == "indefinite" || t == "media") return Double.POSITIVE_INFINITY
        if (t.endsWith("s")) return t.dropLast(1).toDoubleOrNull()
        return null
    }

    private fun begins(raw: String?): List<Begin> {
        if (raw == null) return listOf(Begin.At(0.0))
        return raw.split(';').mapNotNull { tok ->
            val t = tok.trim()
            if (t.isEmpty()) return@mapNotNull null
            if (t == "indefinite") return@mapNotNull Begin.Indefinite
            seconds(t)?.let { return@mapNotNull Begin.At(it) }
            // [id.]Trigger[+offset]
            val plus = t.indexOf('+')
            val head = if (plus >= 0) t.substring(0, plus) else t
            val off = if (plus >= 0) (seconds(t.substring(plus + 1)) ?: 0.0) else 0.0
            val dot = head.lastIndexOf('.')
            if (dot >= 0) Begin.Event(head.substring(0, dot), head.substring(dot + 1), off) else Begin.Event(null, head, off)
        }.ifEmpty { listOf(Begin.At(0.0)) }
    }

    private fun list(s: String?): List<String> = if (s.isNullOrEmpty()) emptyList() else s.split(';').map { it.trim() }

    private fun node(m: Map<*, *>, parent: AnimNode?, specs: ArrayDeque<IterSpec>?): AnimNode {
        val dur: Double? = (m["dur"] as? String)?.let { seconds(it) }
        val repeat: Double = when (val r = m["repeatCount"]) {
            is String -> if (r == "indefinite") Double.POSITIVE_INFINITY else r.toDoubleOrNull() ?: 1.0
            is Double -> r
            else -> 1.0
        }
        val spec = if (str(m, "iterateType") != null) specs?.removeFirstOrNull() else null
        val kids = ArrayList<AnimNode>()
        val kidMaps = (m["children"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
        // children need the parent to exist only for inheritance of fillDefault, which we resolve while parsing:
        val me = AnimNode(
            id = str(m, "id") ?: "", kind = (str(m, "nodeName") ?: "par").lowercase(),
            begin = begins(m["begin"] as? String), dur = dur, fill = str(m, "fill"),
            fillDefault = str(m, "fillDefault") ?: parent?.fillDefault,
            accelerate = dbl(m, "accelerate", 0.0), decelerate = dbl(m, "decelerate", 0.0),
            autoReverse = m["autoreverse"].let { it == "true" || it == "1" || it == true },
            repeatCount = repeat, repeatDur = (m["repeatDur"] as? String)?.let { seconds(it) },
            nodeType = str(m, "nodeType"), presetClass = str(m, "presetClass"), presetId = str(m, "presetId"),
            target = str(m, "targetElement"), subItem = str(m, "subItem"), attribute = str(m, "attributeName"),
            values = list(str(m, "values")), from = str(m, "from"), to = str(m, "to"), by = str(m, "by"),
            keyTimes = list(str(m, "keyTimes")).mapNotNull { it.toDoubleOrNull() },
            calcMode = str(m, "calcMode"), additive = str(m, "additive"), path = str(m, "path"),
            transformType = str(m, "transformType"),
            filterType = str(m, "transitionType"), filterSubType = str(m, "transitionSubType"),
            filterOut = str(m, "transitionMode") == "out", filterReverse = str(m, "transitionDirection") == "reverse",
            iterateType = str(m, "iterateType"), iterateInterval = dbl(m, "iterateInterval", 0.0),
            iterateIntervalLost = m.containsKey("iterateInterval") && dbl(m, "iterateInterval", 0.0) == 0.0,
            iterateAbs = spec?.abs, iteratePct = spec?.pct,
            colorSpace = str(m, "colorInterpolation"), colorDirection = str(m, "colorInterpolationDirection"),
            children = kids,
        )
        for (km in kidMaps) kids.add(node(km, me, specs))
        return me
    }
}
