package app.dokinote.office.slides

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Geometry of the slide view: where the slide is drawn for a zoom and pan, which part of it is on screen, and how
 * many pixels to ask the engine for. Plain floats and arrays, no Android classes, so it is tested on a desktop.
 * Rectangles are [left, top, width, height].
 */
object SlideGeometry {
    const val MIN_ZOOM = 1f
    const val MAX_ZOOM = 6f

    /** Largest rectangle of the given aspect ratio (width / height) that fits the view, centred. */
    fun fit(viewW: Float, viewH: Float, aspect: Float): FloatArray {
        var w = viewW
        var h = w / aspect
        if (h > viewH) {
            h = viewH
            w = h * aspect
        }
        return floatArrayOf((viewW - w) / 2f, (viewH - h) / 2f, w, h)
    }

    /** The slide's rectangle on screen. The pan (tx, ty) moves the slide's centre away from the view's centre. */
    fun display(viewW: Float, viewH: Float, fit: FloatArray, zoom: Float, tx: Float, ty: Float): FloatArray {
        val w = fit[2] * zoom
        val h = fit[3] * zoom
        return floatArrayOf(viewW / 2f + tx - w / 2f, viewH / 2f + ty - h / 2f, w, h)
    }

    /** Keeps the zoomed slide covering the view; a slide smaller than the view stays centred. */
    fun clampPan(viewW: Float, viewH: Float, fit: FloatArray, zoom: Float, tx: Float, ty: Float): FloatArray {
        val mx = max(0f, (fit[2] * zoom - viewW) / 2f)
        val my = max(0f, (fit[3] * zoom - viewH) / 2f)
        return floatArrayOf(tx.coerceIn(-mx, mx), ty.coerceIn(-my, my))
    }

    /** New pan so that the slide point under (fx, fy) stays under it while zooming from [oldZoom] to [newZoom]. */
    fun zoomAbout(
        oldZoom: Float, newZoom: Float, fx: Float, fy: Float, viewW: Float, viewH: Float, tx: Float, ty: Float,
    ): FloatArray {
        val r = newZoom / oldZoom
        val cx = viewW / 2f
        val cy = viewH / 2f
        return floatArrayOf(fx - (fx - (cx + tx)) * r - cx, fy - (fy - (cy + ty)) * r - cy)
    }

    /** The part of the slide that is on screen, as fractions [u0, v0, u1, v1] of the slide (0..1). */
    fun visibleRegion(viewW: Float, viewH: Float, disp: FloatArray): FloatArray {
        val u0 = ((0f - disp[0]) / disp[2]).coerceIn(0f, 1f)
        val v0 = ((0f - disp[1]) / disp[3]).coerceIn(0f, 1f)
        val u1 = ((viewW - disp[0]) / disp[2]).coerceIn(0f, 1f)
        val v1 = ((viewH - disp[1]) / disp[3]).coerceIn(0f, 1f)
        return floatArrayOf(u0, v0, u1, v1)
    }

    /** Grows a region by [fraction] of its own size on every side, staying inside the slide. */
    fun expand(r: FloatArray, fraction: Float): FloatArray {
        val dw = (r[2] - r[0]) * fraction
        val dh = (r[3] - r[1]) * fraction
        return floatArrayOf(
            (r[0] - dw).coerceAtLeast(0f), (r[1] - dh).coerceAtLeast(0f),
            (r[2] + dw).coerceAtMost(1f), (r[3] + dh).coerceAtMost(1f),
        )
    }

    /** Pixel size [width, height] of a whole-slide picture for a slide shown [fitW] px wide, capped at [maxPixels]. */
    fun mainPixels(fitW: Float, aspect: Float, oversample: Float, maxPixels: Int, minW: Int = 640): IntArray {
        val w = max(minW.toFloat(), fitW * oversample)
        return capped(w, w / aspect, maxPixels)
    }

    /** Rounds down (never up) when a size has to be reduced to fit [maxPixels], so the budget is never exceeded. */
    private fun capped(w: Float, h: Float, maxPixels: Int): IntArray {
        if (w * h <= maxPixels) return intArrayOf(max(1, w.roundToInt()), max(1, h.roundToInt()))
        val f = sqrt(maxPixels / (w * h))
        var iw = max(1, (w * f).toInt())
        var ih = max(1, (h * f).toInt())
        while (iw.toLong() * ih > maxPixels && iw > 1) iw--
        return intArrayOf(iw, ih)
    }

    /** Pixel size [width, height] for a picture of a region that covers [screenW] x [screenH] px on screen. */
    fun regionPixels(screenW: Float, screenH: Float, oversample: Float, maxPixels: Int): IntArray {
        return capped(max(1f, screenW * oversample), max(1f, screenH * oversample), maxPixels)
    }

    /** Size of a thumbnail whose longer side is [longSide] px. */
    fun thumbPixels(aspect: Float, longSide: Int): IntArray {
        return if (aspect >= 1f) intArrayOf(longSide, max(1, (longSide / aspect).roundToInt()))
        else intArrayOf(max(1, (longSide * aspect).roundToInt()), longSide)
    }

    /** Next slide to show when stepping from [from] by [step] (+1 / -1), skipping hidden slides if [skipHidden]. */
    fun step(from: Int, step: Int, count: Int, hidden: (Int) -> Boolean, skipHidden: Boolean): Int {
        var i = from + step
        while (i in 0 until count) {
            if (!skipHidden || !hidden(i)) return i
            i += step
        }
        return from
    }

    fun clampZoom(z: Float): Float = min(MAX_ZOOM, max(MIN_ZOOM, z))
}
