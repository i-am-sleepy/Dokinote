package app.dokinote.office.slides

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import app.dokinote.office.slides.anim.Colors
import app.dokinote.office.slides.anim.FilterState
import app.dokinote.office.slides.anim.Props
import app.dokinote.office.slides.anim.wipeRegion
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * The colours of an animated object's picture, for animations that change them: the fill and the text colour, found in
 * the picture, and masks (which pixels are fill / text) made when first needed. The engine has no picture of the object
 * with the new colour, so the colour is laid over the pixels that have the old one.
 */
class LayerColors(
    /** The shape has a fill (most of its rectangle is one colour). */
    val hasFill: Boolean,
    val fill: Int,
    val text: Int,
    private val width: Int,
    private val height: Int,
    private val pixels: IntArray?,
) {
    private var fillMask: Bitmap? = null
    private var textMask: Bitmap? = null
    private var kept: IntArray? = pixels

    fun fillMask(): Bitmap? = fillMask ?: mask(fill, 60.0)?.also { fillMask = it }

    fun textMask(): Bitmap? = textMask ?: mask(text, 90.0)?.also { textMask = it }

    private fun mask(color: Int, tolerance: Double): Bitmap? {
        val px = kept ?: return null
        val bytes = ByteArray(width * height)
        for (i in px.indices) {
            val c = px[i]
            val a = c ushr 24
            if (a == 0) continue
            val d = Colors.distance(c, color)
            val w = (1.0 - d / tolerance).coerceIn(0.0, 1.0)
            bytes[i] = (w * a).toInt().toByte()
        }
        return try {
            Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8).also { it.copyPixelsFromBuffer(ByteBuffer.wrap(bytes)) }
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    fun recycle() {
        fillMask?.recycle()
        textMask?.recycle()
        fillMask = null
        textMask = null
        kept = null
    }

    companion object {
        /** [fontColor] is the text colour the engine reported, when it did. */
        fun of(bmp: Bitmap, fontColor: Int?): LayerColors {
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            val count = IntArray(4096)
            val sr = LongArray(4096)
            val sg = LongArray(4096)
            val sb = LongArray(4096)
            for (c in px) {
                if (c ushr 24 < 250) continue
                val bin = (((c shr 20) and 0xF) shl 8) or (((c shr 12) and 0xF) shl 4) or ((c shr 4) and 0xF)
                count[bin]++
                sr[bin] += ((c shr 16) and 0xFF).toLong()
                sg[bin] += ((c shr 8) and 0xFF).toLong()
                sb[bin] += (c and 0xFF).toLong()
            }
            fun colorOf(bin: Int) = if (count[bin] == 0) 0xFF000000.toInt() else Colors.argb(
                (sr[bin] / count[bin]).toInt(), (sg[bin] / count[bin]).toInt(), (sb[bin] / count[bin]).toInt(),
            )
            var top = 0
            for (i in count.indices) if (count[i] > count[top]) top = i
            val hasFill = count[top] >= 0.3 * w * h
            val fill = colorOf(top)
            var text = fontColor
            if (text == null) {
                // The commonest colour that is not the fill.
                var best = -1
                for (i in count.indices) {
                    if (count[i] < 12 || (best >= 0 && count[i] <= count[best])) continue
                    if (hasFill && Colors.distance(colorOf(i), fill) < 100.0) continue
                    best = i
                }
                text = if (best >= 0) colorOf(best) else fill
            }
            return LayerColors(hasFill, fill, text, w, h, px)
        }
    }
}

/** Draws animated objects: whole, or word by word / letter by letter, with fades, wipes and shapes, colours and bold. */
class LayerPainter {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val tint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG)
    private val whole = RectF()
    private val part = RectF()
    private val src = Rect()
    private val maskPath = Path()

    private val sink = object : MaskSink {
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

    /** Draws [layer] in state [p] on [canvas]; [r] is where the slide is drawn. */
    fun draw(canvas: Canvas, r: RectF, layer: AnimLayer, p: Props) {
        val b = layer.box
        val d = layer.drawBox
        val cx = (p.cx ?: b.cx) + p.dx
        val cy = (p.cy ?: b.cy) + p.dy
        val sx = (((p.w ?: b.w) / max(b.w, 1e-6)) * p.sx).toFloat()
        val sy = (((p.h ?: b.h) / max(b.h, 1e-6)) * p.sy).toFloat()
        val w = r.width()
        val h = r.height()
        val pcx = r.left + (cx * w).toFloat()
        val pcy = r.top + (cy * h).toFloat()
        val left = pcx + ((d.x - b.cx) * w).toFloat() * sx
        val top = pcy + ((d.y - b.cy) * h).toFloat() * sy
        whole.set(left, top, left + (d.w * w).toFloat() * sx, top + (d.h * h).toFloat() * sy)
        val pieces = if (p.hasPieces) layer.pieces else null
        if (p.visible == false && pieces == null) return

        canvas.save()
        if (p.rot != 0.0) canvas.rotate(p.rot.toFloat(), pcx, pcy)
        var alpha = p.opacity ?: 1.0
        alpha *= applyFilter(canvas, whole, p.filter)
        if (pieces == null) {
            drawPart(canvas, layer, null, whole, p, p, alpha)
        } else {
            val byLetter = p.byLetter
            val rects = if (byLetter) pieces.letters else pieces.words
            val bw = layer.bitmap.width.toFloat()
            val bh = layer.bitmap.height.toFloat()
            for (k in rects.indices) {
                val pp = p.pieceState(byLetter, k, pieces.wordOfLetter)
                val visible = pp?.visible ?: p.visible ?: true
                if (!visible) continue
                val pr = rects[k]
                src.set(pr.l, pr.t, pr.r, pr.b)
                part.set(
                    whole.left + pr.l / bw * whole.width(), whole.top + pr.t / bh * whole.height(),
                    whole.left + pr.r / bw * whole.width(), whole.top + pr.b / bh * whole.height(),
                )
                canvas.save()
                var a = alpha * (pp?.opacity ?: 1.0)
                if (pp != null) {
                    val pcx2 = part.centerX()
                    val pcy2 = part.centerY()
                    if (pp.dx != 0.0 || pp.dy != 0.0) canvas.translate((pp.dx * w).toFloat(), (pp.dy * h).toFloat())
                    if (pp.sx != 1.0 || pp.sy != 1.0) canvas.scale(pp.sx.toFloat(), pp.sy.toFloat(), pcx2, pcy2)
                    if (pp.rot != 0.0) canvas.rotate(pp.rot.toFloat(), pcx2, pcy2)
                    a *= applyFilter(canvas, part, pp.filter)
                }
                drawPart(canvas, layer, src, part, pp ?: p, p, a)
                canvas.restore()
            }
        }
        canvas.restore()
        paint.alpha = 255
    }

    /**
     * One picture or one piece of it. [s] decides colours and bold of this part, [whole] those of the object as a
     * fallback; [src] null = the whole picture.
     */
    private fun drawPart(canvas: Canvas, layer: AnimLayer, src: Rect?, dst: RectF, s: Props, whole: Props, alpha: Double) {
        val a255 = (255 * alpha).toInt().coerceIn(0, 255)
        val fillChange = s.fillColor ?: whole.fillColor
        val textChange = s.charColor ?: whole.charColor
        val bold = s.bold || whole.bold
        var colors: LayerColors? = null
        if (fillChange != null || textChange != null) {
            colors = layer.colors ?: LayerColors.of(layer.bitmap, layer.fontColor).also { layer.colors = it }
        }
        // A shape without a fill gets one: the new colour fades in behind the picture.
        if (fillChange != null && colors != null && !colors.hasFill && src == null) {
            val progress = fillChange.progress.coerceIn(0.0, 1.0)
            val target = fillChange.atProgress(1.0).resolve(0xFFFFFFFF.toInt())
            solid.color = target
            solid.alpha = (a255 * progress).toInt().coerceIn(0, 255)
            drawBox(canvas, layer, dst, solid)
        }
        paint.alpha = a255
        if (bold) {
            val o = max(0.6f, dst.width() / max(1, layer.bitmap.width) * 0.8f)
            canvas.save()
            canvas.translate(-o, 0f)
            canvas.drawBitmap(layer.bitmap, src, dst, paint)
            canvas.restore()
            canvas.save()
            canvas.translate(o, 0f)
            canvas.drawBitmap(layer.bitmap, src, dst, paint)
            canvas.restore()
        }
        canvas.drawBitmap(layer.bitmap, src, dst, paint)
        if (colors != null) {
            if (fillChange != null && colors.hasFill) tintWith(canvas, colors.fillMask(), src, dst, fillChange.resolve(colors.fill), a255)
            if (textChange != null) tintWith(canvas, colors.textMask(), src, dst, textChange.resolve(colors.text), a255)
        }
    }

    private fun tintWith(canvas: Canvas, mask: Bitmap?, src: Rect?, dst: RectF, color: Int, alpha: Int) {
        mask ?: return
        tint.color = color or 0xFF000000.toInt()
        tint.alpha = alpha
        canvas.drawBitmap(mask, src, dst, tint)
    }

    /** The object's own rectangle inside its (slightly larger) picture. */
    private fun drawBox(canvas: Canvas, layer: AnimLayer, dst: RectF, p: Paint) {
        val b = layer.box
        val d = layer.drawBox
        val l = dst.left + ((b.x - d.x) / max(d.w, 1e-6)).toFloat() * dst.width()
        val t = dst.top + ((b.y - d.y) / max(d.h, 1e-6)).toFloat() * dst.height()
        val rr = l + (b.w / max(d.w, 1e-6)).toFloat() * dst.width()
        val bb = t + (b.h / max(d.h, 1e-6)).toFloat() * dst.height()
        canvas.drawRect(l, t, rr, bb, p)
    }

    /**
     * Applies an entrance / exit effect to the canvas: wipes and shapes clip it to the part that shows. Returns the
     * factor for the opacity, which is how a fade (and an effect we do not draw exactly) is done.
     */
    private fun applyFilter(canvas: Canvas, rect: RectF, f: FilterState?): Double {
        f ?: return 1.0
        f.wipeRegion()?.let {
            canvas.clipRect(
                rect.left + (it[0] * rect.width()).toFloat(), rect.top + (it[1] * rect.height()).toFloat(),
                rect.left + (it[2] * rect.width()).toFloat(), rect.top + (it[3] * rect.height()).toFloat(),
            )
            return 1.0
        }
        maskPath.rewind()
        sink.left = rect.left
        sink.top = rect.top
        sink.w = rect.width()
        sink.h = rect.height()
        return when (FilterMasks.build(f, rect.width() / max(1f, rect.height()), sink)) {
            FilterMasks.Kind.MASK -> {
                maskPath.fillType = Path.FillType.WINDING
                canvas.clipPath(maskPath)
                1.0
            }
            FilterMasks.Kind.INVERSE -> {
                maskPath.fillType = Path.FillType.INVERSE_WINDING
                canvas.clipPath(maskPath)
                1.0
            }
            FilterMasks.Kind.NONE -> if (f.out) 1.0 - f.progress else f.progress
        }
    }
}
