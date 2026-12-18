import app.dokinote.office.slides.Face
import app.dokinote.office.slides.MaskSink
import app.dokinote.office.slides.TransitionMasks
import app.dokinote.office.slides.TransitionScenes
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.geom.Area
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Checks the transition shapes / scenes and draws a contact sheet (arg 0: output .png, optional). */

private var failed = 0

private fun check(name: String, ok: Boolean, detail: String = "") {
    println((if (ok) "PASS " else "FAIL ") + name + (if (!ok && detail.isNotEmpty()) "  -> $detail" else ""))
    if (!ok) failed++
}

private class AwtSink(val aspect: Float) : MaskSink {
    val area = Area()
    override fun rect(l: Float, t: Float, r: Float, b: Float) {
        area.add(Area(Rectangle2D.Float(l, t, r - l, b - t)))
    }

    override fun polygon(xy: FloatArray, n: Int) {
        val p = Path2D.Float()
        p.moveTo(xy[0], xy[1])
        for (i in 1 until n) p.lineTo(xy[2 * i], xy[2 * i + 1])
        p.closePath()
        area.add(Area(p))
    }
}

/** Fraction of the unit square covered by [a], by sampling. */
private fun coverage(a: Area): Double {
    val n = 60
    var hit = 0
    for (j in 0 until n) for (i in 0 until n) if (a.contains((i + 0.5) / n, (j + 0.5) / n)) hit++
    return hit.toDouble() / (n * n)
}

private class Variant(val name: String, val horizontal: Boolean, val dx: Int, val dy: Int, val spokes: Int = 4, val outwards: Boolean = true) {
    override fun toString() = name + (if (horizontal) " horz" else " vert") + " d=($dx,$dy)" + (if (name == "wheel") " spokes=$spokes" else "") + (if (!outwards) " in" else "")
}

private fun maskVariants(): List<Variant> {
    val out = ArrayList<Variant>()
    for (n in listOf("blinds", "checker", "comb", "randomBar")) for (h in listOf(true, false)) out.add(Variant(n, h, 0, 0))
    for (n in listOf("circle", "diamond", "plus", "wedge", "dissolve", "random", "honeycomb", "ripple")) out.add(Variant(n, true, 0, 0))
    for (sp in listOf(1, 2, 3, 4, 8)) out.add(Variant("wheel", true, 0, 0, sp))
    out.add(Variant("wheelReverse", true, 0, 0, 4))
    for (d in listOf(-1 to -1, 1 to -1, -1 to 1, 1 to 1)) out.add(Variant("strips", true, d.first, d.second))
    for (d in listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)) out.add(Variant("glitter", true, d.first, d.second))
    return out
}

private fun sceneVariants(): List<Variant> {
    val out = ArrayList<Variant>()
    for (n in listOf("flip", "switch", "ferris", "gallery", "conveyor")) for (dx in listOf(-1, 1)) out.add(Variant(n, true, dx, 0))
    for (d in listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)) out.add(Variant("prism", true, d.first, d.second))
    for (n in listOf("doors", "window")) for (h in listOf(true, false)) out.add(Variant(n, h, 0, 0))
    out.add(Variant("newsflash", true, 0, 0))
    out.add(Variant("vortex", true, 0, 0))
    out.add(Variant("flythrough", true, 0, 0, outwards = false))
    out.add(Variant("flythrough", true, 0, 0, outwards = true))
    out.add(Variant("warp", true, 0, 0, outwards = true))
    out.add(Variant("flash", true, 0, 0))
    return out
}

private fun scene(v: Variant, k: Float, aspect: Float) = TransitionScenes.build(v.name, v.horizontal, v.dx, v.dy, v.outwards, k, aspect)

private fun quadArea(q: FloatArray): Double {
    var a = 0.0
    for (i in 0 until 4) {
        val j = (i + 1) % 4
        a += q[2 * i] * q[2 * j + 1] - q[2 * j] * q[2 * i + 1]
    }
    return Math.abs(a) / 2
}

