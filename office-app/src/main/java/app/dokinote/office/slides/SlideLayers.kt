package app.dokinote.office.slides

import android.graphics.Bitmap
import android.graphics.Canvas
import app.dokinote.office.lok.EngineB
import app.dokinote.office.slides.anim.AnimPlayer
import app.dokinote.office.slides.anim.AnimatedLayer
import app.dokinote.office.slides.anim.Box
import app.dokinote.office.slides.anim.TextPieces
import app.dokinote.office.viewer.EngineClient
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** One animated object, cut out of its layer. [box] is the object itself, [drawBox] the (slightly larger) picture; both as fractions of the slide. */
class AnimLayer(val box: Box, val drawBox: Box, val bitmap: Bitmap, val initVisible: Boolean, val fontColor: Int? = null) {
    /** Where the words and letters of the picture are; found when a text build needs them (see [SlideUi]). */
    var pieces: TextPieces? = null

    /** Fill and text colours of the picture and masks for recolouring it; made when a colour animation needs them. */
    var colors: LayerColors? = null

    fun recycle() {
        colors?.recycle()
        colors = null
        bitmap.recycle()
    }
}

/**
 * A slide painted in layers by the engine. [base] is everything under the first animated object. [animated] is the rest,
 * bottom to top: each animated object on its own, and the still objects lying above one (keys "still0", "still1" ...).
 */
class LayerSet(val index: Int, val base: Bitmap, val animated: LinkedHashMap<String, AnimLayer>) {
    /** The slide as it looks before its first click, composed on demand for the transition into it. */
    var entry: Bitmap? = null

    fun recycle() {
        entry?.recycle()
        entry = null
        base.recycle()
        for (l in animated.values) l.recycle()
    }
}

/** A slide in a show with its animation timeline: [step] -1 = before the first click, [t] = seconds into the step. */
/** [reqW] is the picture width the layers were asked for, so layers for an old window size can be told apart. */
class SlideAnim(val index: Int, val layers: LayerSet, val player: AnimPlayer, val reqW: Int = 0) {
    /** Interactive sequences a tap started: sequence number -> uptime (ms) of the tap, oldest first. */
    val triggered = LinkedHashMap<Int, Long>()
    var step = -1
    var t = 0.0
    var running = false
    var startMs = 0L
}

/**
 * Fetches a slide as layers through the engine bridge (EngineB.SS_*). While it runs it holds the renderer back, because
 * both use the engine's one shared picture buffer and every layer has to be copied out before the next request.
 */
