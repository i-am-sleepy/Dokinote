import app.dokinote.office.slides.MorphPlanner
import app.dokinote.office.slides.PptxMeta
import app.dokinote.office.slides.ShapeBox
import app.dokinote.office.slides.ShapeKind
import app.dokinote.office.slides.SlideTransition.Kind
import java.io.File
import kotlin.math.abs

var fails = 0
fun check(name: String, ok: Boolean, d: String = "") { println((if (ok) "PASS " else "FAIL ") + name + (if (!ok) "  [$d]" else "")); if (!ok) fails++ }
fun near(a: Float, b: Float, e: Float = 0.002f) = abs(a - b) <= e

fun main(args: Array<String>) {
    val m = PptxMeta.read(File(args[0]))
    check("5 slides read", m != null && m.size == 5, "${m?.size}")
    m ?: return
    val s1 = m[0].shapes; val s2 = m[1].shapes; val s3 = m[2].shapes
    check("slide 1 has 4 positioned objects", s1.size == 4, s1.joinToString { it.name })
    check("slide 2 has 5 positioned objects", s2.size == 5, s2.joinToString { it.name })
    val box = s1.firstOrNull { it.name == "Box" }
    check("Box position as fractions of a 10 x 5.625 in slide", box != null && near(box.x, 0.1f) && near(box.y, 1f / 5.625f) && near(box.w, 0.2f) && near(box.h, 1f / 5.625f), "${box?.x} ${box?.y} ${box?.w} ${box?.h}")
    check("Box text is its key", box?.key == "hello", box?.key ?: "null")
    check("picture key is the image file", s1.first { it.name == "Pic" }.key.startsWith("img:ppt/media/") && s1.first { it.name == "Pic" }.kind == ShapeKind.PICTURE, s1.first { it.name == "Pic" }.key)
    check("same image on both slides = same key", s1.first { it.name == "Pic" }.key == s2.first { it.name == "Other name" }.key)
    check("rotation read", near(s1.first { it.name == "Spin" }.rotation, 30f, 0.1f), "${s1.first { it.name == "Spin" }.rotation}")
    check("morph transition chosen over its fade fallback", m[1].transition?.kind == Kind.MORPH && m[1].transition?.durationMs == 1500, "${m[1].transition?.kind} ${m[1].transition?.durationMs}")
    val plan = MorphPlanner.plan(s1, s2)
    val names = plan.map { it.a.name }.sorted()
    check("plan moves Box and the renamed picture only", names == listOf("Box", "Pic"), names.toString())
    check("plan pairs the picture with its new name", plan.any { it.a.name == "Pic" && it.b.name == "Other name" })
    check("unchanged and rotated objects are left alone", plan.none { it.a.name == "Static" || it.a.name == "Spin" })
    check("a new object is not paired", plan.none { it.b.name == "Brand new" })
    // Duplicated slides keep default names: same name but a different picture must not be morphed (PowerPoint needs "!!" for that).
    fun pic(n: String, key: String, x: Float, y: Float, w: Float, h: Float) = ShapeBox(n, ShapeKind.PICTURE, x, y, w, h, 0f, key, null)
    fun txt(n: String, key: String, x: Float, y: Float, w: Float, h: Float) = ShapeBox(n, ShapeKind.SHAPE, x, y, w, h, 0f, key, null)
    check("same default name, different picture: not paired", MorphPlanner.plan(listOf(pic("Picture 4", "img:a", 0.5f, 0.2f, 0.4f, 0.5f)), listOf(pic("Picture 4", "img:b", 0.1f, 0.6f, 0.2f, 0.3f))).isEmpty())
    check("same name starting with !!: paired even with another picture", MorphPlanner.plan(listOf(pic("!!hero", "img:a", 0.5f, 0.2f, 0.4f, 0.5f)), listOf(pic("!!hero", "img:b", 0.1f, 0.6f, 0.2f, 0.3f))).size == 1)
    check("a !! name does not match a plain one", MorphPlanner.plan(listOf(pic("!!hero", "img:a", 0.5f, 0.2f, 0.4f, 0.5f)), listOf(pic("hero", "img:b", 0.1f, 0.6f, 0.2f, 0.3f))).isEmpty())
    check("same picture under any name: paired", MorphPlanner.plan(listOf(pic("Picture 1", "img:a", 0.5f, 0.2f, 0.4f, 0.5f)), listOf(pic("Picture 9", "img:a", 0.1f, 0.6f, 0.2f, 0.3f))).size == 1)
    check("a wide title turning into a short one with the same name: not stretched into it", MorphPlanner.plan(listOf(txt("Title 1", "many words here", 0.19f, 0.08f, 0.6f, 0.11f)), listOf(txt("Title 1", "thanks", 0.18f, 0.24f, 0.31f, 0.17f))).isEmpty())
    check("same-named text of a similar shape that moves: paired", MorphPlanner.plan(listOf(txt("Title 1", "step 1", 0.1f, 0.08f, 0.4f, 0.12f)), listOf(txt("Title 1", "step 2", 0.1f, 0.5f, 0.4f, 0.12f))).size == 1)
    check("a pair whose new place covers another pair's old place is dropped", MorphPlanner.plan(
        listOf(pic("p", "img:a", 0.1f, 0.1f, 0.2f, 0.2f), pic("q", "img:b", 0.6f, 0.6f, 0.2f, 0.2f)),
        listOf(pic("p", "img:a", 0.6f, 0.6f, 0.2f, 0.2f), pic("q", "img:b", 0.1f, 0.5f, 0.2f, 0.2f))).size == 1)
    check("nothing to move between unrelated slides", MorphPlanner.plan(s1, emptyList()).isEmpty())
    val v = s3.firstOrNull { it.kind == ShapeKind.VIDEO }
    check("embedded movie found with its zip path", v != null && v.media != null && v.media!!.startsWith("ppt/media/") && v.media!!.endsWith(".mp4"), "${v?.media}")
    check("movie box is on the slide", v != null && near(v.x, 0.2f) && near(v.w, 0.4f), "${v?.x} ${v?.w}")
    check("videos are never morphed", MorphPlanner.plan(s3, s3).isEmpty())
    val a = m[3].shapes.firstOrNull { it.kind == ShapeKind.VIDEO }?.cue
    check("automatic video: plays by itself, looped, volume 0.3, not muted", a != null && a.auto && a.loop && !a.muted && near(a.volume, 0.3f), "${a?.auto} ${a?.loop} ${a?.volume}")
    check("automatic video: trimmed 1500 ms at the start, 2000 at the end", a != null && a.trimStartMs == 1500 && a.trimEndMs == 2000, "${a?.trimStartMs} ${a?.trimEndMs}")
    val c = m[4].shapes.firstOrNull { it.kind == ShapeKind.VIDEO }?.cue
    check("click video: not automatic, not looped, full volume, not trimmed", c != null && !c.auto && !c.loop && near(c.volume, 1f) && c.trimStartMs == 0 && c.trimEndMs == 0, "${c?.auto} ${c?.loop} ${c?.volume}")
    check("a video that only has a media node (python-pptx default) is not automatic, volume 0.8", s3.firstOrNull { it.kind == ShapeKind.VIDEO }?.cue.let { it != null && !it.auto && !it.loop && near(it.volume, 0.8f) })
    println(if (fails == 0) "ALL PASS" else "$fails FAILED"); if (fails > 0) System.exit(1)
}