private fun nearUnit(q: FloatArray, tol: Float) = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f).indices.all { Math.abs(q[it] - floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)[it]) < tol }

fun main(args: Array<String>) {
    val aspect = 16f / 9f
    // ---- masks: nothing at 0, everything at 1, growing in between
    for (v in maskVariants()) {
        val areas = (0..10).map { i ->
            val s = AwtSink(aspect)
            TransitionMasks.reveal(v.name, v.horizontal, v.dx, v.dy, v.spokes, i / 10f, aspect, s)
            coverage(s.area)
        }
        check("mask $v: empty at 0", areas.first() < 0.001, "${areas.first()}")
        check("mask $v: full at 1", areas.last() > 0.985, "${areas.last()}")
        var mono = true
        for (i in 1 until areas.size) if (areas[i] < areas[i - 1] - 0.03) mono = false
        check("mask $v: grows", mono, areas.joinToString { "%.2f".format(it) })
        val mid = areas[5]
        check("mask $v: something in between", mid > 0.02 && mid < 0.98, "mid=$mid")
    }
    check("unknown mask name is refused", !TransitionMasks.reveal("nope", true, 0, 0, 4, 0.5f, aspect, AwtSink(aspect)))
    check("unknown scene name is refused", TransitionScenes.build("nope", true, 0, 0, true, 0.5f, aspect) == null)

    // ---- scenes: the old slide fills the screen at 0, the new one at 1; nothing is NaN; faces far to near
    for (v in sceneVariants()) {
        val f0 = scene(v, 0f, aspect)!!
        val f1 = scene(v, 1f, aspect)!!
        val old0 = f0.filter { it.slide == 0 && it.alpha > 0.99f }
        val new1 = f1.filter { it.slide == 1 && it.alpha > 0.99f }
        if (v.name == "doors" || v.name == "window") {
            check("scene $v: old halves cover the screen at 0", old0.sumOf { quadArea(it.quad) } > 0.97, "${old0.sumOf { quadArea(it.quad) }}")
        } else {
            check("scene $v: old slide fills the screen at 0", old0.any { nearUnit(it.quad, 0.03f) }, f0.joinToString { "s${it.slide}a${it.alpha}" })
        }
        check("scene $v: new slide fills the screen at 1", new1.any { nearUnit(it.quad, 0.03f) } || v.name == "flash" || v.name == "flip", f1.joinToString { "s${it.slide}a${it.alpha}" })
        var finite = true
        for (i in 0..20) for (f in scene(v, i / 20f, aspect)!!) for (c in f.quad) if (c.isNaN() || c.isInfinite()) finite = false
        check("scene $v: finite numbers", finite)
        var sorted = true
        for (i in 0..20) {
            val fs = scene(v, i / 20f, aspect)!!
            for (j in 1 until fs.size) if (fs[j].z > fs[j - 1].z + 1e-4f) sorted = false
        }
        check("scene $v: far faces first", sorted)
    }
    // the cube: at the half turn the two faces meet at an edge in the middle, each narrower than the screen
    run {
        val fs = TransitionScenes.build("prism", true, -1, 0, true, 0.5f, aspect)!!.filter { it.slide <= 1 }
        val xs = fs.map { f -> (0 until 4).map { f.quad[2 * it] } }
        check("cube at half turn: two faces", fs.size == 2)
        val old = fs.first { it.slide == 0 }
        val nw = fs.first { it.slide == 1 }
        // dir l: the old face goes to the left, the new one comes from the right; they share the middle edge
        check("cube at half turn: old on the left, new on the right", old.quad.slice(listOf(0, 2, 4, 6)).average() < nw.quad.slice(listOf(0, 2, 4, 6)).average())
        check("cube at half turn: faces meet", Math.abs(old.quad[2] - nw.quad[0]) < 0.03f, "${old.quad[2]} vs ${nw.quad[0]}; $xs")
    }
    run {
        val fs = TransitionScenes.build("flip", true, -1, 0, true, 0.25f, aspect)!!.filter { it.slide == 0 }
        val q = fs.first().quad
        check("flip: one edge nearer, so taller", Math.abs((q[3] - q[1]) - (q[5] - q[7])) > 0.02f, q.joinToString())
    }

    // ---- contact sheet
    val out = args.firstOrNull()
    if (out != null) {
        val ks = floatArrayOf(0.0f, 0.2f, 0.4f, 0.6f, 0.8f, 1.0f)
        val all = maskVariants().map { it to false } + sceneVariants().map { it to true }
        val tw = 128
        val th = 72
        val labelW = 190
        val img = BufferedImage(labelW + ks.size * (tw + 6), all.size * (th + 6), BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color.WHITE
        g.fillRect(0, 0, img.width, img.height)
        g.font = Font("SansSerif", Font.PLAIN, 11)
        for ((row, pair) in all.withIndex()) {
            val (v, isScene) = pair
            val y0 = row * (th + 6)
            g.color = Color.BLACK
            g.drawString(v.toString(), 4, y0 + th / 2)
            for ((col, k) in ks.withIndex()) {
                val x0 = labelW + col * (tw + 6)
                g.setClip(x0, y0, tw, th)
                g.color = Color(240, 150, 60) // old slide
                g.fillRect(x0, y0, tw, th)
                g.color = Color(60, 70, 90)
                g.drawString("OLD", x0 + 4, y0 + 14)
                if (!isScene) {
                    val s = AwtSink(aspect)
                    TransitionMasks.reveal(v.name, v.horizontal, v.dx, v.dy, v.spokes, k, aspect, s)
                    val at = java.awt.geom.AffineTransform(tw.toDouble(), 0.0, 0.0, th.toDouble(), x0.toDouble(), y0.toDouble())
                    g.color = Color(50, 110, 200) // new slide
                    g.fill(s.area.createTransformedArea(at))
                } else {
                    for (f in scene(v, k, aspect)!!) drawFace(g, f, x0, y0, tw, th)
                }
                g.setClip(null)
                g.color = Color.GRAY
                g.drawRect(x0, y0, tw, th)
            }
        }
        g.dispose()
        ImageIO.write(img, "png", File(out))
        println("contact sheet: $out")
    }
    println(if (failed == 0) "ALL PASS" else "$failed FAILED")
    if (failed != 0) System.exit(1)
}

private fun drawFace(g: java.awt.Graphics2D, f: Face, x0: Int, y0: Int, tw: Int, th: Int) {
    val p = Path2D.Float()
    for (i in 0 until 4) {
        val x = x0 + f.quad[2 * i] * tw
        val y = y0 + f.quad[2 * i + 1] * th
        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
    }
    p.closePath()
    val base = when (f.slide) {
        0 -> Color(240, 150, 60)
        1 -> Color(50, 110, 200)
        2 -> Color.WHITE
        else -> Color.BLACK
    }
    val a = (255 * f.alpha).toInt().coerceIn(0, 255)
    val sh = f.shade
    g.color = Color((base.red * sh).toInt(), (base.green * sh).toInt(), (base.blue * sh).toInt(), a)
    g.fill(p)
    if (f.slide <= 1) {
        // the top edge heavier, so a turned face shows which way up it is
        g.color = Color(255, 255, 255, a)
        g.stroke = BasicStroke(2f)
        g.drawLine((x0 + f.quad[0] * tw).toInt(), (y0 + f.quad[1] * th).toInt(), (x0 + f.quad[2] * tw).toInt(), (y0 + f.quad[3] * th).toInt())
        g.stroke = BasicStroke(1f)
        g.color = Color(0, 0, 0, a)
        g.drawString(if (f.slide == 0) "O" else "N", (x0 + (f.quad[0] + f.quad[4]) / 2 * tw).toInt() - 3, (y0 + (f.quad[1] + f.quad[5]) / 2 * th).toInt() + 4)
    }
}
