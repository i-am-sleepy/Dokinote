import app.dokinote.office.slides.FilterMasks
import app.dokinote.office.slides.MaskSink
import app.dokinote.office.slides.anim.FilterState
import kotlin.math.abs

private var bad = 0
private fun ok(name: String, c: Boolean, d: String = "") { println((if (c) "PASS " else "FAIL ") + name + (if (!c) "  [$d]" else "")); if (!c) bad++ }

private class Area : MaskSink {
    var a = 0.0
    var shapes = 0
    override fun rect(l: Float, t: Float, r: Float, b: Float) { a += (r - l) * (b - t); shapes++ }
    override fun polygon(xy: FloatArray, n: Int) {
        var s = 0.0
        for (i in 0 until n) { val j = (i + 1) % n; s += xy[2 * i] * xy[2 * j + 1] - xy[2 * j] * xy[2 * i + 1] }
        a += abs(s) / 2; shapes++
    }
}

private fun area(type: String, sub: String?, progress: Double, out: Boolean = false, reverse: Boolean = false): Pair<FilterMasks.Kind, Double> {
    val s = Area()
    val k = FilterMasks.build(FilterState(type, sub, progress, out, reverse), 1.78f, s)
    return k to s.a
}

fun main() {
    // (type, sub, reverse = "in" variant)
    val cases = listOf(
        Triple("BlindWipe", "Horizontal", false), Triple("BlindWipe", "Vertical", false),
        Triple("CheckerBoardWipe", "Across", false), Triple("CheckerBoardWipe", "Down", false),
        Triple("RandomBarWipe", "Horizontal", false), Triple("EllipseWipe", "Horizontal", false), Triple("EllipseWipe", "Horizontal", true),
        Triple("IrisWipe", "Diamond", false), Triple("IrisWipe", "Diamond", true), Triple("IrisWipe", "Rectangle", false), Triple("IrisWipe", "Rectangle", true),
        Triple("FourBoxWipe", "CornersIn", false), Triple("FourBoxWipe", "CornersIn", true), Triple("FanWipe", "CenterTop", false),
        Triple("PineWheelWipe", "4Blade", false), Triple("PineWheelWipe", "8Blade", false), Triple("WaterfallWipe", "HorizontalRight", false),
        Triple("WaterfallWipe", "HorizontalLeft", true), Triple("BarnDoorWipe", "Vertical", false), Triple("BarnDoorWipe", "Horizontal", true),
        Triple("Dissolve", "Default", false), Triple("SlideWipe", "FromLeft", false), Triple("SlideWipe", "FromBottom", false),
    )
    for ((type, sub, rev) in cases) {
        val name = "$type/$sub${if (rev) " reversed" else ""}"
        val (k0, a0) = area(type, sub, 0.0, reverse = rev)
        val (k1, a1) = area(type, sub, 1.0, reverse = rev)
        val inv = k1 == FilterMasks.Kind.INVERSE
        // nothing visible at the start, everything at the end (for an inverse shape: the hole is the whole picture / nothing)
        val startOk = if (inv) a0 > 0.9 else a0 < 0.001
        val endOk = if (inv) a1 < 0.001 else a1 > 0.9
        ok("$name: starts empty and ends full", k0 != FilterMasks.Kind.NONE && startOk && endOk, "kind=$k0/$k1 a0=$a0 a1=$a1")
        val (_, am) = area(type, sub, 0.5, reverse = rev)
        // shapes that overlap (plus, wedge, wheel) add up to more than the picture, so only growth is checked for them
        val overlapping = type == "FourBoxWipe" || type == "FanWipe" || type == "PineWheelWipe"
        ok("$name: half way is in between", if (overlapping) (if (inv) am < a0 else am > a0) else am in 0.02..0.98 || type == "Dissolve", "a=$am")
    }
    ok("Fade is not a shape", area("Fade", "CrossFade", 0.5).first == FilterMasks.Kind.NONE)
    ok("an exit runs the shape backwards", area("EllipseWipe", "Horizontal", 0.25, out = true).second > area("EllipseWipe", "Horizontal", 0.75, out = true).second)
    println(if (bad == 0) "ALL PASS" else "$bad FAILED")
    if (bad != 0) System.exit(1)
}
