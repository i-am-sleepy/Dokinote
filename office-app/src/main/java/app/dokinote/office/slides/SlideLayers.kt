package app.dokinote.office.slides

import android.graphics.Bitmap
import android.graphics.Canvas
import app.dokinote.office.lok.EngineB
import app.dokinote.office.slides.anim.AnimPlayer
import app.dokinote.office.slides.anim.Box
import app.dokinote.office.viewer.EngineClient
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** One animated object, cut out of its layer. [box] is the object itself, [drawBox] the (slightly larger) picture; both as fractions of the slide. */
class AnimLayer(val box: Box, val drawBox: Box, val bitmap: Bitmap, val initVisible: Boolean)

/** A slide painted in layers by the engine: everything that does not animate merged into [base], and each animated object on its own, in z-order. */
class LayerSet(val index: Int, val base: Bitmap, val animated: LinkedHashMap<String, AnimLayer>) {
    fun recycle() {
        base.recycle()
        for (l in animated.values) l.bitmap.recycle()
    }
}

/** A slide in a show with its animation timeline: [step] -1 = before the first click, [t] = seconds into the step. */
class SlideAnim(val index: Int, val layers: LayerSet, val player: AnimPlayer) {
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
        val animated = LinkedHashMap<String, AnimLayer>()
    }

    private var job: Job? = null

    fun load(index: Int, hash: String, w: Int, h: Int, done: (LayerSet?) -> Unit) {
        val j = Job(index, w, h, done)
        renderer.runExclusive {
            job = j
            client.sendExtra(EngineB.SS_BEGIN) {
                it.putString("hash", hash)
                it.putInt("slide", index)
                it.putInt("w", w)
                it.putInt("h", h)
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
            j.base?.recycle()
            for (l in j.animated.values) l.bitmap.recycle()
        }
        j.done(result)
    }

    private fun takeLayer(j: Job, json: String) {
        val bmp = try {
            Bitmap.createBitmap(j.width, j.height, Bitmap.Config.ARGB_8888).also { client.readBig(it) }
        } catch (_: OutOfMemoryError) {
            return
        }
        val o = try { JSONObject(json) } catch (_: Exception) { null }
        if (o != null && o.optString("type") == "animated") {
            val c = o.optJSONObject("content")
            val hash = c?.optString("hash").orEmpty()
            val b = o.optJSONObject("bounds")
            if (hash.isNotEmpty() && b != null && twW > 0 && twH > 0) {
                val fx = b.optDouble("x") / twW
                val fy = b.optDouble("y") / twH
                val fw = b.optDouble("width") / twW
                val fh = b.optDouble("height") / twH
                val pad = 3
                val x0 = max(0, floor(fx * j.width).toInt() - pad)
                val y0 = max(0, floor(fy * j.height).toInt() - pad)
                val x1 = min(j.width, Math.ceil((fx + fw) * j.width).toInt() + pad)
                val y1 = min(j.height, Math.ceil((fy + fh) * j.height).toInt() + pad)
                if (x1 - x0 >= 2 && y1 - y0 >= 2) {
                    try {
                        val crop = Bitmap.createBitmap(bmp, x0, y0, x1 - x0, y1 - y0)
                        if (crop !== bmp) bmp.recycle()
                        j.animated[hash] = AnimLayer(
                            Box(fx, fy, fw, fh),
                            Box(x0.toDouble() / j.width, y0.toDouble() / j.height, (x1 - x0).toDouble() / j.width, (y1 - y0).toDouble() / j.height),
                            crop, c?.optBoolean("initVisible", true) ?: true,
                        )
                        return
                    } catch (_: OutOfMemoryError) {
                        return
                    }
                }
            }
        }
        // Background, master page and objects that do not animate are merged into one picture.
        try {
            val base = j.base ?: Bitmap.createBitmap(j.width, j.height, Bitmap.Config.ARGB_8888).also { j.base = it }
            Canvas(base).drawBitmap(bmp, 0f, 0f, null)
        } catch (_: OutOfMemoryError) {
        }
        bmp.recycle()
    }
}
