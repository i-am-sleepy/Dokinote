package app.dokinote.office.slides

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max

/**
 * A Morph transition between two slide pictures. The engine only paints whole slides, so objects are cut out of the
 * pictures: for every object that exists on both slides (see [MorphPlanner]) a cut-out from each slide, with the
 * background removed by comparing it with the other slide. The two slides are first "cleaned" of those objects (their
 * places are filled from the other slide), cross-faded, and the cut-outs glide from their old to their new position
 * while changing from one version to the other. Objects without a partner simply fade with the rest.
 */
class MorphScene private constructor(
    private val aClean: Bitmap,
    private val bClean: Bitmap,
    private val items: List<Item>,
    private val w: Int,
    private val h: Int,
) {
    class Item(val ra: Rect, val rb: Rect, val pa: Bitmap, val pb: Bitmap)

    private val tmp = RectF()

    /** [r] is where the slide is drawn; [t] runs from 0 to 1. */
    fun draw(c: Canvas, r: RectF, t: Float, paint: Paint) {
        val e = t * t * (3f - 2f * t)
        val sx = r.width() / w
        val sy = r.height() / h
        c.save()
        c.clipRect(r)
        paint.alpha = 255
        c.drawBitmap(aClean, null, r, paint)
        paint.alpha = (255 * e).toInt()
        c.drawBitmap(bClean, null, r, paint)
        for (item in items) {
            val l = item.ra.left + (item.rb.left - item.ra.left) * e
            val tp = item.ra.top + (item.rb.top - item.ra.top) * e
            val rr = item.ra.right + (item.rb.right - item.ra.right) * e
            val bt = item.ra.bottom + (item.rb.bottom - item.ra.bottom) * e
            tmp.set(r.left + l * sx, r.top + tp * sy, r.left + rr * sx, r.top + bt * sy)
            paint.alpha = (255 * (1f - e)).toInt()
            c.drawBitmap(item.pa, null, tmp, paint)
            paint.alpha = (255 * e).toInt()
            c.drawBitmap(item.pb, null, tmp, paint)
        }
        paint.alpha = 255
        c.restore()
    }

    fun release() {
        aClean.recycle()
        bClean.recycle()
        for (i in items) {
            i.pa.recycle()
            i.pb.recycle()
        }
    }

    companion object {
        /** Null when the pictures cannot be used (different sizes, nothing to cut out, out of memory). */
        fun build(from: Bitmap, to: Bitmap, pairs: List<MorphPair>): MorphScene? {
            if (pairs.isEmpty() || from.width != to.width || from.height != to.height) return null
            val w = from.width
            val h = from.height
            val pad = max(4, w / 160)
            fun rect(s: ShapeBox) = Rect(
                (s.x * w - pad).toInt().coerceIn(0, w - 1), (s.y * h - pad).toInt().coerceIn(0, h - 1),
                ((s.x + s.w) * w + pad).toInt().coerceIn(1, w), ((s.y + s.h) * h + pad).toInt().coerceIn(1, h),
            )
            // Objects that are too small or too big to cut out stay in the cross-fade.
            val usable = pairs.filter {
                val a = rect(it.a)
                val b = rect(it.b)
                a.width() >= 4 && a.height() >= 4 && b.width() >= 4 && b.height() >= 4 &&
                    a.width().toLong() * a.height() < w.toLong() * h * 0.6 &&
                    b.width().toLong() * b.height() < w.toLong() * h * 0.6
            }
            if (usable.isEmpty()) return null
            return try {
                val ra = usable.map { rect(it.a) }
                val rb = usable.map { rect(it.b) }
                val aClean = from.copy(Bitmap.Config.ARGB_8888, true) ?: return null
                val bClean = to.copy(Bitmap.Config.ARGB_8888, true) ?: return null
                val ca = Canvas(aClean)
                val cb = Canvas(bClean)
                for (k in usable.indices) {
                    // Where an object was, show the other slide, except where an object of that slide now is.
                    ca.save()
                    ca.clipRect(ra[k])
                    for (q in rb) ca.clipOutRect(q)
                    ca.drawBitmap(to, 0f, 0f, null)
                    ca.restore()
                    cb.save()
                    cb.clipRect(rb[k])
                    for (q in ra) cb.clipOutRect(q)
                    cb.drawBitmap(from, 0f, 0f, null)
                    cb.restore()
                }
                val items = usable.indices.map { k ->
                    Item(ra[k], rb[k], cutOut(from, aClean, ra[k]), cutOut(to, bClean, rb[k]))
                }
                MorphScene(aClean, bClean, items, w, h)
            } catch (_: Throwable) {
                null
            }
        }

        /** The part of [src] inside [r] that differs from [ref] (the cleaned picture); the rest becomes transparent. */
        private fun cutOut(src: Bitmap, ref: Bitmap, r: Rect): Bitmap {
            val w = r.width()
            val h = r.height()
            val a = IntArray(w * h)
            val b = IntArray(w * h)
            src.getPixels(a, 0, w, r.left, r.top, w, h)
            ref.getPixels(b, 0, w, r.left, r.top, w, h)
            for (i in a.indices) {
                val p = a[i]
                val q = b[i]
                val dr = abs(((p shr 16) and 255) - ((q shr 16) and 255))
                val dg = abs(((p shr 8) and 255) - ((q shr 8) and 255))
                val db = abs((p and 255) - (q and 255))
                val d = max(dr, max(dg, db))
                val alpha = ((d - 6) * 255 / 40).coerceIn(0, 255)
                a[i] = (alpha shl 24) or (p and 0xFFFFFF)
            }
            return Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888)
        }
    }
}
