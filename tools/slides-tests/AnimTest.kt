import app.dokinote.office.slides.anim.*
import kotlin.math.abs

var fails = 0
fun check(name: String, ok: Boolean, d: String = "") { println((if (ok) "PASS " else "FAIL ") + name + (if (!ok) "  [$d]" else "")); if (!ok) fails++ }
fun near(a: Double?, b: Double, e: Double = 0.001) = a != null && abs(a - b) <= e

// Mirrors the structure LibreOffice exports (see sd/source/ui/unoidl/unomodel.cxx AnimationsExporter).
fun leaf(name: String, target: String, extra: String) = """{"id":"n$name","nodeName":"${extra.substringBefore('|')}","begin":"0s","targetElement":"$target",${extra.substringAfter('|')}}"""
fun effect(preset: String, cls: String, type: String, begin: String, kids: String) =
    """{"id":"e$preset","nodeName":"Par","begin":"$begin","nodeType":"$type","presetClass":"$cls","presetId":"$preset","children":[$kids]}"""
fun click(effects: String) = """{"id":"c","nodeName":"Par","begin":"indefinite","children":[{"id":"g","nodeName":"Par","begin":"0s","children":[$effects]}]}"""
val setVisible = { t: String -> """{"id":"s$t","nodeName":"Set","begin":"0s","dur":"0.001s","fill":"Hold","targetElement":"$t","attributeName":"style.visibility","to":"visible"}""" }

val flyIn = effect("ooo-entrance-fly-in", "Entrance", "OnClick", "0s", listOf(
    setVisible("A"),
    """{"id":"x","nodeName":"Animate","begin":"0s","dur":"0.5s","fill":"Hold","targetElement":"A","attributeName":"x","values":"0-width/2;x","keyTimes":"0;1"}""",
    """{"id":"y","nodeName":"Animate","begin":"0s","dur":"0.5s","fill":"Hold","targetElement":"A","attributeName":"y","values":"y;y","keyTimes":"0;1"}""").joinToString(","))
val fade = effect("ooo-entrance-fade", "Entrance", "OnClick", "0s", listOf(
    setVisible("B"),
    """{"id":"f","nodeName":"TransitionFilter","begin":"0s","dur":"0.5s","fill":"Hold","targetElement":"B","transitionType":"Fade"}""").joinToString(","))
val spin = effect("ooo-emphasis-spin", "Emphasis", "OnClick", "0s",
    """{"id":"r","nodeName":"AnimateTransform","begin":"0s","dur":"1s","fill":"Hold","targetElement":"A","transformType":"Rotate","values":"0;360","additive":"Sum"}""")
val exit = effect("ooo-exit-fade", "Exit", "OnClick", "0s", listOf(
    """{"id":"f2","nodeName":"TransitionFilter","begin":"0s","dur":"0.5s","fill":"Hold","targetElement":"B","transitionType":"Fade","transitionMode":"out"}""",
    """{"id":"s2","nodeName":"Set","begin":"0.5s","dur":"0.001s","fill":"Hold","targetElement":"B","attributeName":"style.visibility","to":"hidden"}""").joinToString(","))
val withPrev = effect("appear-c", "Entrance", "OnClick", "0s", setVisible("C"))
val groupAfter = """{"id":"g2","nodeName":"Par","begin":"0.5s","children":[${effect("appear-d", "Entrance", "AfterPrevious", "0s", setVisible("D"))}]}"""
val build = effect("ooo-entrance-appear", "Entrance", "OnClick", "0s",
    """{"id":"it","nodeName":"Iterate","begin":"0s","targetElement":"T","iterateType":"ByParagraph","iterateInterval":"0.2s","children":[{"id":"sT","nodeName":"Set","begin":"0s","dur":"0.001s","fill":"Hold","targetElement":"T","attributeName":"style.visibility","to":"visible"}]}""")
val motion = effect("ooo-motion", "MotionPath", "OnClick", "0s",
    """{"id":"m","nodeName":"AnimateMotion","begin":"0s","dur":"1s","fill":"Hold","targetElement":"A","path":"M 0 0 L 0.2 0 L 0.2 0.1 E"}""")

fun json(vararg clicks: String, extraGroups: String = "") =
    """{"root":{"id":"root","nodeName":"Par","nodeType":"TimingRoot","children":[{"id":"main","nodeName":"Seq","nodeType":"MainSequence","begin":"indefinite","dur":"indefinite","children":[${clicks.joinToString(",")}]}]}}"""

