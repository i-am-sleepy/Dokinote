package app.dokinote.office.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.text.InputType
import android.util.LruCache
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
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
 *
 * Editing (text documents, switched on with [setEditMode]): a tap places the caret, the soft keyboard types into the
 * engine, the caret and selection are drawn from the engine's callbacks. After an edit every cached tile becomes
 * "stale" (older epoch): stale tiles keep being drawn until the freshly painted ones arrive.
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
    private val inflightEpoch = HashMap<Int, Int>()
    private val tileEpoch = HashMap<Long, Int>()
    private val pending = HashSet<Long>()
    private val freeSlots = ArrayDeque<Int>()
    private var nextId = 1
    private var editEpoch = 0
    private var lastTileMs = 0.0
    private var tilesReceived = 0

    // View mode: the engine keeps laying out after the first paint (text boxes, later pages) and announces it with
    // INVALIDATE_TILES. Those messages are coalesced into one refresh per 400 ms and capped per opened document, so a
    // document that keeps invalidating cannot repaint forever.
    private var viewRefreshPending = false
    private var viewRefreshCount = 0
    private val maxViewRefreshes = 60
    private val viewRefresh = Runnable {
        viewRefreshPending = false
        editEpoch++
        pump()
        invalidate()
    }

    // editing
    var editMode = false
        private set
    private var caret: RectF? = null
    private var caretOn = true
    private var selection: List<RectF> = emptyList()
    private var lastEditAt = 0L
    private var lastTapAt = 0L
    var bottomInset = 20f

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
    private val caretPaint = Paint().apply { color = Color.rgb(20, 60, 200) }
    private val selPaint = Paint().apply { color = Color.argb(90, 40, 110, 255) }
    private val dst = RectF()
    private val src = Rect()
    private val scroller = OverScroller(context)
    private val rectRe = Regex("(-?\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(-?\\d+)")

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
                if (!slides && !editMode) zoomTo(if (zoom < 1.5f) 2.5f else 1f, e.x, e.y)
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (slides) {
                    if (e.x < width / 3f) goSlide(-1) else if (e.x > width * 2f / 3f) goSlide(1)
                } else if (editMode) {
                    tapAt(e.x, e.y, false)
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (!slides && editMode) tapAt(e.x, e.y, true)
            }
        },
    )

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    // ------------------------------------------------------------------ setup

    fun attach(c: EngineClient) {
        client = c
        resetState()
    }

    fun resetState() {
        cache.evictAll()
        slideCache.clear()
        inflight.clear()
        inflightEpoch.clear()
        tileEpoch.clear()
        pending.clear()
        freeSlots.clear()
        val c = client
        if (c != null) for (i in 0 until c.nSlots) freeSlots.addLast(i)
        slideBusy = false
        slideReqPart = -1
        caret = null
        selection = emptyList()
        editEpoch = 0
        removeCallbacks(viewRefresh)
        viewRefreshPending = false
        viewRefreshCount = 0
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
        client?.zoom(tileTwips[levelIdx])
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
        val changed = idx != levelIdx
        levelIdx = idx
        fallbackOrder = levels.indices.filter { it != idx }.sortedBy { abs(it - idx) }
        if (changed && info != null) client?.zoom(tileTwips[idx])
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

    // ------------------------------------------------------------------ editing

    fun setEditMode(on: Boolean) {
        if (slides) return
        editMode = on
        if (!on) {
            selection = emptyList()
            hideKeyboard()
        } else {
            imm().restartInput(this)
        }
        invalidate()
    }

    private fun imm(): InputMethodManager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private fun showKeyboard() {
        requestFocus()
        imm().showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        imm().hideSoftInputFromWindow(windowToken, 0)
    }

    private fun tapAt(px: Float, py: Float, word: Boolean) {
        val ds = baseFit * zoom
        val x = ((offX + px) / ds).toInt()
        val y = ((offY + py) / ds).toInt()
        lastTapAt = SystemClock.uptimeMillis()
        val c = client ?: return
        c.mouse(0, x, y, 1)
        c.mouse(1, x, y, 1)
        if (word) {
            c.mouse(0, x, y, 2)
            c.mouse(1, x, y, 2)
        }
        showKeyboard()
    }

    fun uno(cmd: String) {
        lastEditAt = SystemClock.uptimeMillis()
        client?.uno(cmd)
        scheduleRefresh()
    }

    private val refreshRunnable = Runnable {
        editEpoch++
        pump()
        invalidate()
    }

    /** Whatever the engine did after the last edit command, repaint once it has had time to settle (some commands send no notification). */
    private fun scheduleRefresh() {
        removeCallbacks(refreshRunnable)
        postDelayed(refreshRunnable, 250)
    }

    private fun typed(s: String) {
        lastEditAt = SystemClock.uptimeMillis()
        client?.text(s)
        scheduleRefresh()
    }

    private fun special(code: Int) {
        lastEditAt = SystemClock.uptimeMillis()
        client?.key(code)
        scheduleRefresh()
    }

    private fun handleKey(keyCode: Int): Boolean {
        val k = when (keyCode) {
            KeyEvent.KEYCODE_DEL -> EngProto.KEY_BACKSPACE
            KeyEvent.KEYCODE_FORWARD_DEL -> EngProto.KEY_DELETE
            KeyEvent.KEYCODE_ENTER -> EngProto.KEY_RETURN
            KeyEvent.KEYCODE_TAB -> EngProto.KEY_TAB
            KeyEvent.KEYCODE_DPAD_LEFT -> EngProto.KEY_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> EngProto.KEY_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> EngProto.KEY_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> EngProto.KEY_DOWN
            KeyEvent.KEYCODE_MOVE_HOME -> EngProto.KEY_HOME
            KeyEvent.KEYCODE_MOVE_END -> EngProto.KEY_END
            KeyEvent.KEYCODE_PAGE_UP -> EngProto.KEY_PAGEUP
            KeyEvent.KEYCODE_PAGE_DOWN -> EngProto.KEY_PAGEDOWN
            else -> return false
        }
        special(k)
        return true
    }

    override fun onCheckIsTextEditor(): Boolean = editMode

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (!editMode) return null
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        return EditConnection(this)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (editMode && handleKey(keyCode)) return true
        return super.onKeyDown(keyCode, event)
    }

    /** Turns what the soft keyboard does into key input for the engine (composing text is typed and replaced in place). */
    private inner class EditConnection(v: View) : BaseInputConnection(v, false) {
        private var composing = 0

        private fun dropComposing() {
            repeat(composing) { special(EngProto.KEY_BACKSPACE) }
            composing = 0
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            dropComposing()
            val s = text?.toString() ?: ""
            if (s.isNotEmpty()) typed(s)
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            dropComposing()
            val s = text?.toString() ?: ""
            if (s.isNotEmpty()) {
                typed(s)
                composing = s.codePointCount(0, s.length)
            }
            return true
        }

        override fun finishComposingText(): Boolean {
            composing = 0
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            repeat(beforeLength) { special(EngProto.KEY_BACKSPACE) }
            repeat(afterLength) { special(EngProto.KEY_DELETE) }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) handleKey(event.keyCode)
            return true
        }
    }

    // ------------------------------------------------------------------ engine results

    fun onTile(id: Int, slot: Int, ok: Boolean, ms: Double) {
        lastTileMs = ms
        val c = client ?: return
        if (slot >= 0) {
            val key = inflight.remove(id)
            val ep = inflightEpoch.remove(id) ?: editEpoch
            if (key != null) {
                pending.remove(key)
                if (ok) {
                    val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
                    c.readSlot(slot, bmp)
                    cache.put(key, bmp)
                    tileEpoch[key] = ep
                    tilesReceived++
                    if (tileEpoch.size > 800) tileEpoch.keys.retainAll(cache.snapshot().keys)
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

    /** Cursor, selection, invalidation and size notifications from the engine. */
    fun onCallback(signal: Int, payload: String) {
        when (signal) {
            0 -> {
                if (editMode) {
                    editEpoch++
                    pump()
                } else if (!viewRefreshPending && viewRefreshCount < maxViewRefreshes) {
                    viewRefreshPending = true
                    viewRefreshCount++
                    postDelayed(viewRefresh, 400)
                }
            }
            1 -> {
                val m = rectRe.find(payload)
                caret = if (m != null) {
                    val v = m.groupValues
                    RectF(v[1].toFloat(), v[2].toFloat(), v[1].toFloat() + max(1, v[3].toInt()), v[2].toFloat() + v[4].toInt())
                } else {
                    null
                }
                val now = SystemClock.uptimeMillis()
                if (editMode && now - lastEditAt < 800) {
                    editEpoch++
                    pump()
                }
                if (editMode && (now - lastEditAt < 800 || now - lastTapAt < 800)) ensureCaretVisible()
                invalidate()
            }
            2 -> {
                selection = rectRe.findAll(payload).map {
                    val v = it.groupValues
                    RectF(v[1].toFloat(), v[2].toFloat(), v[1].toFloat() + v[3].toInt(), v[2].toFloat() + v[4].toInt())
                }.toList()
                invalidate()
            }
            5 -> {
                caretOn = payload != "false"
                invalidate()
            }
            16 -> {
                // a command we sent has finished (underline, bold, undo...): the visible tiles may have changed
                if (editMode) {
                    editEpoch++
                    pump()
                    invalidate()
                }
            }
            13 -> {
                val m = Regex("(\\d+)\\s*,\\s*(\\d+)").find(payload)
                if (m != null && !slides) {
                    val w = m.groupValues[1].toFloat()
                    val h = m.groupValues[2].toFloat()
                    if (w > 0 && h > 0) {
                        val wChanged = w != docW
                        docW = w
                        docH = h
                        if (wChanged) computeGeometry() else clampScroll()
                        pump()
                        invalidate()
                    }
                }
            }
        }
    }

    private fun ensureCaretVisible() {
        val c = caret ?: return
        val ds = baseFit * zoom
        val margin = 60f
        val top = c.top * ds - offY
        val bottom = c.bottom * ds - offY
        if (top < margin) offY += top - margin else if (bottom > height - margin - bottomInset) offY += bottom - (height - margin - bottomInset)
        val left = c.left * ds - offX
        if (left < margin) offX += left - margin else if (left > width - margin) offX += left - (width - margin)
        clampScroll()
        pump()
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
            inflightEpoch[id] = editEpoch
            pending.add(k)
            val lvl = (k shr 56).toInt()
            val col = ((k shr 28) and 0xFFFFFFFL).toInt()
            val row = (k and 0xFFFFFFFL).toInt()
            val tw = tileTwips[lvl]
            c.render(id, slot, 0, col * tw, row * tw, tw, tw, 256, 256)
        }
    }

    /** Closest tile (to the view centre) among the visible ones plus a one-tile margin that is missing, stale or not requested. */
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
                if (pending.contains(k)) continue
                if (cache.get(k) != null && (tileEpoch[k] ?: 0) >= editEpoch) continue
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
            "zoom %.1f  tiles %d  last tile %.0f ms%s".format(zoom, tilesReceived, lastTileMs, if (editMode) "  EDIT" else "")
        }
        canvas.drawText(txt, 16f, height - bottomInset, label)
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
        if (editMode) {
            for (s in selection) {
                dst.set(s.left * ds - offX, s.top * ds - offY, s.right * ds - offX, s.bottom * ds - offY)
                canvas.drawRect(dst, selPaint)
            }
            val c = caret
            if (c != null && caretOn) {
                val x = c.left * ds - offX
                dst.set(x - 1.5f, c.top * ds - offY, x + 1.5f, c.bottom * ds - offY)
                canvas.drawRect(dst, caretPaint)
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
