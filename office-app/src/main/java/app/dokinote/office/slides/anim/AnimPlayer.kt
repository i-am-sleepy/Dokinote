package app.dokinote.office.slides.anim

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** An object's position and size on the slide, as fractions of the slide. */
class Box(val x: Double, val y: Double, val w: Double, val h: Double) {
    val cx: Double get() = x + w / 2
    val cy: Double get() = y + h / 2
    fun contains(px: Double, py: Double) = px >= x && px <= x + w && py >= y && py <= y + h
}

/** A reveal / fade effect in progress on an object (PowerPoint's "Fade", "Wipe", ... entrance and exit effects). */
class FilterState(val type: String, val sub: String?, val progress: Double, val out: Boolean, val reverse: Boolean)

/**
 * For a wipe, the part of the object's picture that shows, as left, top, right, bottom fractions of it; null for other
 * effects. The engine calls it "BarWipe", "LeftToRight" or "TopToBottom", reversed for "from right" / "from bottom".
 * Exit wipes erase from the named edge (not yet compared with PowerPoint).
 */
fun FilterState.wipeRegion(): DoubleArray? {
    if (!type.equals("BarWipe", true)) return null
    val shown = (if (out) 1.0 - progress else progress).coerceIn(0.0, 1.0)
    val fromStart = reverse == out // entrance starts at the left / top unless reversed; an exit leaves the far side last
    val a = if (fromStart) 0.0 else 1.0 - shown
    val b = if (fromStart) shown else 1.0
    return if (sub.equals("TopToBottom", true)) doubleArrayOf(0.0, a, 1.0, b) else doubleArrayOf(a, 0.0, b, 1.0)
}

/** How many words and letters a text picture has, and which word each letter is in (see [TextPieces]). */
class PieceInfo(val words: Int, val letters: Int, val wordOfLetter: IntArray)

/** What the animations do to one object at one moment. Positions are centres, as fractions of the slide. */
class Props {
    var visible: Boolean? = null
    var cx: Double? = null
    var cy: Double? = null
    var w: Double? = null
    var h: Double? = null
    var rot = 0.0
    var skewX = 0.0
    var skewY = 0.0
    var opacity: Double? = null
    var dx = 0.0
    var dy = 0.0
    var sx = 1.0
    var sy = 1.0
    var filter: FilterState? = null
    var fillColor: ColorChange? = null
    var charColor: ColorChange? = null
    var lineColor: ColorChange? = null
    var bold = false

    /** Text built word by word / letter by letter: the state of each piece that an animation has touched, by index. */
    var words: HashMap<Int, Props>? = null
    var letters: HashMap<Int, Props>? = null

    val hasPieces: Boolean get() = words != null || letters != null

    fun copyFrom(o: Props) {
        visible = o.visible; cx = o.cx; cy = o.cy; w = o.w; h = o.h
        rot = o.rot; skewX = o.skewX; skewY = o.skewY; opacity = o.opacity
        dx = o.dx; dy = o.dy; sx = o.sx; sy = o.sy; filter = o.filter
        fillColor = o.fillColor; charColor = o.charColor; lineColor = o.lineColor; bold = o.bold
    }

    /** The piece to change: a letter that has not been touched yet starts like the word it is in. */
    fun piece(letter: Boolean, k: Int, info: PieceInfo): Props {
        val map = if (letter) letters ?: HashMap<Int, Props>().also { letters = it } else words ?: HashMap<Int, Props>().also { words = it }
        return map.getOrPut(k) {
            Props().also { np -> if (letter) words?.get(info.wordOfLetter.getOrNull(k) ?: -1)?.let { np.copyFrom(it) } }
        }
    }

    /** What has happened to piece [k] (a letter when [byLetter]); null when nothing has, i.e. it follows the whole object. */
    fun pieceState(byLetter: Boolean, k: Int, wordOfLetter: IntArray?): Props? =
        if (byLetter) letters?.get(k) ?: words?.get(wordOfLetter?.getOrNull(k) ?: -1) else words?.get(k)

    /** Which kind of piece the drawing has to cut the text into. */
    val byLetter: Boolean get() = letters != null
}

/** A text build the effect is playing on, one piece of the text. */
private class PieceRef(val letter: Boolean, val index: Int)

