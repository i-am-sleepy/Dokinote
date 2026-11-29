package app.dokinote.office.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import app.dokinote.office.lok.EngProto
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Own document view: continuous scroll + pinch zoom for text documents (256 px tiles from the engine, LRU bitmap cache,
 * coarser/finer cached tiles drawn as a stand-in while the right ones are being painted), one slide at a time for
 * presentations. All zoom/scroll maths is in "document twips" (1/1440 inch) like LibreOffice.
 */
class DocView(context: Context) : View(context) {
    private var client: EngineClient? = null
    private var info: EngineClient.DocInfo? = null
    private var slides = false

    // text documents
    private var docW = 1f
    private var docH = 1f
    private var baseFit = 1f // px per twip when the page width fills the view
    private var zoom = 1f
    private var offX = 0f
    private var offY = 0f
    private val levels = floatArrayOf(1f, 1.5f, 2f, 3f, 4f)
    private val tileTwips = IntArray(levels.size) { 1 }
    private var levelIdx = 0
    private var fallbackOrder: List<Int> = emptyList()

    private val cache = object : LruCache<Long, Bitmap>(64 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount
    }
    private val inflight = HashMap<Int, Long>()
    private val pending = HashSet<Long>()
    private val freeSlots = ArrayDeque<Int>()
    private var nextId = 1
    private var lastTileMs = 0.0
    private var tilesReceived = 0

