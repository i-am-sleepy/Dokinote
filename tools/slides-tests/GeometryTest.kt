import app.dokinote.office.slides.SlideGeometry as G
import kotlin.math.abs

var fails = 0
fun check(name: String, ok: Boolean, d: String = "") { println((if (ok) "PASS " else "FAIL ") + name + (if (!ok) "  [$d]" else "")); if (!ok) fails++ }
fun near(a: Float, b: Float, e: Float = 0.01f) = abs(a - b) <= e
fun main() {
    // 16:9 slide on a 1080x2400 portrait screen: full width, centred vertically
    val f = G.fit(1080f, 2400f, 16f / 9f)
    check("fit portrait: full width", near(f[2], 1080f) && near(f[3], 607.5f) && near(f[0], 0f) && near(f[1], (2400f - 607.5f) / 2f), f.joinToString())
    val l = G.fit(2400f, 1080f, 16f / 9f)
    check("fit landscape: full height", near(l[3], 1080f) && near(l[2], 1920f) && near(l[0], 240f), l.joinToString())
    val sq = G.fit(1000f, 1000f, 4f / 3f)
    check("fit 4:3 in square", near(sq[2], 1000f) && near(sq[3], 750f))
    // clamp: at zoom 1 in portrait nothing can pan; at zoom 3 pan limited to +-(w*3-viewW)/2
    val c1 = G.clampPan(1080f, 2400f, f, 1f, 500f, 500f)
    check("no pan at zoom 1", near(c1[0], 0f) && near(c1[1], 0f))
    val c3 = G.clampPan(1080f, 2400f, f, 3f, 5000f, 5000f)
    check("pan limited at zoom 3 (x), y stays centred (slide shorter than view)", near(c3[0], (1080f * 3 - 1080f) / 2f) && near(c3[1], 0f), c3.joinToString())
    // zoom about a point keeps the slide point under the finger fixed
    val fx = 800f; val fy = 1500f
    fun slidePoint(zoom: Float, tx: Float, ty: Float): FloatArray {
        val d = G.display(1080f, 2400f, f, zoom, tx, ty)
        return floatArrayOf((fx - d[0]) / d[2], (fy - d[1]) / d[3])
    }
    val before = slidePoint(1f, 0f, 0f)
    val p = G.zoomAbout(1f, 2.5f, fx, fy, 1080f, 2400f, 0f, 0f)
    val after = slidePoint(2.5f, p[0], p[1])
    check("zoomAbout keeps focal point", near(before[0], after[0], 0.0005f) && near(before[1], after[1], 0.0005f), "${before.joinToString()} vs ${after.joinToString()}")
    // visible region
    val d2 = G.display(1080f, 2400f, f, 2f, 0f, 0f)
    val r = G.visibleRegion(1080f, 2400f, d2)
    check("zoom 2 centred shows the middle quarter in x", near(r[0], 0.25f) && near(r[2], 0.75f), r.joinToString())
    check("zoom 2: slide shorter than screen so full height visible", near(r[1], 0f) && near(r[3], 1f), r.joinToString())
    val e = G.expand(floatArrayOf(0.25f, 0f, 0.75f, 1f), 0.2f)
    check("expand clamps to slide", near(e[0], 0.15f) && near(e[1], 0f) && near(e[2], 0.85f) && near(e[3], 1f), e.joinToString())
    // pixel budgets
    val m = G.mainPixels(1080f, 16f / 9f, 1.25f, 2_000_000)
    check("main picture within budget and aspect", m[0] * m[1] <= 2_000_000 && near(m[0].toFloat() / m[1], 16f / 9f, 0.02f) && m[0] >= 1300, m.joinToString())
    val big = G.mainPixels(2400f, 16f / 9f, 1.25f, 2_000_000)
    check("landscape fullscreen capped to 2 MP", big[0] * big[1] <= 2_000_000 && big[0] > 1700, big.joinToString())
    val rp = G.regionPixels(1080f, 1800f, 1f, 2_000_000)
    check("region render capped to 2 MP", rp[0] * rp[1] <= 2_000_000 && near(rp[0].toFloat() / rp[1], 0.6f, 0.01f), rp.joinToString())
    val t = G.thumbPixels(16f / 9f, 400)
    check("thumbnail 400x225", t[0] == 400 && t[1] == 225, t.joinToString())
    val tp = G.thumbPixels(0.75f, 400)
    check("portrait thumbnail 300x400", tp[0] == 300 && tp[1] == 400, tp.joinToString())
    // stepping with hidden slides
    val hidden = { i: Int -> i == 2 || i == 3 }
    check("skip hidden forward", G.step(1, 1, 6, hidden, true) == 4)
    check("skip hidden backward", G.step(4, -1, 6, hidden, true) == 1)
    check("do not skip when browsing", G.step(1, 1, 6, hidden, false) == 2)
    check("stay at the end", G.step(5, 1, 6, hidden, true) == 5)
    check("stay at the start", G.step(0, -1, 6, hidden, true) == 0)
    check("trailing hidden slides: stay", G.step(1, 1, 4, hidden, true) == 1)
    check("clamp zoom", G.clampZoom(0.2f) == 1f && G.clampZoom(99f) == 6f)
    println(if (fails == 0) "ALL PASS" else "$fails FAILED"); if (fails > 0) System.exit(1)
}