/**
 * Plays a slide's animation timeline (the main sequence: one step per click, and the interactive sequences that a click
 * on a shape starts). Stateless: [stateAt] gives every object's state for "step k, t seconds after the click",
 * including everything earlier steps left behind. Plain Kotlin, tested on a desktop.
 *
 * [pieces] says, for an object whose text is built by word or letter, how many words and letters it has (the picture
 * is cut up by [TextPieces]); [triggers] are the places of the shapes that start an interactive sequence.
 */
class AnimPlayer(
    root: AnimNode,
    private val targets: Map<String, Box>,
    private val initVisible: Map<String, Boolean>,
    private val pieces: Map<String, PieceInfo> = emptyMap(),
    private val triggers: Map<String, Box> = emptyMap(),
) {
    private class Item(val node: AnimNode, val start: Double)
    private class Interactive(val trigger: String, val item: Item)

    private val groups: List<List<Item>>
    private val interactives: List<Interactive>

    /** True when the first step starts by itself when the slide appears (an "after previous" first effect). */
    val firstStepIsAutomatic: Boolean

    val stepCount: Int get() = groups.size

    private val stepDurations: DoubleArray

    init {
        val seq = findMain(root)
        val gs = ArrayList<MutableList<Item>>()
        var cur: MutableList<Item>? = null
        var curEnd = 0.0
        var auto = false
        if (seq != null) {
            for ((idx, child) in seq.children.withIndex()) {
                val click = child.begin.any { it is Begin.Indefinite || it is Begin.Event }
                if (click || cur == null) {
                    cur = ArrayList()
                    gs.add(cur)
                    curEnd = 0.0
                    if (idx == 0 && !click) auto = true
                }
                val start = if (click) 0.0 else curEnd + beginOffset(child)
                cur.add(Item(child, start))
                curEnd = max(curEnd, endOf(child, start))
            }
        }
        groups = gs
        firstStepIsAutomatic = auto
        stepDurations = DoubleArray(gs.size) { i -> gs[i].maxOfOrNull { endOf(it.node, it.start) } ?: 0.0 }
        val inter = ArrayList<Interactive>()
        collectInteractive(root, inter)
        interactives = inter
    }

    /** Seconds until everything of the step has finished (effects that run forever are not counted). */
    fun stepDuration(step: Int): Double = stepDurations.getOrElse(step) { 0.0 }

    /** The number of interactive sequences: effects that start when a shape is tapped. */
    val interactiveCount: Int get() = interactives.size

    /** The key of the shape whose tap starts interactive sequence [i]. */
    fun interactiveTrigger(i: Int): String = interactives[i].trigger

    fun interactiveDuration(i: Int): Double = interactives[i].item.let { endOf(it.node, it.start) }

    /** The interactive sequences started by a tap at ([x], [y]), fractions of the slide. */
    fun interactivesAt(x: Double, y: Double): List<Int> =
        interactives.indices.filter { i -> (triggers[interactives[i].trigger] ?: targets[interactives[i].trigger])?.contains(x, y) == true }

    /**
     * [step] = -1 is the slide before any click. [t] = seconds since the click that started [step]. [triggered] lists
     * the interactive sequences that were started, oldest first, each with the seconds since its start.
     * Targets are the keys of the boxes given at construction.
     */
    fun stateAt(step: Int, t: Double, triggered: List<Pair<Int, Double>> = emptyList()): Map<String, Props> {
        val out = HashMap<String, Props>()
        for (key in targets.keys) out[key] = Props().also { it.visible = initVisible[key] ?: true }
        for (s in 0 until min(step, groups.size)) apply(groups[s], FOREVER, out)
        if (step in groups.indices) apply(groups[step], t, out)
        for ((i, tau) in triggered) {
            val inter = interactives.getOrNull(i) ?: continue
            visit(inter.item.node, inter.item.start, tau, out, null, null)
        }
        return out
    }

    // ------------------------------------------------------------------ structure

    private fun findMain(n: AnimNode): AnimNode? {
        if (n.nodeType.equals("MainSequence", true)) return n
        for (c in n.children) findMain(c)?.let { return it }
        return null
    }

    private fun collectInteractive(n: AnimNode, out: MutableList<Interactive>) {
        if (n.nodeType.equals("InteractiveSequence", true)) {
            for (c in n.children) {
                val ev = c.begin.firstOrNull { it is Begin.Event && it.ref != null } as? Begin.Event ?: continue
                out.add(Interactive(ev.ref!!.removePrefix("id"), Item(c, ev.offset)))
            }
            return
        }
        for (c in n.children) collectInteractive(c, out)
    }

    private fun beginOffset(n: AnimNode): Double = (n.begin.firstOrNull { it is Begin.At } as? Begin.At)?.seconds ?: 0.0

    private fun activeDuration(n: AnimNode): Double {
        val d = n.dur ?: 0.0
        if (d.isInfinite()) return Double.POSITIVE_INFINITY
        val cycle = if (n.autoReverse) 2 * d else d
        return min(cycle * n.repeatCount, n.repeatDur ?: Double.POSITIVE_INFINITY)
    }

    /** Where a node ends on the step's timeline; endless nodes do not hold up the step. */
    private fun endOf(n: AnimNode, start: Double): Double = when (n.kind) {
        "par", "iterate" -> {
            var e = start
            val extra = if (n.kind == "iterate") (iterateCount(n) - 1).coerceAtLeast(0) * interval(n) else 0.0
            for (c in n.children) e = max(e, endOf(c, start + beginOffset(c) + extra))
            e
        }
        "seq" -> {
            var s = start
            for (c in n.children) s = endOf(c, s + beginOffset(c))
            s
        }
        else -> {
            val ad = activeDuration(n)
            if (ad.isInfinite()) start else start + ad
        }
    }

    private fun isTextBuild(n: AnimNode) = n.iterateType.equals("ByWord", true) || n.iterateType.equals("ByLetter", true)

    private fun iterateCount(n: AnimNode): Int {
        if (isTextBuild(n)) {
            val info = n.target?.let { pieces[it] } ?: return 1
            return (if (n.iterateType.equals("ByLetter", true)) info.letters else info.words).coerceAtLeast(1)
        }
        return paragraphKeys(n).size.coerceAtLeast(1)
    }

    /** Seconds between two pieces of a build. The pptx file is asked first, then the engine; PowerPoint's own default is 10 % of the effect. */
    private fun interval(n: AnimNode): Double {
        n.iterateAbs?.let { return it }
        val effect = n.children.maxOfOrNull { endOf(it, beginOffset(it)) } ?: 0.0
        n.iteratePct?.let { return it * effect }
        if (n.iterateInterval > 0.0) return n.iterateInterval
        if (n.iterateIntervalLost) return 0.1 * effect
        return 0.0
    }

    private fun paragraphKeys(n: AnimNode): List<String> {
        val t = n.target ?: return emptyList()
        if (!n.iterateType.equals("ByParagraph", true)) return emptyList()
        return targets.keys.filter { it.startsWith(t + "_") && it.substring(t.length + 1).toIntOrNull() != null }
            .sortedBy { it.substring(t.length + 1).toInt() }
    }

    // ------------------------------------------------------------------ evaluation

    private fun apply(items: List<Item>, t: Double, out: MutableMap<String, Props>) {
        for (it in items) visit(it.node, it.start, t, out, null, null)
    }

    private fun visit(n: AnimNode, start: Double, t: Double, out: MutableMap<String, Props>, override: String?, piece: PieceRef?) {
        when (n.kind) {
            "par" -> for (c in n.children) visit(c, start + beginOffset(c), t, out, override, piece)
            "seq" -> {
                var s = start
                for (c in n.children) {
                    val cs = s + beginOffset(c)
                    visit(c, cs, t, out, override, piece)
                    s = endOf(c, cs)
                }
            }
            "iterate" -> {
                val byText = isTextBuild(n)
                val keys = if (byText) emptyList() else paragraphKeys(n)
                val key = override ?: n.target
                val info = if (byText && key != null) pieces[key] else null
                if (info != null) {
                    val letter = n.iterateType.equals("ByLetter", true)
                    val count = (if (letter) info.letters else info.words).coerceAtLeast(1)
                    val gap = interval(n)
                    for (k in 0 until count) {
                        for (c in n.children) visit(c, start + k * gap + beginOffset(c), t, out, key, PieceRef(letter, k))
                    }
                } else if (keys.isEmpty()) {
                    // The engine writes the target on the iterate only; its children act on it.
                    for (c in n.children) visit(c, start + beginOffset(c), t, out, key, piece)
                } else {
                    val gap = interval(n)
                    for ((k, pk) in keys.withIndex()) {
                        for (c in n.children) visit(c, start + k * gap + beginOffset(c), t, out, pk, null)
                    }
                }
            }
            else -> leaf(n, start, t, out, override, piece)
        }
    }

    private fun leaf(n: AnimNode, start: Double, t: Double, out: MutableMap<String, Props>, override: String?, piece: PieceRef?) {
        val key = override ?: n.target ?: return
        val box = targets[key] ?: targets[key.substringBefore('_')] ?: return
        val whole = out.getOrPut(key) { Props().also { it.visible = initVisible[key] ?: true } }
        val info = pieces[key]
        val tau = t - start
        if (tau < 0) return
        val d = n.dur ?: 0.0
        val cycle = if (n.autoReverse) 2 * d else d
        val ad = activeDuration(n)
        val ended = tau >= ad
        val hold = n.isHold || (n.fill == null && n.fillDefault.equals("hold", true))
        if (ended && !hold) return
        val props = if (piece != null && info != null) whole.piece(piece.letter, piece.index, info) else whole
        val p: Double = when {
            ended -> if (n.autoReverse) 0.0 else 1.0
            d <= 0.0 -> 1.0
            else -> {
                var local = if (cycle.isInfinite()) tau else tau - floor(tau / cycle) * cycle
                if (n.autoReverse && local > d) local = 2 * d - local
                (local / d).coerceIn(0.0, 1.0)
            }
        }
        val pa = easing(p, n.accelerate, n.decelerate)
        when (n.kind) {
            "set" -> set(n, box, props, whole, piece != null)
            "animate" -> animate(n, box, pa, props, whole, piece != null)
            "animatemotion" -> n.path?.let { MotionPath.parse(it)?.at(pa) }?.let { props.dx += it.first; props.dy += it.second }
            "animatetransform" -> transform(n, box, pa, props)
            "transitionfilter" -> props.filter = FilterState(n.filterType ?: "Fade", n.filterSubType, pa, n.filterOut, n.filterReverse)
            "animatecolor" -> color(n, pa, props)
        }
    }

    private fun setVisible(v: Boolean, props: Props, whole: Props, isPiece: Boolean) {
        props.visible = v
        // Saying the whole object is shown / hidden replaces what earlier word / letter effects did to its pieces.
        if (!isPiece) {
            whole.words = null
            whole.letters = null
        }
    }

    private fun set(n: AnimNode, b: Box, props: Props, whole: Props, isPiece: Boolean) {
        val v = n.to ?: n.values.firstOrNull()
        val a = n.attribute?.lowercase() ?: return
        when {
            a.contains("visibility") -> if (v != null) setVisible(v == "visible" || v == "true", props, whole, isPiece)
            a == "fillcolor" || a == "charcolor" || a == "linecolor" -> {
                val c = Colors.parse(v) ?: return
                recolor(a, ColorChange(null, c, null, false, false, 1.0, null), props)
            }
            a == "charweight" -> props.bold = v == null || v.isEmpty() || v.equals("bold", true) || (v.toDoubleOrNull() ?: 150.0) >= 150.0
            else -> animate(n, b, 1.0, props, whole, isPiece)
        }
    }

    private fun recolor(attr: String, change: ColorChange, props: Props) {
        when (attr) {
            "fillcolor" -> props.fillColor = change.chain(props.fillColor)
            "charcolor" -> props.charColor = change.chain(props.charColor)
            "linecolor" -> props.lineColor = change.chain(props.lineColor)
        }
    }

    private fun color(n: AnimNode, p: Double, props: Props) {
        val a = n.attribute?.lowercase() ?: return
        val change = ColorChange(
            from = Colors.parse(n.from), to = Colors.parse(n.to), by = Colors.parseHslDelta(n.by),
            hsl = n.colorSpace.equals("hsl", true), counterClockwise = n.colorDirection?.startsWith("counter", true) == true,
            progress = p, before = null,
        )
        recolor(a, change, props)
    }

    private fun vars(b: Box) = mapOf("x" to b.cx, "y" to b.cy, "width" to b.w, "height" to b.h)

    private fun numeric(n: AnimNode, base: Double, b: Box, p: Double): Double {
        val v = vars(b)
        val list: List<Double> = if (n.values.isNotEmpty()) {
            n.values.map { AnimExpr.eval(it, v) ?: base }
        } else {
            val from = n.from?.let { AnimExpr.eval(it, v) } ?: base
            val to = n.to?.let { AnimExpr.eval(it, v) } ?: n.by?.let { AnimExpr.eval(it, v) }?.let { from + it } ?: from
            listOf(from, to)
        }
        if (list.size == 1) return list[0]
        val keys = if (n.keyTimes.size == list.size) n.keyTimes else List(list.size) { it.toDouble() / (list.size - 1) }
        if (n.calcMode.equals("Discrete", true)) {
            var idx = 0
            for (i in keys.indices) if (p >= keys[i]) idx = i
            return list[idx]
        }
        for (i in 0 until list.size - 1) {
            if (p <= keys[i + 1] || i == list.size - 2) {
                val span = keys[i + 1] - keys[i]
                val f = if (span <= 0) 1.0 else ((p - keys[i]) / span).coerceIn(0.0, 1.0)
                return list[i] + (list[i + 1] - list[i]) * f
            }
        }
        return list.last()
    }

    private fun animate(n: AnimNode, b: Box, p: Double, props: Props, whole: Props, isPiece: Boolean) {
        val a = n.attribute?.lowercase() ?: return
        when {
            a == "x" -> props.cx = numeric(n, b.cx, b, p)
            a == "y" -> props.cy = numeric(n, b.cy, b, p)
            a == "width" -> props.w = numeric(n, b.w, b, p)
            a == "height" -> props.h = numeric(n, b.h, b, p)
            a == "rotate" -> {
                val r = numeric(n, 0.0, b, p)
                props.rot = if (n.additive.equals("Sum", true)) props.rot + r else r
            }
            a == "skewx" -> props.skewX = numeric(n, 0.0, b, p)
            a == "skewy" -> props.skewY = numeric(n, 0.0, b, p)
            a.endsWith("opacity") -> props.opacity = numeric(n, 1.0, b, p)
            a.contains("visibility") -> {
                val vals = if (n.values.isNotEmpty()) n.values else listOfNotNull(n.from, n.to)
                if (vals.isNotEmpty()) setVisible(vals[min(vals.size - 1, (p * vals.size).toInt())] == "visible", props, whole, isPiece)
            }
        }
    }

    private fun pair(s: String, b: Box): Pair<Double, Double>? {
        val parts = s.split(',')
        val v = vars(b)
        val a = AnimExpr.eval(parts[0], v) ?: return null
        val c = if (parts.size > 1) AnimExpr.eval(parts[1], v) ?: return null else a
        return a to c
    }

    private fun transform(n: AnimNode, b: Box, p: Double, props: Props) {
        val type = n.transformType?.lowercase() ?: return
        val identity = if (type == "scale") "1" else "0"
        // "by" alone is a change from the neutral value: rotate by 360 turns once, scale by 0.5 grows to 150 %.
        val vals: List<String> = when {
            n.values.isNotEmpty() -> n.values
            n.to != null -> listOf(n.from ?: identity, n.to)
            n.by != null -> {
                val from = n.from ?: identity
                val f = pair(from, b) ?: (0.0 to 0.0)
                val by = pair(n.by, b) ?: (0.0 to 0.0)
                listOf(from, "${f.first + by.first},${f.second + by.second}")
            }
            else -> return
        }
        if (vals.isEmpty()) return
        val keys = if (n.keyTimes.size == vals.size) n.keyTimes else List(vals.size) { if (vals.size == 1) 0.0 else it.toDouble() / (vals.size - 1) }
        fun at(): Pair<Double, Double> {
            val pts = vals.map { pair(it, b) ?: (0.0 to 0.0) }
            if (pts.size == 1) return pts[0]
            for (i in 0 until pts.size - 1) {
                if (p <= keys[i + 1] || i == pts.size - 2) {
                    val span = keys[i + 1] - keys[i]
                    val f = if (span <= 0) 1.0 else ((p - keys[i]) / span).coerceIn(0.0, 1.0)
                    return (pts[i].first + (pts[i + 1].first - pts[i].first) * f) to (pts[i].second + (pts[i + 1].second - pts[i].second) * f)
                }
            }
            return pts.last()
        }
        val v = at()
        when (type) {
            "rotate" -> props.rot += v.first
            "scale" -> { props.sx *= v.first; props.sy *= v.second }
            "translate" -> { props.dx += v.first; props.dy += v.second }
            "skewx" -> props.skewX += v.first
            "skewy" -> props.skewY += v.first
        }
    }

    private fun easing(p: Double, accel: Double, decel: Double): Double {
        if (accel <= 0.0 && decel <= 0.0) return p
        var a = accel
        var d = decel
        if (a + d > 1.0) { val s = a + d; a /= s; d /= s }
        val rate = 1.0 / (1.0 - a / 2 - d / 2)
        return when {
            a > 0 && p < a -> rate * p * p / (2 * a)
            d > 0 && p > 1 - d -> 1 - rate * (1 - p) * (1 - p) / (2 * d)
            else -> rate * (p - a / 2)
        }
    }

    private companion object {
        const val FOREVER = 1.0e9
    }
}