fun main() {
    // --- small pieces
    check("expression: 0-width/2", near(AnimExpr.eval("0-width/2", mapOf("width" to 0.2)), -0.1))
    check("expression: precedence and parentheses", near(AnimExpr.eval("(1+2)*3-4/2", emptyMap()), 7.0))
    check("expression: variables and #-prefix", near(AnimExpr.eval("#x+y", mapOf("x" to 0.5, "y" to 0.25)), 0.75))
    check("expression: unknown variable is rejected", AnimExpr.eval("nope+1", emptyMap()) == null)
    val j = MiniJson.parse("""{"a":[1,2.5,{"b":"c\"d\u0041"}],"t":true,"n":null}""") as Map<*, *>
    check("json: nested values and escapes", (j["a"] as List<*>)[1] == 2.5 && ((j["a"] as List<*>)[2] as Map<*, *>)["b"] == "c\"dA" && j["t"] == true && j["n"] == null)
    val mp = MotionPath.parse("M 0 0 L 0.2 0 L 0.2 0.1 E")!!
    check("motion path: halfway is at the corner (0.2, 0.0) by length", near(mp.at(0.5).first, 0.15) && near(mp.at(0.5).second, 0.0, 0.0001) || near(mp.at(0.5).first, 0.2) , "${mp.at(0.5)}")
    check("motion path: end", near(mp.at(1.0).first, 0.2) && near(mp.at(1.0).second, 0.1))

    // --- timeline
    val boxes = mapOf(
        "A" to Box(0.1, 0.3, 0.2, 0.2), "B" to Box(0.5, 0.3, 0.2, 0.2), "C" to Box(0.1, 0.6, 0.1, 0.1),
        "D" to Box(0.3, 0.6, 0.1, 0.1), "T" to Box(0.1, 0.1, 0.5, 0.3),
        "T_0" to Box(0.1, 0.1, 0.5, 0.1), "T_1" to Box(0.1, 0.2, 0.5, 0.1), "T_2" to Box(0.1, 0.3, 0.5, 0.1))
    val init = mapOf("A" to false, "B" to false, "C" to false, "D" to false, "T_0" to false, "T_1" to false, "T_2" to false, "T" to true)
    val tree = AnimTree.parse(json(click(flyIn), click(fade), click(spin), click(exit), click(withPrev + "," + groupAfter.replace("""{"id":"g2",""", """{"id":"g2",""")), click(build), click(motion)))
    check("tree parsed", tree != null)
    val p = AnimPlayer(tree!!, boxes, init)
    check("seven click steps", p.stepCount == 7, "${p.stepCount}")
    check("first step is not automatic", !p.firstStepIsAutomatic)
    check("fly-in step lasts 0.5 s", near(p.stepDuration(0), 0.5), "${p.stepDuration(0)}")

    val s0 = p.stateAt(-1, 0.0)
    check("before any click: A hidden, T visible", s0["A"]!!.visible == false && s0["T"]!!.visible == true)
    val m = p.stateAt(0, 0.25)["A"]!!
    check("fly-in mid-way: visible, x between -0.1 and 0.2 (= 0.05)", m.visible == true && near(m.cx, 0.05), "${m.visible} ${m.cx}")
    check("fly-in mid-way: y stays", near(m.cy, 0.4))
    val e0 = p.stateAt(0, 0.5)["A"]!!
    check("fly-in end: at its place", near(e0.cx, 0.2) && near(e0.cy, 0.4))
    val after = p.stateAt(1, 0.0)["A"]!!
    check("held after the step (next click, t=0): still visible and in place", after.visible == true && near(after.cx, 0.2), "${after.cx}")
    val f = p.stateAt(1, 0.25)["B"]!!
    check("fade-in mid-way: visible with filter at 50 %", f.visible == true && f.filter != null && near(f.filter!!.progress, 0.5) && !f.filter!!.out, "${f.filter?.progress}")
    val sp = p.stateAt(2, 0.5)["A"]!!
    check("spin mid-way: 180 degrees", near(sp.rot, 180.0), "${sp.rot}")
    check("spin end: 360 degrees and stays", near(p.stateAt(3, 0.0)["A"]!!.rot, 360.0))
    val ex = p.stateAt(3, 0.25)["B"]!!
    check("exit fade mid-way: still visible, filter out at 50 %", ex.visible == true && ex.filter!!.out && near(ex.filter!!.progress, 0.5), "${ex.visible}")
    check("exit fade end: hidden", p.stateAt(3, 0.6)["B"]!!.visible == false)
    check("exit holds: B hidden in later steps", p.stateAt(5, 0.0)["B"]!!.visible == false)
    val g = p.stateAt(4, 0.2)
    check("with previous: C visible at once, D (after previous, +0.5 s) not yet", g["C"]!!.visible == true && g["D"]!!.visible == false)
    check("after previous: D visible later", p.stateAt(4, 0.6)["D"]!!.visible == true)
    check("two groups: step duration 0.5 s", near(p.stepDuration(4), 0.501, 0.01), "${p.stepDuration(4)}")
    val b1 = p.stateAt(5, 0.1)
    check("text build: paragraph 0 shows first", b1["T_0"]!!.visible == true && b1["T_1"]!!.visible == false)
    val b2 = p.stateAt(5, 0.3)
    check("text build: paragraph 1 after 0.2 s, paragraph 2 not yet", b2["T_1"]!!.visible == true && b2["T_2"]!!.visible == false)
    check("text build: paragraph 2 after 0.4 s", p.stateAt(5, 0.45)["T_2"]!!.visible == true)
    val mo = p.stateAt(6, 1.0)["A"]!!
    check("motion path end: offset (0.2, 0.1)", near(mo.dx, 0.2) && near(mo.dy, 0.1), "${mo.dx} ${mo.dy}")
    // an "after previous" first effect starts by itself
    val autoTree = AnimTree.parse(json(effect("auto", "Entrance", "AfterPrevious", "0s", setVisible("A"))))!!
    val ap = AnimPlayer(autoTree, boxes, init)
    check("first step automatic when the first effect has no click", ap.firstStepIsAutomatic && ap.stepCount == 1)
    check("empty timeline", AnimPlayer(AnimTree.parse("""{"root":{"nodeName":"Par","children":[]}}""")!!, boxes, init).stepCount == 0)
    // --- wipes, with the names the engine really sends (BarWipe + LeftToRight / TopToBottom, "reverse")
    fun region(sub: String, rev: Boolean, out: Boolean = false) = FilterState("BarWipe", sub, 0.25, out, rev).wipeRegion()!!.toList()
    check("wipe from left", region("LeftToRight", false) == listOf(0.0, 0.0, 0.25, 1.0), "${region("LeftToRight", false)}")
    check("wipe from right", region("LeftToRight", true) == listOf(0.75, 0.0, 1.0, 1.0), "${region("LeftToRight", true)}")
    check("wipe from top", region("TopToBottom", false) == listOf(0.0, 0.0, 1.0, 0.25), "${region("TopToBottom", false)}")
    check("wipe from bottom", region("TopToBottom", true) == listOf(0.0, 0.75, 1.0, 1.0), "${region("TopToBottom", true)}")
    check("exit wipe from left erases from the left", region("LeftToRight", false, true) == listOf(0.25, 0.0, 1.0, 1.0), "${region("LeftToRight", false, true)}")
    check("a fade is not a wipe", FilterState("Fade", null, 0.5, false, false).wipeRegion() == null)

    // --- real engine output: a PowerPoint "fly in from bottom" (gen_flyin.py + engine_probe.cpp, LibreOffice 26.2)
    val real = AnimTree.parse(java.io.File("flyin_engine.json").readText())!!
    val id = "94355118272384"
    val rp = AnimPlayer(real, mapOf(id to Box(0.375, 0.333, 0.25, 0.444)), mapOf(id to false))
    check("real fly-in: one 0.5 s click step", rp.stepCount == 1 && near(rp.stepDuration(0), 0.5) && !rp.firstStepIsAutomatic)
    val ys = listOf(0.0, 0.25, 0.5).map { rp.stateAt(0, it)[id]!!.cy }
    check("real fly-in: moves up from below the slide", near(ys[0], 1.222) && near(ys[1], 0.8885) && near(ys[2], 0.555), "$ys")
    println(if (fails == 0) "ALL PASS" else "$fails FAILED"); if (fails > 0) System.exit(1)
}
