package app.dokinote.office.slides

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.dokinote.office.viewer.EngineClient

/**
 * Asks the engine for slide pictures, one request at a time (the engine answers through one shared buffer), and keeps
 * them: whole slides for the slide on screen and its neighbours, small previews for the strip and the overview, and
 * one sharp picture of the zoomed-in part of the slide. The next request is chosen when the last one has answered, so
 * what the user is looking at always goes first. Main thread only.
 */
class SlideRenderer(
    private val client: EngineClient,
    val count: Int,
    slideWTwips: Long,
    slideHTwips: Long,
    private val onChange: () -> Unit,
) {
    class Full(val bmp: Bitmap, val pxW: Int)
    class Detail(val part: Int, val region: FloatArray, val bmp: Bitmap)
    private class DetailWish(val part: Int, val region: FloatArray, val pxW: Int, val pxH: Int)
    private class Job(val id: Int, val kind: Int, val part: Int, val pxW: Int, val pxH: Int, val region: FloatArray?)

    private val twW = slideWTwips.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
    private val twH = slideHTwips.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
    val aspect: Float = twW.toFloat() / twH

    private val fullCache = object : LruCache<Int, Full>(FULL_BYTES) {
        override fun sizeOf(key: Int, value: Full): Int = value.bmp.byteCount
    }
    private val thumbCache = object : LruCache<Int, Bitmap>(THUMB_BYTES) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }

    /** Changes whenever a picture arrives; Compose lists read it to redraw their previews. */
    var thumbVersion by mutableIntStateOf(0)
        private set

    var detail: Detail? = null
        private set

    private var focusPart = 0
    private var needW = 960
    private var needH = 540
    private var detailWish: DetailWish? = null
    private val thumbWish = LinkedHashSet<Int>()
    private val failures = IntArray(count)
    private var inflight: Job? = null
    private var nextId = 2_000_000
    private var released = false

    fun full(part: Int): Full? = fullCache.get(part)
    fun thumb(part: Int): Bitmap? = thumbCache.get(part)

    /** The slide on screen changed, or the view changed size: whole-slide pictures should be [w] x [h] px. */
    fun focus(part: Int, w: Int, h: Int) {
        if (part != focusPart) {
            focusPart = part
            detail = null
            detailWish = null
        }
        needW = w
        needH = h
        pump()
    }

    fun requestDetail(part: Int, region: FloatArray, pxW: Int, pxH: Int) {
        detailWish = DetailWish(part, region, pxW, pxH)
        pump()
    }

    fun clearDetail() {
        detail = null
        detailWish = null
    }

    fun wantThumb(part: Int) {
        if (part in 0 until count && thumbCache.get(part) == null) {
            thumbWish.add(part)
            pump()
        }
    }

    fun dropThumb(part: Int) {
        thumbWish.remove(part)
    }

    fun release() {
        released = true
        fullCache.evictAll()
        thumbCache.evictAll()
        detail = null
        thumbWish.clear()
    }

    /** True when the answer belonged to a request of this renderer. */
    fun onTile(id: Int, ok: Boolean): Boolean {
        val j = inflight
        if (j == null || j.id != id) return false
        inflight = null
        if (released) return true
        var stored = false
        if (ok) {
            try {
                val bmp = Bitmap.createBitmap(j.pxW, j.pxH, Bitmap.Config.ARGB_8888)
                client.readBig(bmp)
                when (j.kind) {
                    MAIN -> {
                        fullCache.put(j.part, Full(bmp, j.pxW))
                        if (thumbCache.get(j.part) == null) {
                            val t = SlideGeometry.thumbPixels(aspect, THUMB_LONG_SIDE)
                            thumbCache.put(j.part, Bitmap.createScaledBitmap(bmp, t[0], t[1], true))
                        }
                    }
                    THUMB -> thumbCache.put(j.part, bmp)
                    DETAIL -> if (j.part == focusPart) detail = Detail(j.part, j.region ?: FULL, bmp)
                }
                stored = true
            } catch (_: OutOfMemoryError) {
                fullCache.trimToSize(FULL_BYTES / 3)
                thumbCache.trimToSize(THUMB_BYTES / 3)
            }
        }
        if (!stored) failures[j.part.coerceIn(0, count - 1)]++
        thumbVersion++
        onChange()
        pump()
        return true
    }

    private var exclusiveTask: (() -> Unit)? = null
    private var exclusive = false

    /** Runs [task] as soon as no picture is being painted, and holds all other requests until [endExclusive]. */
    fun runExclusive(task: () -> Unit) {
        exclusiveTask = task
        pump()
    }

    fun endExclusive() {
        exclusive = false
        pump()
    }

    private fun pump() {
        if (released || count == 0 || exclusive || inflight != null) return
        exclusiveTask?.let {
            exclusiveTask = null
            exclusive = true
            it()
            return
        }
        val job = pick() ?: return
        inflight = job
        val region = job.region
        if (region == null) {
            client.render(job.id, -1, job.part, 0, 0, twW, twH, job.pxW, job.pxH)
        } else {
            val x = (region[0] * twW).toInt().coerceIn(0, twW - 1)
            val y = (region[1] * twH).toInt().coerceIn(0, twH - 1)
            val w = ((region[2] - region[0]) * twW).toInt().coerceIn(1, twW - x)
            val h = ((region[3] - region[1]) * twH).toInt().coerceIn(1, twH - y)
            client.render(job.id, -1, job.part, x, y, w, h, job.pxW, job.pxH)
        }
    }

    private fun mainJob(part: Int) = Job(nextId++, MAIN, part, needW, needH, null)

    private fun wantsMain(part: Int): Boolean {
        if (part !in 0 until count || failures[part] >= 2) return false
        val f = fullCache.get(part) ?: return true
        return f.pxW < needW * 0.8f
    }

    private fun pick(): Job? {
        val p = focusPart
        if (wantsMain(p)) return mainJob(p)
        val dw = detailWish
        if (dw != null && dw.part == p && failures[p] < 2) {
            detailWish = null
            return Job(nextId++, DETAIL, p, dw.pxW, dw.pxH, dw.region)
        }
        for (n in intArrayOf(p + 1, p - 1)) if (wantsMain(n) && fullCache.get(n) == null) return mainJob(n)
        val t = SlideGeometry.thumbPixels(aspect, THUMB_LONG_SIDE)
        val it = thumbWish.iterator()
        while (it.hasNext()) {
            val n = it.next()
            if (thumbCache.get(n) != null) {
                it.remove()
            } else if (failures[n] < 2) {
                return Job(nextId++, THUMB, n, t[0], t[1], null)
            }
        }
        for (n in intArrayOf(p + 2, p - 2)) if (wantsMain(n) && fullCache.get(n) == null) return mainJob(n)
        return null
    }

    private companion object {
        const val MAIN = 0
        const val DETAIL = 1
        const val THUMB = 2
        const val THUMB_LONG_SIDE = 400
        const val FULL_BYTES = 40 * 1024 * 1024
        const val THUMB_BYTES = 20 * 1024 * 1024
        val FULL = floatArrayOf(0f, 0f, 1f, 1f)
    }
}
