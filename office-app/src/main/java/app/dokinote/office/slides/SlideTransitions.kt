package app.dokinote.office.slides

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/** Draws one moment of a slide-show transition between two slide pictures. The effects PowerPoint calls fade, push, wipe, cover, pull, split and zoom are drawn as such; the rest are drawn as a fade. */
object SlideTransitions {
    private val clipPath = Path()
    private val tmp = RectF()

    /**
     * [r] is where the slide is drawn, [t] runs from 0 (only [from] visible) to 1 (only [to]). A missing picture is
     * drawn as nothing (black), so a transition can still run while a picture is late.
     */
    fun draw(c: Canvas, tr: SlideTransition, r: RectF, from: Bitmap?, to: Bitmap?, t: Float, paint: Paint) {
        val w = r.width()
        val h = r.height()
        val k = t.coerceIn(0f, 1f)
        c.save()
        c.clipRect(r)
        when (tr.kind) {
            SlideTransition.Kind.CUT -> bitmap(c, to, r, 0f, 0f, paint)
            // MORPH is normally drawn by MorphScene; if it ever arrives here it is shown as a fade.
            SlideTransition.Kind.FADE, SlideTransition.Kind.MORPH -> {
                bitmap(c, from, r, 0f, 0f, paint)
                paint.alpha = (255 * k).toInt()
                bitmap(c, to, r, 0f, 0f, paint)
                paint.alpha = 255
            }
            SlideTransition.Kind.PUSH -> {
                bitmap(c, from, r, tr.dx * k * w, tr.dy * k * h, paint)
                bitmap(c, to, r, tr.dx * (k - 1f) * w, tr.dy * (k - 1f) * h, paint)
            }
            SlideTransition.Kind.COVER -> {
                bitmap(c, from, r, 0f, 0f, paint)
                bitmap(c, to, r, tr.dx * (k - 1f) * w, tr.dy * (k - 1f) * h, paint)
            }
            SlideTransition.Kind.PULL -> {
                bitmap(c, to, r, 0f, 0f, paint)
                bitmap(c, from, r, tr.dx * k * w, tr.dy * k * h, paint)
            }
            SlideTransition.Kind.WIPE -> {
                bitmap(c, from, r, 0f, 0f, paint)
                // The edge of the new slide travels in the direction of the transition, starting at the opposite side.
                val left = if (tr.dx < 0) r.right - w * k else r.left
                val right = if (tr.dx > 0) r.left + w * k else r.right
                val top = if (tr.dy < 0) r.bottom - h * k else r.top
                val bottom = if (tr.dy > 0) r.top + h * k else r.bottom
                c.save()
                c.clipRect(left, top, right, bottom)
                bitmap(c, to, r, 0f, 0f, paint)
                c.restore()
            }
            SlideTransition.Kind.SPLIT -> {
                bitmap(c, from, r, 0f, 0f, paint)
                clipPath.reset()
                if (tr.horizontal) {
                    if (tr.outwards) {
                        val half = h * k / 2f
                        clipPath.addRect(r.left, r.centerY() - half, r.right, r.centerY() + half, Path.Direction.CW)
                    } else {
                        val band = h * k / 2f
                        clipPath.addRect(r.left, r.top, r.right, r.top + band, Path.Direction.CW)
                        clipPath.addRect(r.left, r.bottom - band, r.right, r.bottom, Path.Direction.CW)
                    }
                } else {
                    if (tr.outwards) {
                        val half = w * k / 2f
                        clipPath.addRect(r.centerX() - half, r.top, r.centerX() + half, r.bottom, Path.Direction.CW)
                    } else {
                        val band = w * k / 2f
                        clipPath.addRect(r.left, r.top, r.left + band, r.bottom, Path.Direction.CW)
                        clipPath.addRect(r.right - band, r.top, r.right, r.bottom, Path.Direction.CW)
                    }
                }
                c.save()
                c.clipPath(clipPath)
                bitmap(c, to, r, 0f, 0f, paint)
                c.restore()
            }
            SlideTransition.Kind.ZOOM -> {
                if (tr.outwards) {
                    // The old slide shrinks away and uncovers the new one.
                    bitmap(c, to, r, 0f, 0f, paint)
                    val s = 1f - k
                    c.save()
                    c.scale(s, s, r.centerX(), r.centerY())
                    paint.alpha = (255 * (1f - k * 0.6f)).toInt()
                    bitmap(c, from, r, 0f, 0f, paint)
                    paint.alpha = 255
                    c.restore()
                } else {
                    // The new slide grows out of the centre over the old one.
                    bitmap(c, from, r, 0f, 0f, paint)
                    c.save()
                    c.scale(k, k, r.centerX(), r.centerY())
                    paint.alpha = (255 * (0.4f + 0.6f * k)).toInt()
                    bitmap(c, to, r, 0f, 0f, paint)
                    paint.alpha = 255
                    c.restore()
                }
            }
        }
        c.restore()
    }

    private fun bitmap(c: Canvas, b: Bitmap?, r: RectF, dx: Float, dy: Float, paint: Paint) {
        if (b == null) return
        tmp.set(r.left + dx, r.top + dy, r.right + dx, r.bottom + dy)
        c.drawBitmap(b, null, tmp, paint)
    }
}
