import app.dokinote.office.slides.anim.AnimatedLayer

private var fails = 0
private fun check(name: String, ok: Boolean, detail: String = "") {
    if (!ok) fails++
    println((if (ok) "PASS " else "FAIL ") + name + if (ok || detail.isEmpty()) "" else " ($detail)")
}

fun main() {
    // Messages exactly as renderNextSlideLayer (LibreOffice 26.2, see engine_probe.cpp) sends them. The rectangle is
    // inside "content": reading it from the top level made every object look still, so nothing animated on the phone.
    val animated = """{ "group": "DrawPage", "index": 1, "slideHash": "94713400167760", "type": "animated", "content": { "hash": "94713425466176", "initVisible": false, "type": "bitmap", "content": { "type": "%IMAGETYPE%", "checksum": "%IMAGECHECKSUM%"}, "bounds": { "x": 7200, "y": 3600, "width": 4801, "height": 4801}}}"""
    val background = """{ "group": "Background", "index": 0, "slideHash": "94079065849712", "type": "bitmap", "content": { "type": "%IMAGETYPE%", "checksum": "%IMAGECHECKSUM%"}}"""
    val master = """{ "group": "MasterPage", "index": 0, "slideHash": "94079065849712", "isField": true, "type": "placeholder", "content": { "type": "DateTime", "hash": "128"}}"""
    val still = """{ "group": "DrawPage", "index": 0, "slideHash": "94079065849712", "type": "bitmap", "content": { "type": "%IMAGETYPE%", "checksum": "%IMAGECHECKSUM%"}}"""

    val a = AnimatedLayer.parse(animated)
    check("animated layer is recognised", a != null)
    check("its id", a?.key == "94713425466176", a?.key.orEmpty())
    check("its rectangle in twips", a != null && a.x == 7200.0 && a.y == 3600.0 && a.width == 4801.0 && a.height == 4801.0)
    check("hidden before the first click", a?.initVisible == false)
    check("background is not animated", AnimatedLayer.parse(background) == null)
    check("master page field is not animated", AnimatedLayer.parse(master) == null)
    check("still object is not animated", AnimatedLayer.parse(still) == null)
    check("garbage is not animated", AnimatedLayer.parse("not json") == null && AnimatedLayer.parse("") == null)
    check("no rectangle, no animated layer", AnimatedLayer.parse(animated.replace("\"bounds\"", "\"bounds2\"")) == null)
    check("a missing initVisible means visible", AnimatedLayer.parse(animated.replace("\"initVisible\": false,", ""))?.initVisible == true)
    println(if (fails == 0) "ALL PASS" else "$fails FAILED")
    if (fails > 0) System.exit(1)
}
