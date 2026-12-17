package app.dokinote.office.slides.anim

/**
 * TEMPORARY diagnostic for "fly-ins appear in place without moving": what the engine sent for the slide and what the
 * screen really did (taps, steps, frames drawn). The user copies it from the show's long-press bar. Remove once fixed.
 */
class AnimTrace(private val clock: () -> Long) {
    private var slide = ""
    private val events = ArrayDeque<String>()
    private var start = clock()

    /** A new slide's data arrived; [data] describes the layers and carries the engine's timeline JSON. */
    fun slide(data: String) {
        slide = data
    }

    fun add(text: String) {
        events.addLast("${clock() - start} $text")
        while (events.size > MAX_EVENTS) events.removeFirst()
    }

    fun report(): String = buildString {
        append("Dokinote animation log 1 (times in ms)\n")
        append(slide.take(MAX_SLIDE))
        append("\n--- events\n")
        for (e in events) append(e).append('\n')
    }

    private companion object {
        const val MAX_EVENTS = 250
        const val MAX_SLIDE = 60_000
    }
}
