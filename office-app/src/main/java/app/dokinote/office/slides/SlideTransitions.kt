package app.dokinote.office.slides

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * Draws one moment of a slide-show transition between two slide pictures. Fade, push, wipe, cover, pull, split and zoom
 * are drawn here; the shapes (blinds, checker, circle, wheel, dissolve ...) and the 3-D scenes (flip, doors, cube ...)
 * come from [TransitionMasks] / [TransitionScenes]; whatever is still unknown is drawn as a fade.
 */
object SlideTransitions {
    private val clipPath = Path()
    private val tmp = RectF()
    private val maskPath = Path()
    private val matrix = Matrix()
    private val srcPts = FloatArray(8)
    private val dstPts = FloatArray(8)
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Collects a mask's shapes into [maskPath], mapped onto the slide area. All shapes run clockwise so overlaps merge. */
    private class PathSink : MaskSink {
        var left = 0f
        var top = 0f
        var w = 1f
        var h = 1f

        override fun rect(l: Float, t: Float, r: Float, b: Float) {
            maskPath.addRect(left + l * w, top + t * h, left + r * w, top + b * h, Path.Direction.CW)
        }

        override fun polygon(xy: FloatArray, n: Int) {
            if (n < 3) return
            var area = 0f
            for (i in 0 until n) {
                val j = (i + 1) % n
                area += xy[2 * i] * xy[2 * j + 1] - xy[2 * j] * xy[2 * i + 1]
            }
            // Positive area = clockwise on a screen whose y runs down.
            val forward = area >= 0f
            for (s in 0 until n) {
                val i = if (forward) s else n - 1 - s
                val x = left + xy[2 * i] * w
                val y = top + xy[2 * i + 1] * h
                if (s == 0) maskPath.moveTo(x, y) else maskPath.lineTo(x, y)
            }
            maskPath.close()
        }
    }

    private val sink = PathSink()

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
            SlideTransition.Kind.EFFECT -> effect(c, tr, r, from, to, k, paint)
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

    private fun effect(c: Canvas, tr: SlideTransition, r: RectF, from: Bitmap?, to: Bitmap?, k: Float, paint: Paint) {
        val w = r.width()
        val h = r.height()
        val aspect = if (h > 0f) w / h else 1.78f
        val faces = TransitionScenes.build(tr.name, tr.horizontal, tr.dx, tr.dy, tr.outwards, k, aspect)
        if (faces != null) {
            scene(c, faces, r, from, to, paint)
            return
        }
        bitmap(c, from, r, 0f, 0f, paint)
        maskPath.rewind()
        sink.left = r.left
        sink.top = r.top
        sink.w = w
        sink.h = h
        if (!TransitionMasks.reveal(tr.name, tr.horizontal, tr.dx, tr.dy, tr.spokes, k, aspect, sink)) {
            paint.alpha = (255 * k).toInt()
            bitmap(c, to, r, 0f, 0f, paint)
            paint.alpha = 255
            return
        }
        c.save()
        c.clipPath(maskPath)
        bitmap(c, to, r, 0f, 0f, paint)
        c.restore()
    }

    /** Draws flat pieces of the two slides, each warped onto the quadrilateral the 3-D scene gives it. */
    private fun scene(c: Canvas, faces: List<Face>, r: RectF, from: Bitmap?, to: Bitmap?, paint: Paint) {
        val w = r.width()
        val h = r.height()
        val oldFilter = paint.isFilterBitmap
        val oldAa = paint.isAntiAlias
        paint.isFilterBitmap = true
        paint.isAntiAlias = true
        for (f in faces) {
            for (i in 0 until 4) {
                dstPts[2 * i] = r.left + f.quad[2 * i] * w
                dstPts[2 * i + 1] = r.top + f.quad[2 * i + 1] * h
            }
            if (f.slide >= 2) {
                solid.color = if (f.slide == 2) Color.WHITE else Color.BLACK
                solid.alpha = (255 * f.alpha).toInt()
                fillQuad(c, solid)
                continue
            }
            val bmp = (if (f.slide == 0) from else to) ?: continue
            val bw = bmp.width.toFloat()
            val bh = bmp.height.toFloat()
            srcPts[0] = f.sl * bw; srcPts[1] = f.st * bh
            srcPts[2] = f.sr * bw; srcPts[3] = f.st * bh
            srcPts[4] = f.sr * bw; srcPts[5] = f.sb * bh
            srcPts[6] = f.sl * bw; srcPts[7] = f.sb * bh
            if (!matrix.setPolyToPoly(srcPts, 0, dstPts, 0, 4)) continue
            paint.alpha = (255 * f.alpha).toInt()
            c.save()
            c.concat(matrix)
            c.drawBitmap(bmp, 0f, 0f, paint)
            c.restore()
            if (f.shade < 0.99f) {
                solid.color = Color.BLACK
                solid.alpha = (255 * (1f - f.shade) * f.alpha).toInt()
                fillQuad(c, solid)
            }
        }
        paint.alpha = 255
        paint.isFilterBitmap = oldFilter
        paint.isAntiAlias = oldAa
    }

    private fun fillQuad(c: Canvas, p: Paint) {
        clipPath.rewind()
        clipPath.moveTo(dstPts[0], dstPts[1])
        clipPath.lineTo(dstPts[2], dstPts[3])
        clipPath.lineTo(dstPts[4], dstPts[5])
        clipPath.lineTo(dstPts[6], dstPts[7])
        clipPath.close()
        c.drawPath(clipPath, p)
    }

    private fun bitmap(c: Canvas, b: Bitmap?, r: RectF, dx: Float, dy: Float, paint: Paint) {
        if (b == null) return
        tmp.set(r.left + dx, r.top + dy, r.right + dx, r.bottom + dy)
        c.drawBitmap(b, null, tmp, paint)
    }
}
