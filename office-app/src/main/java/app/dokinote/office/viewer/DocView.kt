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

/** Above this scroll speed (px/s) the page asks for coarse tiles and fewer of them at a time. */
private const val FAST_SCROLL = 2200f

/** A tile that arrives for the first time fades in over this many milliseconds. */
private const val FADE_MS = 140L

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

    /** The zoom / tile counter drawn at the bottom of the page (a developer aid, off by default; Options turns it on). */
    var showStats = false

    // text documents
    private var docW = 1f

    // LibreOffice reports a text document as page width + a border on each side (284 twips); the reference viewer fits
    // the page itself to the screen width, so for text documents the border is trimmed to match its scale (about 4.7%
    // larger than fitting the border too).
    private var gutter = 0f
    private val writerBorderTwips = 284f
    private var docH = 1f
    private var baseFit = 1f // px per twip when the page width fills the view
    private var zoom = 1f
    private var offX = 0f
    private var offY = 0f
    private val levels = floatArrayOf(1f, 1.5f, 2f, 3f, 4f)
    private val tileTwips = IntArray(levels.size) { 1 }
    private var levelIdx = 0
    private var fallbackOrder: List<Int> = emptyList()

    /** Half of the app's memory class (64 to 192 MB): more tiles stay around, so scrolling back does not re-render. */
    private fun cacheBytes(): Int {
        val am = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        return am.memoryClass.coerceIn(128, 384) / 2 * 1024 * 1024
    }

    private val cache = object : LruCache<Long, Bitmap>(cacheBytes()) {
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

    // ---- smoother tiles (0.6.2): scroll velocity, fade-in, coverage and latency statistics
    private var velY = 0f // px/s, positive = moving down the document
    private var lastMoveAt = 0L
    private val arrivedAt = HashMap<Long, Long>() // tile key -> time a NEW tile arrived (for the fade-in)
    private val reqAt = HashMap<Int, Long>()
    private var latAvg = 0.0
    private var latMax = 0.0
    private var latN = 0
    private var engAvg = 0.0
    private var covExact = 1f
    private var covFallback = 0f
    private var covBlank = 0f
    private var settleSince = 0L
    private var settleMs = 0L
    private val settle = Runnable { pump(); invalidate() }
    private var tilesReceived = 0

    // editing
    var editMode = false
        private set
    private var caret: RectF? = null
    private var caretOn = true
    private var selection: List<RectF> = emptyList()
    private var selStart: RectF? = null // handle positions from the engine (twips), valid while a selection exists
    private var selEnd: RectF? = null
    private var dragHandle = -1 // 0 = start handle, 1 = end handle, -1 = none
    private var dragDx = 0f
    private var dragDy = 0f
    private var extending = false // finger still down after a long press: moving it extends the selection
    private var extendActive = false // the finger has moved far enough from where it was held
    private var extendX = 0f
    private var extendY = 0f
    private var lastHandleSentAt = 0L
    private val density = resources.displayMetrics.density
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(20, 60, 200) }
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
                val minX = gutter * ds
                val maxX = max(minX, (docW - gutter) * ds - width).toInt()
                val maxY = max(0f, docH * ds - height).toInt()
                scroller.fling(offX.toInt(), offY.toInt(), (-vx).toInt(), (-vy).toInt(), minX.toInt(), maxX, 0, maxY)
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
                if (!slides && editMode) {
                    tapAt(e.x, e.y, true)
                    extending = true // keep the finger down and move it to select more
                    extendActive = false
                    extendX = e.x
                    extendY = e.y
                }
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
        selStart = null
        selEnd = null
        dragHandle = -1
        extending = false
        extendActive = false
        editEpoch = 0
    }

    fun setDoc(i: EngineClient.DocInfo) {
        info = i
        slides = i.type == EngProto.DOCTYPE_PRESENTATION
        docW = max(1L, i.wTwip).toFloat()
        docH = max(1L, i.hTwip).toFloat()
        gutter = if (i.type == EngProto.DOCTYPE_TEXT) writerBorderTwips else 0f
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
        val fitW = max(1f, docW - 2f * gutter)
        baseFit = width / fitW
        for (i in levels.indices) {
            tileTwips[i] = max(1, (256.0 * fitW / (width * levels[i])).roundToInt())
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
        val minX = gutter * ds
        offX = offX.coerceIn(minX, max(minX, (docW - gutter) * ds - width))
        offY = offY.coerceIn(0f, max(0f, docH * ds - height))
    }

    private fun noteMove(dy: Float) {
        val now = SystemClock.uptimeMillis()
        val dt = (now - lastMoveAt).coerceIn(1L, 100L)
        val inst = dy * 1000f / dt
        velY = if (now - lastMoveAt > 150) inst else velY * 0.6f + inst * 0.4f
        lastMoveAt = now
        removeCallbacks(settle)
        postDelayed(settle, 280) // when the page stops, ask for the sharp tiles of the final position
    }

    private fun currentVel(): Float = if (SystemClock.uptimeMillis() - lastMoveAt > 250) 0f else velY

    private fun scrollBy2(dx: Float, dy: Float) {
        offX += dx
        offY += dy
        noteMove(dy)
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
            val before = offY
            offX = scroller.currX.toFloat()
            offY = scroller.currY.toFloat()
            noteMove(offY - before)
            clampScroll()
            pump()
            postInvalidateOnAnimation()
        }
    }

    // ---- selection handles and long-press-drag (A, 0.5.1)

    private fun handleCenter(r: RectF, ds: Float): Pair<Float, Float> =
        Pair(r.left * ds - offX, r.bottom * ds - offY + 22f * density)

    /** Which handle (0 start, 1 end) is under the finger, or -1. */
    private fun handleAt(x: Float, y: Float): Int {
        if (selection.isEmpty()) return -1
        val ds = baseFit * zoom
        val slop = 30f * density
        var best = -1
        var bestD = Float.MAX_VALUE
        for ((i, r) in listOf(selStart, selEnd).withIndex()) {
            if (r == null) continue
            val (cx, cy) = handleCenter(r, ds)
            val d = (x - cx) * (x - cx) + (y - cy) * (y - cy)
            if (d <= slop * slop && d < bestD) { best = i; bestD = d }
        }
        return best
    }

    private fun sendHandle(type: Int, px: Float, py: Float, force: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastHandleSentAt < 40) return
        lastHandleSentAt = now
        val ds = baseFit * zoom
        val x = ((offX + px) / ds - dragDx).toInt()
        val y = ((offY + py) / ds - dragDy).toInt()
        lastEditAt = now
        client?.selectionHandle(type, x, y)
    }

    /** Moving a finger near the top or bottom edge while selecting scrolls the page. */
    private fun edgeScroll(py: Float) {
        val edge = 70f * density
        if (py > height - edge) scrollBy2(0f, 18f * density) else if (py < edge) scrollBy2(0f, -18f * density)
    }

    private fun handleTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                extending = false
                val h = handleAt(e.x, e.y)
                if (h >= 0) {
                    val ds = baseFit * zoom
                    val r = (if (h == 0) selStart else selEnd) ?: return false
                    dragHandle = h
                    // the finger holds the handle below the line; the engine is told the point on the line
                    dragDx = (offX + e.x) / ds - r.left
                    dragDy = (offY + e.y) / ds - (r.top + r.height() / 2f)
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragHandle >= 0) {
                    sendHandle(dragHandle, e.x, e.y, false)
                    edgeScroll(e.y)
                    return true
                }
                if (extending) {
                    // after a long press: once the finger has moved a little, the end of the selection follows it
                    val slop = 12f * density
                    if (!extendActive && (abs(e.x - extendX) > slop || abs(e.y - extendY) > slop)) extendActive = true
                    if (extendActive) {
                        dragDx = 0f
                        dragDy = 0f
                        sendHandle(1, e.x, e.y, false)
                        edgeScroll(e.y)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragHandle >= 0) {
                    sendHandle(dragHandle, e.x, e.y, true)
                    dragHandle = -1
                    scheduleRefresh()
                    return true
                }
                if (extending) {
                    if (extendActive) {
                        dragDx = 0f
                        dragDy = 0f
                        sendHandle(1, e.x, e.y, true)
                    }
                    extending = false
                    extendActive = false
                    scheduleRefresh()
                }
            }
        }
        return false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (editMode && !slides && handleTouch(e)) return true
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
            selStart = null
            selEnd = null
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

    fun uno(cmd: String, args: String = "") {
        lastEditAt = SystemClock.uptimeMillis()
        client?.uno(cmd, args)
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
        // No *_PASSWORD variation: keyboards and some phone makers treat such a field as secure and block screenshots
        // and screen recording while the keyboard is up. Suggestions stay off through NO_SUGGESTIONS; composing text
        // is handled by EditConnection.
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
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
        reqAt.remove(id)?.let {
            val lat = (SystemClock.uptimeMillis() - it).toDouble()
            if (latN >= 100) { latN = 0; latMax = 0.0 }
            latN++
            latAvg += (lat - latAvg) / 20.0
            if (lat > latMax) latMax = lat
            engAvg += (ms - engAvg) / 20.0
        }
        val c = client ?: return
        if (slot >= 0) {
            val key = inflight.remove(id)
            val ep = inflightEpoch.remove(id) ?: editEpoch
            if (key != null) {
                pending.remove(key)
                if (ok) {
                    val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
                    c.readSlot(slot, bmp)
                    val isNew = cache.get(key) == null
                    cache.put(key, bmp)
                    if (isNew) arrivedAt[key] = SystemClock.uptimeMillis()
                    if (arrivedAt.size > 400) arrivedAt.keys.retainAll(cache.snapshot().keys)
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
            3, 4 -> {
                val m = rectRe.find(payload)
                val r = if (m != null) {
                    val v = m.groupValues
                    RectF(v[1].toFloat(), v[2].toFloat(), v[1].toFloat() + v[3].toInt(), v[2].toFloat() + v[4].toInt())
                } else null
                if (signal == 3) selStart = r else selEnd = r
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
        val maxIn = if (abs(currentVel()) > FAST_SCROLL) 3 else 6 // a fling makes queued tiles stale at once
        while (freeSlots.isNotEmpty() && inflight.size < maxIn && guard++ < 8) {
            val k = nextWanted() ?: return
            val slot = freeSlots.removeFirst()
            val id = nextId++
            inflight[id] = k
            reqAt[id] = SystemClock.uptimeMillis()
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
        val vel = currentVel()
        // while flinging, ask for coarse tiles (4x fewer); the sharp ones follow when the page rests
        val lvl = if (abs(vel) > FAST_SCROLL && levelIdx > 0) max(0, levelIdx - 2) else levelIdx
        val tw = tileTwips[lvl]
        val ds = baseFit * zoom
        val left = offX / ds
        val top = offY / ds
        val right = (offX + width) / ds
        val bottom = (offY + height) / ds
        val maxCol = max(0, ceil(docW / tw).toInt() - 1)
        val maxRow = max(0, ceil(docH / tw).toInt() - 1)
        // look ahead in the direction of travel (more when faster), a little behind, and further around when idle
        val ahead = if (vel == 0f) 2 else ceil(abs(vel) * 0.7f / (tw * ds)).toInt().coerceIn(1, 5)
        val back = if (vel == 0f) 2 else 1
        val vc0 = max(0, floor(left / tw).toInt())
        val vc1 = min(maxCol, floor(right / tw).toInt())
        val vr0 = max(0, floor(top / tw).toInt())
        val vr1 = min(maxRow, floor(bottom / tw).toInt())
        val c0 = max(0, vc0 - 1)
        val c1 = min(maxCol, vc1 + 1)
        val r0 = max(0, vr0 - (if (vel < 0) ahead else back))
        val r1 = min(maxRow, vr1 + (if (vel > 0) ahead else back))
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
                var d = dx * dx + dy * dy
                if (c < vc0 || c > vc1 || r < vr0 || r > vr1) d += 100f // what is on screen comes before what is next to it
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
        if (!showStats && !slides) return
        val txt = if (slides) {
            "slide ${curSlide + 1} / ${info?.parts}"
        } else {
            ("zoom %.1f L%d  tiles %d  request-to-tile avg %.0f / max %.0f ms  engine avg %.0f ms\n" +
                "sharp %d%%  blurry %d%%  blank %d%%  last time to sharp %d ms%s").format(
                zoom, levelIdx, tilesReceived, latAvg, latMax, engAvg,
                (covExact * 100).toInt(), (covFallback * 100).toInt(), (covBlank * 100).toInt(), settleMs, if (editMode) "  EDIT" else "",
            )
        }
        var ty = height - bottomInset - 40f * (txt.count { it == '\n' })
        for (line in txt.split('\n')) {
            canvas.drawText(line, 16f, ty, label)
            ty += 40f
        }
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
        val now = SystemClock.uptimeMillis()
        var exact = 0
        var fallback = 0
        var blank = 0
        var fading = false
        for (r in r0..r1) {
            for (c in c0..c1) {
                val dx = c * tw * ds - offX
                val dy = r * tw * ds - offY
                val k = key(lvl, c, r)
                val b = cache.get(k)
                if (b != null) {
                    dst.set(dx, dy, dx + size + 0.5f, dy + size + 0.5f)
                    val at = arrivedAt[k]
                    val age = if (at != null) now - at else FADE_MS
                    if (age < FADE_MS) {
                        // a tile that has just arrived fades in over the blurry stand-in instead of popping
                        drawFallback(canvas, c, r, tw, ds)
                        paint.alpha = (255L * age / FADE_MS).toInt().coerceIn(0, 255)
                        canvas.drawBitmap(b, null, dst, paint)
                        paint.alpha = 255
                        fading = true
                    } else {
                        if (at != null) arrivedAt.remove(k)
                        canvas.drawBitmap(b, null, dst, paint)
                    }
                    exact++
                } else if (drawFallback(canvas, c, r, tw, ds)) fallback++ else blank++
            }
        }
        if (fading) postInvalidateOnAnimation()
        val n = max(1, exact + fallback + blank).toFloat()
        covExact = covExact * 0.9f + exact / n * 0.1f
        covFallback = covFallback * 0.9f + fallback / n * 0.1f
        covBlank = covBlank * 0.9f + blank / n * 0.1f
        if (fallback + blank > 0) {
            if (settleSince == 0L) settleSince = now
        } else if (settleSince != 0L) {
            settleMs = now - settleSince
            settleSince = 0L
        }
        if (editMode) {
            for (s in selection) {
                dst.set(s.left * ds - offX, s.top * ds - offY, s.right * ds - offX, s.bottom * ds - offY)
                canvas.drawRect(dst, selPaint)
            }
            if (selection.isNotEmpty()) {
                for (r in listOf(selStart, selEnd)) {
                    if (r == null) continue
                    val hx = r.left * ds - offX
                    val hy = r.bottom * ds - offY
                    val rad = 11f * density
                    canvas.drawRect(hx - 1.5f * density, hy, hx + 1.5f * density, hy + rad, handlePaint)
                    canvas.drawCircle(hx, hy + rad * 2f, rad, handlePaint)
                }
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
    private fun drawFallback(canvas: Canvas, c: Int, r: Int, tw: Int, ds: Float): Boolean {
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
            if (drew) return true
        }
        return false
    }
}