    // slides
    private var curSlide = 0
    private var slideW = 1L
    private var slideH = 1L
    private val slideCache = LinkedHashMap<Int, Bitmap>(8, 0.75f, true)
    private var slideBusy = false
    private var slideReqPart = -1
    private var slideReqW = 0
    private var slideReqH = 0

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val gray = Color.rgb(84, 86, 92)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 26f
        setShadowLayer(4f, 0f, 0f, Color.BLACK)
    }
    private val dst = RectF()
    private val src = Rect()
    private val scroller = OverScroller(context)

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                if (!slides) zoomTo(zoom * d.scaleFactor, d.focusX, d.focusY)
                return true
            }
        },
    )

    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                scroller.forceFinished(true)
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (!slides) scrollBy2(dx, dy)
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (slides) {
                    if (abs(vx) > abs(vy) && abs(vx) > 800f) goSlide(if (vx < 0) 1 else -1)
                    return true
                }
                val ds = baseFit * zoom
                val maxX = max(0f, docW * ds - width).toInt()
                val maxY = max(0f, docH * ds - height).toInt()
                scroller.fling(offX.toInt(), offY.toInt(), (-vx).toInt(), (-vy).toInt(), 0, maxX, 0, maxY)
                postInvalidateOnAnimation()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!slides) zoomTo(if (zoom < 1.5f) 2.5f else 1f, e.x, e.y)
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (slides) {
                    if (e.x < width / 3f) goSlide(-1) else if (e.x > width * 2f / 3f) goSlide(1)
                }
                return true
            }
        },
    )

    // ------------------------------------------------------------------ setup

    fun attach(c: EngineClient) {
        client = c
        resetState()
    }

    fun resetState() {
        cache.evictAll()
        slideCache.clear()
        inflight.clear()
        pending.clear()
        freeSlots.clear()
        val c = client
        if (c != null) for (i in 0 until c.nSlots) freeSlots.addLast(i)
        slideBusy = false
        slideReqPart = -1
    }

    fun setDoc(i: EngineClient.DocInfo) {
        info = i
        slides = i.type == EngProto.DOCTYPE_PRESENTATION
        docW = max(1L, i.wTwip).toFloat()
        docH = max(1L, i.hTwip).toFloat()
        slideW = max(1L, i.wTwip)
        slideH = max(1L, i.hTwip)
        curSlide = 0
        zoom = 1f
        offX = 0f
        offY = 0f
        computeGeometry()
        pump()
        invalidate()
    }

    private fun computeGeometry() {
        if (width <= 0) return
        baseFit = width / docW
        for (i in levels.indices) {
            tileTwips[i] = max(1, (256.0 * docW / (width * levels[i])).roundToInt())
        }
        updateLevel()
        clampScroll()
    }

    private fun updateLevel() {
        var idx = levels.size - 1
        for (i in levels.indices) {
            if (levels[i] >= zoom - 0.01f) {
                idx = i
                break
            }
        }
        levelIdx = idx
        fallbackOrder = levels.indices.filter { it != idx }.sortedBy { abs(it - idx) }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (info != null) {
            computeGeometry()
            pump()
        }
    }

    // ------------------------------------------------------------------ scrolling / zoom

    private fun clampScroll() {
        val ds = baseFit * zoom
        offX = offX.coerceIn(0f, max(0f, docW * ds - width))
        offY = offY.coerceIn(0f, max(0f, docH * ds - height))
    }

    private fun scrollBy2(dx: Float, dy: Float) {
        offX += dx
        offY += dy
        clampScroll()
        pump()
        invalidate()
    }

    private fun zoomTo(newZoom: Float, fx: Float, fy: Float) {
        val z = newZoom.coerceIn(1f, 4f)
        if (z == zoom) return
        val dsOld = baseFit * zoom
        val dsNew = baseFit * z
        val docX = (offX + fx) / dsOld
        val docY = (offY + fy) / dsOld
        zoom = z
        offX = docX * dsNew - fx
        offY = docY * dsNew - fy
        clampScroll()
        updateLevel()
        pump()
        invalidate()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            offX = scroller.currX.toFloat()
            offY = scroller.currY.toFloat()
            clampScroll()
            pump()
            postInvalidateOnAnimation()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(e)
        if (!scaleDetector.isInProgress) gestures.onTouchEvent(e)
        return true
    }

    // ------------------------------------------------------------------ engine results

    fun onTile(id: Int, slot: Int, ok: Boolean, ms: Double) {
        lastTileMs = ms
        val c = client ?: return
        if (slot >= 0) {
            val key = inflight.remove(id)
            if (key != null) {
                pending.remove(key)
                if (ok) {
                    val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
                    c.readSlot(slot, bmp)
                    cache.put(key, bmp)
                    tilesReceived++
                }
            }
            freeSlots.addLast(slot)
        } else {
            slideBusy = false
            if (ok && slideReqPart >= 0 && slideReqW > 0 && slideReqH > 0) {
                val bmp = Bitmap.createBitmap(slideReqW, slideReqH, Bitmap.Config.ARGB_8888)
                c.readBig(bmp)
                slideCache[slideReqPart] = bmp
                while (slideCache.size > 6) {
                    val eldest = slideCache.keys.first()
                    slideCache.remove(eldest)
                }
            }
            slideReqPart = -1
        }
        pump()
        invalidate()
    }

    // ------------------------------------------------------------------ requests

    private fun key(lvl: Int, col: Int, row: Int): Long = (lvl.toLong() shl 56) or (col.toLong() shl 28) or row.toLong()

    private fun pump() {
        val c = client ?: return
        if (info == null || width <= 0) return
        if (slides) {
            pumpSlide(c)
            return
        }
        var guard = 0
        while (freeSlots.isNotEmpty() && inflight.size < 6 && guard++ < 8) {
            val k = nextWanted() ?: return
            val slot = freeSlots.removeFirst()
            val id = nextId++
            inflight[id] = k
            pending.add(k)
            val lvl = (k shr 56).toInt()
            val col = ((k shr 28) and 0xFFFFFFFL).toInt()
            val row = (k and 0xFFFFFFFL).toInt()
            val tw = tileTwips[lvl]
            c.render(id, slot, 0, col * tw, row * tw, tw, tw, 256, 256)
        }
    }

    /** Closest tile (to the view centre) among the visible ones plus a one-tile margin that is neither cached nor requested. */
    private fun nextWanted(): Long? {
        val lvl = levelIdx
        val tw = tileTwips[lvl]
        val ds = baseFit * zoom
        val left = offX / ds
        val top = offY / ds
        val right = (offX + width) / ds
        val bottom = (offY + height) / ds
        val maxCol = max(0, ceil(docW / tw).toInt() - 1)
        val maxRow = max(0, ceil(docH / tw).toInt() - 1)
        val c0 = max(0, floor(left / tw).toInt() - 1)
        val c1 = min(maxCol, floor(right / tw).toInt() + 1)
        val r0 = max(0, floor(top / tw).toInt() - 1)
        val r1 = min(maxRow, floor(bottom / tw).toInt() + 1)
        val cx = (left + right) / 2f / tw
        val cy = (top + bottom) / 2f / tw
        var best: Long? = null
        var bestD = Float.MAX_VALUE
        for (r in r0..r1) {
            for (c in c0..c1) {
                val k = key(lvl, c, r)
                if (cache.get(k) != null || pending.contains(k)) continue
                val dx = c + 0.5f - cx
                val dy = r + 0.5f - cy
                val d = dx * dx + dy * dy
                if (d < bestD) {
                    bestD = d
                    best = k
                }
            }
        }
        return best
    }

    private fun pumpSlide(c: EngineClient) {
        if (slideBusy) return
        val n = info?.parts ?: return
        var want = -1
        if (!slideCache.containsKey(curSlide)) want = curSlide
        else if (curSlide + 1 < n && !slideCache.containsKey(curSlide + 1)) want = curSlide + 1
        if (want < 0) return
        var pxW = (width * 1.5f).toInt().coerceIn(480, 1440)
        var pxH = max(1, (pxW.toDouble() * slideH / slideW).roundToInt())
        if (pxW.toLong() * pxH > 2_000_000L) {
            val f = sqrt(2_000_000.0 / (pxW.toDouble() * pxH))
            pxW = max(1, (pxW * f).toInt())
            pxH = max(1, (pxH * f).toInt())
        }
        slideBusy = true
        slideReqPart = want
        slideReqW = pxW
        slideReqH = pxH
        c.render(nextId++, -1, want, 0, 0, slideW.toInt(), slideH.toInt(), pxW, pxH)
    }

    private fun goSlide(delta: Int) {
        val n = info?.parts ?: return
        val next = (curSlide + delta).coerceIn(0, max(0, n - 1))
        if (next == curSlide) return
        curSlide = next
        pump()
        invalidate()
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(if (slides) Color.BLACK else gray)
        if (info == null) return
        if (slides) drawSlide(canvas) else drawPages(canvas)
        val txt = if (slides) {
            "slide ${curSlide + 1} / ${info?.parts}"
        } else {
            "zoom %.1f  tiles %d  last tile %.0f ms".format(zoom, tilesReceived, lastTileMs)
        }
        canvas.drawText(txt, 16f, height - 20f, label)
    }

    private fun drawSlide(canvas: Canvas) {
        val b = slideCache[curSlide]
        if (b == null) {
            canvas.drawText("loading slide...", 16f, height / 2f, label)
            return
        }
        val s = min(width.toFloat() / b.width, height.toFloat() / b.height)
        val w = b.width * s
        val h = b.height * s
        dst.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
        canvas.drawBitmap(b, null, dst, paint)
    }

    private fun drawPages(canvas: Canvas) {
        val lvl = levelIdx
        val tw = tileTwips[lvl]
        val ds = baseFit * zoom
        val left = offX / ds
        val top = offY / ds
        val right = (offX + width) / ds
        val bottom = (offY + height) / ds
        val maxCol = max(0, ceil(docW / tw).toInt() - 1)
        val maxRow = max(0, ceil(docH / tw).toInt() - 1)
        val c0 = max(0, floor(left / tw).toInt())
        val c1 = min(maxCol, floor(right / tw).toInt())
        val r0 = max(0, floor(top / tw).toInt())
        val r1 = min(maxRow, floor(bottom / tw).toInt())
        val size = tw * ds
        for (r in r0..r1) {
            for (c in c0..c1) {
                val dx = c * tw * ds - offX
                val dy = r * tw * ds - offY
                val b = cache.get(key(lvl, c, r))
                if (b != null) {
                    dst.set(dx, dy, dx + size + 0.5f, dy + size + 0.5f)
                    canvas.drawBitmap(b, null, dst, paint)
                } else {
                    drawFallback(canvas, c, r, tw, ds)
                }
            }
        }
    }

    /** Fills a missing tile from cached tiles of other levels (scaled), so scrolling and zooming never show holes of nothing. */
    private fun drawFallback(canvas: Canvas, c: Int, r: Int, tw: Int, ds: Float) {
        val x0 = c.toLong() * tw
        val y0 = r.toLong() * tw
        for (j in fallbackOrder) {
            val tj = tileTwips[j]
            val cj0 = (x0 / tj).toInt()
            val cj1 = ((x0 + tw - 1) / tj).toInt()
            val rj0 = (y0 / tj).toInt()
            val rj1 = ((y0 + tw - 1) / tj).toInt()
            var drew = false
            for (rj in rj0..rj1) {
                for (cj in cj0..cj1) {
                    val b = cache.get(key(j, cj, rj)) ?: continue
                    val sx0 = cj.toLong() * tj
                    val sy0 = rj.toLong() * tj
                    val ix0 = max(x0, sx0)
                    val iy0 = max(y0, sy0)
                    val ix1 = min(x0 + tw, sx0 + tj)
                    val iy1 = min(y0 + tw, sy0 + tj)
                    if (ix1 <= ix0 || iy1 <= iy0) continue
                    val sp = 256f / tj
                    src.set(
                        ((ix0 - sx0) * sp).toInt(), ((iy0 - sy0) * sp).toInt(),
                        ((ix1 - sx0) * sp).toInt(), ((iy1 - sy0) * sp).toInt(),
                    )
                    dst.set(ix0 * ds - offX, iy0 * ds - offY, ix1 * ds - offX + 0.5f, iy1 * ds - offY + 0.5f)
                    canvas.drawBitmap(b, src, dst, paint)
                    drew = true
                }
            }
            if (drew) return
        }
    }
}