class SlideLayerLoader(
    private val client: EngineClient,
    private val twW: Long,
    private val twH: Long,
    private val renderer: SlideRenderer,
) {
    private class Job(val index: Int, val w: Int, val h: Int, val done: (LayerSet?) -> Unit) {
        var width = w
        var height = h
        var base: Bitmap? = null
        var above: Bitmap? = null // still objects painted since the last animated one, not yet put in [animated]
        var stills = 0
        var hash = ""
        val animated = LinkedHashMap<String, AnimLayer>()
    }

    private var job: Job? = null

    // The renderer holds only one waiting exclusive task, so requests are queued here and handed over one at a time.
    private val queue = ArrayDeque<Job>()
    private var requested = false

    fun load(index: Int, hash: String, w: Int, h: Int, done: (LayerSet?) -> Unit) {
        queue.addLast(Job(index, w, h, done).also { it.hash = hash })
        kick()
    }

    private fun kick() {
        if (job != null || requested) return
        val j = queue.removeFirstOrNull() ?: return
        requested = true
        renderer.runExclusive {
            requested = false
            job = j
            client.sendExtra(EngineB.SS_BEGIN) {
                it.putString("hash", j.hash)
                it.putInt("slide", j.index)
                it.putInt("w", j.w)
                it.putInt("h", j.h)
                it.putBoolean("background", true)
                it.putBoolean("master", true)
            }
        }
    }

    /** True when the message belonged to the loader. */
    fun onMessage(what: Int, d: android.os.Bundle): Boolean {
        when (what) {
            EngineB.SS_BEGIN_R -> {
                val j = job ?: return true
                if (!d.getBoolean("ok")) { finish(j, null); return true }
                j.width = d.getInt("w")
                j.height = d.getInt("h")
                requestNext(j)
            }
            EngineB.SS_NEXT_R -> {
                val j = job ?: return true
                if (!d.getBoolean("ok")) { finish(j, null); return true }
                if (d.getBoolean("done")) {
                    keepStills(j)
                    val base = j.base
                    finish(j, if (base == null) null else LayerSet(j.index, base, j.animated))
                    return true
                }
                if (d.getBoolean("bitmap")) takeLayer(j, d.getString("json").orEmpty())
                requestNext(j)
            }
            else -> return false
        }
        return true
    }

    private fun requestNext(j: Job) {
        client.sendExtra(EngineB.SS_NEXT) { it.putInt("bytes", j.width * j.height * 4) }
    }

    private fun finish(j: Job, result: LayerSet?) {
        job = null
        client.sendExtra(EngineB.SS_CLEANUP) { }
        renderer.endExclusive()
        if (result == null) {
            j.above?.recycle()
            j.base?.recycle()
            for (l in j.animated.values) l.recycle()
        }
        j.done(result)
        kick()
    }

    private fun takeLayer(j: Job, json: String) {
        val bmp = try {
            Bitmap.createBitmap(j.width, j.height, Bitmap.Config.ARGB_8888).also { client.readBig(it) }
        } catch (_: OutOfMemoryError) {
            return
        }
        val info = AnimatedLayer.parse(json)
        if (info != null && twW > 0 && twH > 0) {
            val fx = info.x / twW
            val fy = info.y / twH
            val fw = info.width / twW
            val fh = info.height / twH
            val pad = 3
            val x0 = max(0, floor(fx * j.width).toInt() - pad)
            val y0 = max(0, floor(fy * j.height).toInt() - pad)
            val x1 = min(j.width, Math.ceil((fx + fw) * j.width).toInt() + pad)
            val y1 = min(j.height, Math.ceil((fy + fh) * j.height).toInt() + pad)
            if (x1 - x0 >= 2 && y1 - y0 >= 2) {
                try {
                    keepStills(j)
                    val crop = Bitmap.createBitmap(bmp, x0, y0, x1 - x0, y1 - y0)
                    if (crop !== bmp) bmp.recycle()
                    j.animated[info.key] = AnimLayer(Box(fx, fy, fw, fh), boxOf(j, x0, y0, x1, y1), crop, info.initVisible, info.fontColor)
                } catch (_: OutOfMemoryError) {
                }
                return
            }
        }
        // A still layer: part of the background until something animated lies under it.
        try {
            if (j.animated.isEmpty()) {
                val base = j.base ?: Bitmap.createBitmap(j.width, j.height, Bitmap.Config.ARGB_8888).also { j.base = it }
                Canvas(base).drawBitmap(bmp, 0f, 0f, null)
            } else {
                val above = j.above ?: Bitmap.createBitmap(j.width, j.height, Bitmap.Config.ARGB_8888).also { j.above = it }
                Canvas(above).drawBitmap(bmp, 0f, 0f, null)
            }
        } catch (_: OutOfMemoryError) {
        }
        bmp.recycle()
    }

    private fun boxOf(j: Job, x0: Int, y0: Int, x1: Int, y1: Int) =
        Box(x0.toDouble() / j.width, y0.toDouble() / j.height, (x1 - x0).toDouble() / j.width, (y1 - y0).toDouble() / j.height)

    /** Cuts the painted part out of [Job.above] and stacks it over the animated objects so far. */
    private fun keepStills(j: Job) {
        val above = j.above ?: return
        j.above = null
        var left = above.width
        var right = 0
        var top = -1
        var bottom = 0
        val row = IntArray(above.width)
        for (y in 0 until above.height) {
            above.getPixels(row, 0, above.width, 0, y, above.width, 1)
            var first = 0
            while (first < row.size && row[first] ushr 24 == 0) first++
            if (first == row.size) continue
            var last = row.size - 1
            while (row[last] ushr 24 == 0) last--
            left = min(left, first)
            right = max(right, last + 1)
            if (top < 0) top = y
            bottom = y + 1
        }
        if (top < 0) { above.recycle(); return } // nothing visible
        try {
            val crop = Bitmap.createBitmap(above, left, top, right - left, bottom - top)
            if (crop !== above) above.recycle()
            val box = boxOf(j, left, top, right, bottom)
            j.animated["still${j.stills++}"] = AnimLayer(box, box, crop, true)
        } catch (_: OutOfMemoryError) {
        }
    }
}