/** A motion path ("M 0 0 L 0.2 0.1 C ... E"), as offsets in fractions of the slide. */
class MotionPath private constructor(private val pts: List<Pair<Double, Double>>, private val cum: DoubleArray) {
    /** Offset after the fraction [p] (0..1) of the path's length. */
    fun at(p: Double): Pair<Double, Double> {
        if (pts.isEmpty()) return 0.0 to 0.0
        val total = cum.last()
        if (total <= 0.0) return pts.last()
        val target = p.coerceIn(0.0, 1.0) * total
        for (i in 1 until pts.size) {
            if (target <= cum[i]) {
                val seg = cum[i] - cum[i - 1]
                val f = if (seg <= 0) 1.0 else (target - cum[i - 1]) / seg
                return (pts[i - 1].first + (pts[i].first - pts[i - 1].first) * f) to
                    (pts[i - 1].second + (pts[i].second - pts[i - 1].second) * f)
            }
        }
        return pts.last()
    }

    companion object {
        fun parse(src: String): MotionPath? {
            val tok = src.replace(",", " ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val pts = ArrayList<Pair<Double, Double>>()
            var i = 0
            var cx = 0.0
            var cy = 0.0
            var cmd = 'M'
            fun num(): Double? = tok.getOrNull(i++)?.toDoubleOrNull()
            while (i < tok.size) {
                val t = tok[i]
                if (t.length == 1 && t[0].isLetter()) {
                    cmd = t[0]
                    i++
                    if (cmd == 'E' || cmd == 'e') break
                    if (cmd == 'Z' || cmd == 'z') continue
                }
                val rel = cmd.isLowerCase()
                when (cmd.uppercaseChar()) {
                    'M', 'L' -> {
                        val x = num() ?: return null
                        val y = num() ?: return null
                        cx = if (rel) cx + x else x
                        cy = if (rel) cy + y else y
                        pts.add(cx to cy)
                    }
                    'C' -> {
                        val v = DoubleArray(6) { num() ?: return null }
                        val x0 = cx
                        val y0 = cy
                        val ox = if (rel) x0 else 0.0
                        val oy = if (rel) y0 else 0.0
                        for (k in 1..12) {
                            val u = k / 12.0
                            val m = 1 - u
                            val x = m * m * m * x0 + 3 * m * m * u * (ox + v[0]) + 3 * m * u * u * (ox + v[2]) + u * u * u * (ox + v[4])
                            val y = m * m * m * y0 + 3 * m * m * u * (oy + v[1]) + 3 * m * u * u * (oy + v[3]) + u * u * u * (oy + v[5])
                            pts.add(x to y)
                        }
                        cx = ox + v[4]
                        cy = oy + v[5]
                    }
                    else -> return null
                }
            }
            if (pts.isEmpty()) return null
            val cum = DoubleArray(pts.size)
            for (k in 1 until pts.size) {
                val dx = pts[k].first - pts[k - 1].first
                val dy = pts[k].second - pts[k - 1].second
                cum[k] = cum[k - 1] + sqrt(dx * dx + dy * dy)
            }
            return MotionPath(pts, cum)
        }
    }
}
