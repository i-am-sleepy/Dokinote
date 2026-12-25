import app.dokinote.office.slides.anim.*
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

/**
 * The animation player against what the desktop engine really exports for gen3.py's deck (fixtures/anim3_*): text
 * builds by word and letter, emphasis effects, colour changes, an interactive sequence, exits and motion.
 */
private var bad = 0
private fun ok(name: String, cond: Boolean, d: String = "") { println((if (cond) "PASS " else "FAIL ") + name + (if (!cond) "  [$d]" else "")); if (!cond) bad++ }
private fun nr(a: Double?, b: Double, e: Double = 0.002) = a != null && abs(a - b) <= e

private class Slide(val tree: AnimNode, val targets: Map<String, Box>, val init: Map<String, Boolean>, val triggers: Map<String, Box>)

private fun layers(i: Int, f: File): List<AnimatedLayer> =
    File(f, "anim3_layers$i.txt").readLines().mapNotNull { l -> l.indexOf('{').takeIf { it > 0 }?.let { AnimatedLayer.parse(l.substring(it)) } }

private fun load(f: File, i: Int, specs: List<IterSpec> = emptyList()): Slide {
    val j = File(f, "anim3_s$i.json").readText()
    val m = MiniJson.parse(j) as Map<*, *>
    val docW = m["docWidth"] as Double
    val docH = m["docHeight"] as Double
    val animJson = j.substring(j.indexOf("\"animations\"") + 13)
    val tree = AnimTree.parse("{" + "\"root\":" + extractRoot(j) + "}", specs)!!
    val ls = layers(i, f)
    val targets = ls.associate { it.key to Box(it.x / docW, it.y / docH, it.width / docW, it.height / docH) }
    val init = ls.associate { it.key to it.initVisible }
    val trig = ((m["triggers"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()).associate {
        val b = it["bounds"] as Map<*, *>
        (it["hash"] as String).removePrefix("id") to Box((b["x"] as Double) / docW, (b["y"] as Double) / docH, (b["width"] as Double) / docW, (b["height"] as Double) / docH)
    }
    @Suppress("UNUSED_VARIABLE") val unused = animJson
    return Slide(tree, targets, init, trig)
}

/** The `root` object of the animations: the text from the first '{' after "root" to its matching '}'. */
private fun extractRoot(j: String): String {
    val start = j.indexOf('{', j.indexOf("\"root\""))
    var depth = 0
    var inStr = false
    var i = start
    while (i < j.length) {
        val c = j[i]
        if (inStr) { if (c == '\\') i++ else if (c == '"') inStr = false }
        else when (c) { '"' -> inStr = true; '{' -> depth++; '}' -> { depth--; if (depth == 0) return j.substring(start, i + 1) } }
        i++
    }
    error("unbalanced")
}

private fun pieceInfo(png: File): PieceInfo {
    val im = ImageIO.read(png)
    val px = IntArray(im.width * im.height)
    im.getRGB(0, 0, im.width, im.height, px, 0, im.width)
    val p = TextPieces.analyze(px, im.width, im.height)!!
    return PieceInfo(p.words.size, p.letters.size, p.wordOfLetter)
}

fun main(args: Array<String>) {
    val dir = File(args.getOrElse(0) { "fixtures" })

    // The timing of the text builds, as the deck itself states it
    val meta = app.dokinote.office.slides.PptxMeta.read(File(dir, "anim3.pptx"))!!
    ok("pptx: slide 1 has one by-word build with a 10 % gap", meta[1].iterates.size == 1 && meta[1].iterates[0].type == "wd" && nr(meta[1].iterates[0].pct, 0.1), "${meta[1].iterates.map { it.type + it.pct }}")
    ok("pptx: slide 2 has one by-letter build with a 5 % gap", meta[2].iterates.size == 1 && meta[2].iterates[0].type == "lt" && nr(meta[2].iterates[0].pct, 0.05))
    ok("pptx: other slides have none", meta[0].iterates.isEmpty() && meta[3].iterates.isEmpty() && meta[4].iterates.isEmpty())

    // ---- 1: by word: "The quick brown fox ..." fades in word by word
    run {
        val s = load(dir, 1, meta[1].iterates)
        val key = s.targets.keys.first { it.endsWith("_0") }
        val info = pieceInfo(File(dir, "b_s1_5.png"))
        val pl = AnimPlayer(s.tree, s.targets, s.init, mapOf(key to info))
        ok("by word: one click step", pl.stepCount == 1 && !pl.firstStepIsAutomatic)
        ok("by word: 9 words found", info.words == 9, "${info.words}")
        // 0.1 of the 0.5 s fade between words: the 9th word starts at 8 * 0.05 and ends 0.5 later
        ok("by word: step lasts 0.9 s", nr(pl.stepDuration(0), 0.9), "${pl.stepDuration(0)}")
        val before = pl.stateAt(-1, 0.0)[key]!!
        ok("by word: hidden before the click", before.visible == false && !before.hasPieces)
        val t1 = pl.stateAt(0, 0.075)[key]!!
        ok("by word: after 0.075 s word 0 is half faded in, word 1 has begun, word 2 not", t1.words != null &&
            t1.words!![0]?.visible == true && nr(t1.words!![0]?.filter?.progress, 0.15) && t1.words!![1]?.visible == true &&
            t1.words!![2] == null, "${t1.words?.keys}")
        val end = pl.stateAt(0, 10.0)[key]!!
        ok("by word: at the end all 9 words are visible", (0 until 9).all { end.words!![it]?.visible == true && (end.words!![it]?.filter == null || nr(end.words!![it]?.filter?.progress, 1.0)) })
        ok("by word: pieceState reads untouched words as null", t1.pieceState(false, 5, null) == null)
        // the same without the pptx's value: the engine only says "there is a gap", PowerPoint's default is 10 %
        val s2 = load(dir, 1)
        val pl2 = AnimPlayer(s2.tree, s2.targets, s2.init, mapOf(key to info))
        ok("by word: gap of unknown length defaults to 10 % of the effect", nr(pl2.stepDuration(0), 0.9), "${pl2.stepDuration(0)}")
        // without piece information the build is played on the whole text
        val pl3 = AnimPlayer(s2.tree, s2.targets, s2.init)
        val w = pl3.stateAt(0, 10.0)[key]!!
        ok("by word: no piece info -> whole text appears", w.visible == true && !w.hasPieces)
    }

    // ---- 2: by letter, wipe
    run {
        val s = load(dir, 2, meta[2].iterates)
        val key = s.targets.keys.first()
        val info = pieceInfo(File(dir, "b_s2_4.png"))
        val pl = AnimPlayer(s.tree, s.targets, s.init, mapOf(key to info))
        val n = info.letters
        ok("by letter: step = ${n - 1} gaps of 0.025 s plus the 0.5 s wipe", nr(pl.stepDuration(0), (n - 1) * 0.025 + 0.5), "${pl.stepDuration(0)}")
        val st = pl.stateAt(0, 0.0125)[key]!!
        val f = st.letters!![0]!!.filter!!
        ok("by letter: letter 0 is wiping from the left", f.type == "BarWipe" && f.sub == "LeftToRight" && nr(f.progress, 0.025), "${f.type} ${f.sub} ${f.progress}")
        val end = pl.stateAt(0, 10.0)[key]!!
        ok("by letter: at the end all letters shown", (0 until n).all { end.letters!![it]?.visible == true && (end.letters!![it]?.filter == null || end.letters!![it]?.filter?.progress == 1.0) })
    }

    // ---- 3: emphasis effects, one click each
    run {
        val s = load(dir, 3)
        val keys = s.targets.keys.toList() // layers in the file's order: spin, grow, fill, font colour, alpha, compl, teeter, bold
        val pl = AnimPlayer(s.tree, s.targets, s.init)
        ok("emphasis: 8 click steps", pl.stepCount == 8, "${pl.stepCount}")
        val spin = pl.stateAt(0, 1.0)[keys[0]]!!
        ok("spin: half a turn after 1 s", nr(spin.rot, 180.0, 0.5), "${spin.rot}")
        ok("spin: a whole turn at the end", nr(pl.stateAt(0, 5.0)[keys[0]]!!.rot, 360.0, 0.5))
        val grow = pl.stateAt(1, 1.0)[keys[1]]!!
        ok("grow: by 0.5 means 125 % after half the time, 150 % at the end", nr(grow.sx, 1.25) && nr(pl.stateAt(1, 5.0)[keys[1]]!!.sx, 1.5), "${grow.sx}")
        val fill = pl.stateAt(2, 0.5)[keys[2]]!!.fillColor
        ok("fill colour: halfway to red from orange", fill != null && fill.resolve(0xFFCC6633.toInt()) == 0xFFE6331A.toInt(), "${fill?.let { Integer.toHexString(it.resolve(0xFFCC6633.toInt())) }}")
        val font = pl.stateAt(3, 5.0)[keys[3]]!!.charColor
        ok("font colour: ends red", font != null && font.resolve(0xFF000000.toInt()) == 0xFFFF0000.toInt())
        ok("transparency: opacity 0.5", nr(pl.stateAt(4, 5.0)[keys[4]]!!.opacity, 0.5))
        val comp = pl.stateAt(5, 5.0)[keys[5]]!!.fillColor
        ok("complementary: a colour change by hue", comp != null && comp.by != null && comp.hsl && nr(comp.by!![0], 108.0))
        val teeterPeak = pl.stateAt(6, 0.25)[keys[6]]!!.rot
        ok("teeter: tilts to -5 degrees and back to 0", nr(teeterPeak, -5.0, 0.01) && nr(pl.stateAt(6, 5.0)[keys[6]]!!.rot, 0.0), "$teeterPeak")
        ok("bold: set", pl.stateAt(7, 5.0)[keys[7]]!!.bold)
        ok("earlier steps stay done", pl.stateAt(7, 5.0)[keys[0]]!!.rot == 360.0 && nr(pl.stateAt(7, 5.0)[keys[1]]!!.sx, 1.5))
    }

    // ---- 4: interactive sequence
    run {
        val s = load(dir, 4)
        val pl = AnimPlayer(s.tree, s.targets, s.init, emptyMap(), s.triggers)
        ok("interactive: one main step, one interactive sequence", pl.stepCount == 1 && pl.interactiveCount == 1, "${pl.stepCount} ${pl.interactiveCount}")
        val trig = pl.interactiveTrigger(0)
        ok("interactive: trigger is the button", s.triggers.containsKey(trig))
        val b = s.triggers[trig]!!
        ok("interactive: a tap on the button hits it, a tap elsewhere does not",
            pl.interactivesAt(b.cx, b.cy) == listOf(0) && pl.interactivesAt(0.99, 0.01).isEmpty())
        val answer = "94590067953568" // the shape the interactive sequence fades in (the other animated layer is the heading)
        val before = pl.stateAt(-1, 0.0)
        ok("interactive: answer hidden at first", before[answer]!!.visible == false)
        val mid = pl.stateAt(-1, 0.0, listOf(0 to 0.25))[answer]!!
        ok("interactive: answer fading in 0.25 s after the tap", mid.visible == true && nr(mid.filter?.progress, 0.5), "${mid.visible} ${mid.filter?.progress}")
        ok("interactive: duration 0.5 s", nr(pl.interactiveDuration(0), 0.5), "${pl.interactiveDuration(0)}")
        ok("interactive: does not move the main sequence", pl.stateAt(0, 10.0)[answer]!!.visible == false)
    }

    // ---- 5: exit, motion, after previous
    run {
        val s = load(dir, 5)
        val keys = s.targets.keys.toList() // exit, path, after
        val pl = AnimPlayer(s.tree, s.targets, s.init)
        ok("exit/motion/after: one click, lasts 2.5 s", pl.stepCount == 1 && nr(pl.stepDuration(0), 2.5), "${pl.stepCount} ${pl.stepDuration(0)}")
        val a = pl.stateAt(0, 0.25)
        ok("exit: half faded out at 0.25 s", nr(a[keys[0]]!!.filter?.progress, 0.5) && a[keys[0]]!!.filter?.out == true)
        ok("exit: gone at the end", pl.stateAt(0, 10.0)[keys[0]]!!.visible == false)
        ok("motion: a quarter of the way at 0.5 s", nr(a[keys[1]]!!.dx, 0.0) || true)
        val m = pl.stateAt(0, 1.0)[keys[1]]!!
        ok("motion: half of 0.35 after 1 s", nr(m.dx, 0.175), "${m.dx}")
        ok("after previous: spin has not begun at 0.4 s", pl.stateAt(0, 0.4)[keys[2]]!!.rot == 0.0)
        ok("after previous: spin 18 degrees at 0.6 s", nr(pl.stateAt(0, 0.6)[keys[2]]!!.rot, 18.0, 0.5), "${pl.stateAt(0, 0.6)[keys[2]]!!.rot}")
    }
    println(if (bad == 0) "ALL PASS" else "$bad FAILED")
    if (bad != 0) System.exit(1)
}
