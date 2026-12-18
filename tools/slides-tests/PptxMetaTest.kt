import app.dokinote.office.slides.PptxMeta
import app.dokinote.office.slides.SlideTransition.Kind
import java.io.File

var fails = 0
fun check(name: String, ok: Boolean, detail: String = "") {
    println((if (ok) "PASS " else "FAIL ") + name + (if (!ok && detail.isNotEmpty()) "  [$detail]" else ""))
    if (!ok) fails++
}

fun main(args: Array<String>) {
    val m = PptxMeta.read(File(args[0]))
    check("reads 14 slides", m != null && m.size == 14, "size=${m?.size}")
    m ?: return
    check("title is whitespace-normalised", m[0].title == "Quarterly review", m[0].title)
    check("notes keep their two lines", m[0].notes == "Welcome everyone.\nMention the budget.", m[0].notes)
    check("slide 2 has no notes", m[1].notes == "", m[1].notes)
    check("slide 3 is hidden, others are not", m[2].hidden && !m[0].hidden && !m[1].hidden)
    check("hidden slide keeps title and notes", m[2].title == "Hidden backup slide" && m[2].notes == "Only if asked")
    check("slide 5 (blank layout) has empty title", m[4].title == "", m[4].title)
    check("fade, medium speed = 750 ms", m[0].transition?.kind == Kind.FADE && m[0].transition?.durationMs == 750, "${m[0].transition?.kind} ${m[0].transition?.durationMs}")
    check("push from dir r moves right, slow = 1000", m[1].transition?.kind == Kind.PUSH && m[1].transition?.dx == 1 && m[1].transition?.dy == 0 && m[1].transition?.durationMs == 1000)
    check("wipe dir u moves up", m[2].transition?.kind == Kind.WIPE && m[2].transition?.dy == -1 && m[2].transition?.dx == 0)
    check("auto-advance 3000 ms read", m[2].advanceAfterMs == 3000, "${m[2].advanceAfterMs}")
    check("others have no auto-advance", m[0].advanceAfterMs == null && m[1].advanceAfterMs == null)
    check("morph is kept (not replaced by its plain fade fallback)", m[3].transition?.kind == Kind.MORPH && m[3].transition?.name == "morph" && m[3].transition!!.durationMs >= 700, "${m[3].transition?.kind} ${m[3].transition?.durationMs}")
    check("split vert in", m[4].transition?.kind == Kind.SPLIT && m[4].transition?.horizontal == false && m[4].transition?.outwards == false)
    check("fast = 500 ms", m[4].transition?.durationMs == 500, "${m[4].transition?.durationMs}")
    check("zoom out, explicit p14:dur 900", m[5].transition?.kind == Kind.ZOOM && m[5].transition?.outwards == true && m[5].transition?.durationMs == 900, "${m[5].transition?.durationMs}")
    check("dissolve is a drawn effect now", m[6].transition?.kind == Kind.EFFECT && m[6].transition?.approximated == false && m[6].transition?.name == "dissolve")
    check("wheel keeps its spokes", m[7].transition?.kind == Kind.EFFECT && m[7].transition?.name == "wheel" && m[7].transition?.spokes == 8, "${m[7].transition?.kind} ${m[7].transition?.spokes}")
    check("p14 doors horz is chosen over the fade fallback, 1400 ms", m[8].transition?.kind == Kind.EFFECT && m[8].transition?.name == "doors" && m[8].transition?.horizontal == true && m[8].transition?.durationMs == 1400, "${m[8].transition?.kind} ${m[8].transition?.name} ${m[8].transition?.durationMs}")
    check("prism dir r travels right", m[9].transition?.kind == Kind.EFFECT && m[9].transition?.name == "prism" && m[9].transition?.dx == 1, "${m[9].transition?.name} ${m[9].transition?.dx}")
    check("strips dir lu goes left and up", m[10].transition?.kind == Kind.EFFECT && m[10].transition?.dx == -1 && m[10].transition?.dy == -1)
    check("an effect we cannot draw uses the file's own fallback (a fade)", m[11].transition?.kind == Kind.FADE && m[11].transition?.name == "fade", "${m[11].transition?.kind} ${m[11].transition?.name}")
    check("reveal is a pull to the right", m[12].transition?.kind == Kind.PULL && m[12].transition?.dx == 1)
    check("shred is drawn as vertical random bars", m[13].transition?.kind == Kind.EFFECT && m[13].transition?.name == "randomBar" && m[13].transition?.horizontal == false)
    check("resolve ../ paths", PptxMeta.resolve("ppt/slides/", "../notesSlides/notesSlide1.xml") == "ppt/notesSlides/notesSlide1.xml")
    check("resolve plain target", PptxMeta.resolve("ppt/", "slides/slide2.xml") == "ppt/slides/slide2.xml")
    check("resolve absolute target", PptxMeta.resolve("ppt/", "/ppt/slides/slide2.xml") == "ppt/slides/slide2.xml")
    check("non-pptx is null", PptxMeta.read(File("PptxMetaTest.kt")) == null)
    println(if (fails == 0) "ALL PASS" else "$fails FAILED")
    if (fails > 0) System.exit(1)
}
