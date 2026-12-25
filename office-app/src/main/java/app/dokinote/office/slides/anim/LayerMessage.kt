package app.dokinote.office.slides.anim

/** An animated object's layer, as renderNextSlideLayer describes it: its id, its rectangle in twips, shown before the first click. */
class AnimatedLayer(
    val key: String, val x: Double, val y: Double, val width: Double, val height: Double, val initVisible: Boolean,
    /** For a paragraph of text: its colour, as ARGB (the engine gives it so a colour change can start from it). */
    val fontColor: Int? = null,
) {
    companion object {
        /** Null for every other layer (background, master page, objects that do not animate, fields). */
        fun parse(json: String): AnimatedLayer? {
            val o = MiniJson.parse(json) as? Map<*, *> ?: return null
            if (o["type"] != "animated") return null
            val c = o["content"] as? Map<*, *> ?: return null
            val key = (c["hash"] as? String)?.takeIf { it.isNotEmpty() } ?: return null
            // The rectangle is inside "content", next to the hash (engine: SlideshowLayerRenderer::writeAnimated...).
            val b = c["bounds"] as? Map<*, *> ?: return null
            return AnimatedLayer(
                key, b["x"] as? Double ?: return null, b["y"] as? Double ?: return null,
                b["width"] as? Double ?: return null, b["height"] as? Double ?: return null,
                c["initVisible"] as? Boolean ?: true,
                Colors.parse(c["fontColor"] as? String),
            )
        }
    }
}
