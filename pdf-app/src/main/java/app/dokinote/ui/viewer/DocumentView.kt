package app.dokinote.ui.viewer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import app.dokinote.annot.ListShape
import app.dokinote.annot.MarkShape
import app.dokinote.annot.Marks
import app.dokinote.annot.PageText
import app.dokinote.annot.Span
import app.dokinote.annot.TextSpan
import app.dokinote.data.ExtractMark
import app.dokinote.data.PageTheme
import app.dokinote.data.SelectionData
import app.dokinote.data.SelectionPart
import app.dokinote.data.ScrollMode
import app.dokinote.engine.DocSession
import app.dokinote.engine.RenderJob
import app.dokinote.engine.SearchHit
import app.dokinote.engine.TileCache
import app.dokinote.engine.TileKey
import app.dokinote.engine.TileRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Reading position: page index and the fraction of that page above the top reading line. */
data class DocPosition(val page: Int, val offset: Float)

/** A point on a page in page-normalised coordinates. */
class PagePoint(val page: Int, val u: Float, val v: Float)

/**
 * The document surface: draws tiles, handles scroll / fling / pinch / double-tap, in two layouts.
 * CONTINUOUS: fit-width pages stacked vertically; screen = content * zoom - (offX, offY).
 * PAGED: one fit-page at a time; [panX]/[panY] is its top-left on screen, [slide] the page-turn drag.
 * Both produce [Frame]s (page rectangles on screen); drawing, tiles and taps only look at frames.
 * Main thread only.
 */
class DocumentView(context: Context) : View(context) {
    var onPageChanged: (Int) -> Unit = {}
    var onPositionChanged: (DocPosition) -> Unit = {}
    /**
     * Single tap: the page point under the finger (null outside pages), x and y as fractions of the view, and the ids of
     * the extracted (dotted) passages under or right next to the finger, nearest first.
     */
    var onTap: (PagePoint?, Float, Float, List<String>) -> Unit = { _, _, _, _ -> }

    private class Frame(
        val page: Int, val left: Float, val top: Float, val width: Float, val height: Float, val current: Boolean,
    )

    private var session: DocSession? = null
    private var pageCount = 0
    private val density = resources.displayMetrics.density
    private val gap = 8f * density

    // Layout
    private var laidOut = false
    private var anchor = DocPosition(0, 0f)
    private var reportedPage = -1
    private var zoom = 1f
    private var topInset = 0
    private var bottomInset = 0
    // Continuous: page tops / heights in view px at zoom 1.
    private var tops = DoubleArray(0)
    private var heights = DoubleArray(0)
    private var contentHeight = 0.0
    private var offX = 0.0
    private var offY = 0.0
    // Paged
    private var current = 0
    private var panX = 0f
    private var panY = 0f
    private var slide = 0f

    // Tiles
    private val cache = TileCache(
        min(160, (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass / 2) * 1024 * 1024
    )
    private val failed = HashSet<TileKey>()
    private var submitted: List<TileKey>? = null
    private var level = 1f
    private var previousLevel = 0f
    private val tileListener = object : TileRenderer.Listener {
        override fun onTile(key: TileKey, bitmap: Bitmap) {
            cache.put(key, bitmap)
            invalidate()
        }

        override fun onTileFailed(key: TileKey) {
            failed.add(key)
            invalidate()
        }
    }

    // Appearance
    private val pagePaint = Paint().apply { color = -1 }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val hitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFD600 }
    private val activeHitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x80FF6D00.toInt() }
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x553F8CFF }
    private val droppedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1AFF5A5A }
    private val droppedLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xB3E04646.toInt()
        strokeWidth = 1.5f * density
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f * density, 4f * density), 0f)
    }
    private val markFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val markLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    /** Extracted passages (not highlights; highlights are real annotations): dots, a faint wash, a margin bar or corner brackets. */
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xE6808080.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val washPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x2E7092CC
        pathEffect = CornerPathEffect(3f * density)
    }
    private val signPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xD97092CC.toInt()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val washPath = Path()
    private val cornerPath = Path()

    /** How passages already extracted to the notes are marked (see [ExtractMark]). */
    var extractMark: ExtractMark = ExtractMark.WASH
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    /** Where the dots of a passage go (see [PageText.underlinesOf]), worked out once its page's text is loaded. */
    private val dotLines = IdentityHashMap<FloatArray, FloatArray>()
    private val dotLoading = HashSet<Int>()
    private var dots = FloatArray(512)
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 15f * resources.displayMetrics.scaledDensity
    }
    private val rect = RectF()
    private val path = Path()
    private val roundPart = Path()
    private val roundTurn = Matrix()
    private var highlights: Map<Int, List<SearchHit>> = emptyMap()
    private var activeHit: SearchHit? = null

    var backdrop: Int = 0xFF202020.toInt()
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Scroll handle colours. */
    fun setAccent(fill: Int, text: Int) {
        thumbPaint.color = fill
        handlePaint.color = fill or 0xFF000000.toInt()
        labelPaint.color = text
        invalidate()
    }

    var pageTheme: PageTheme = PageTheme.WHITE
        set(value) {
            if (field == value) return
            field = value
            val filter = when (value) {
                PageTheme.WHITE -> null
                PageTheme.SEPIA -> ColorMatrixColorFilter(ColorMatrix().apply { setScale(0.97f, 0.92f, 0.80f, 1f) })
                // Inverted lightness with hues kept: white paper turns black, black ink light grey.
                PageTheme.NIGHT -> ColorMatrixColorFilter(
                    floatArrayOf(
                        0.5166f, -1.287f, -0.1296f, 0f, 229.5f,
                        -0.3834f, -0.387f, -0.1296f, 0f, 229.5f,
                        -0.3834f, -1.287f, 0.7704f, 0f, 229.5f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                )
            }
            pagePaint.colorFilter = filter
            bitmapPaint.colorFilter = filter
            invalidate()
        }

    /** AA 8 instead of AA 4. */
    var sharp: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            session?.renderer?.aaLevel = if (value) 8 else 4
            dropTiles()
        }

    var scrollMode: ScrollMode = ScrollMode.CONTINUOUS
        set(value) {
            if (field == value) return
            stopMotion()
            field = value
            zoom = 1f
            offX = 0.0
            slide = 0f
            dropTiles()
            relayout(anchor)
        }

    // ---------------------------------------------------------------- public actions

    fun setDocument(next: DocSession, start: DocPosition) {
        if (session === next) return
        detachSession()
        session = next
        pageCount = next.pageCount
        laidOut = false
        zoom = 1f
        offX = 0.0
        reportedPage = -1
        highlights = emptyMap()
        activeHit = null
        resetSelection()
        pending.clear()
        warming.clear()
        marks = emptyMap()
        markIds = emptyMap()
        markup = emptyMap()
        quiet = emptySet()
        picked = emptyList()
        flashing = emptyList()
        next.renderer.aaLevel = if (sharp) 8 else 4
        attachSession()
        dropTiles()
        relayout(start)
    }

    /** Space covered by the top and bottom bars; content can always be scrolled clear of it. */
    fun setReadingInsets(top: Int, bottom: Int) {
        if (top == topInset && bottom == bottomInset) return
        topInset = top
        bottomInset = bottom
        if (laidOut && scrollMode == ScrollMode.CONTINUOUS) moveTo(anchor.page, anchor.offset)
    }

    fun goToPage(page: Int, offset: Float = 0f) {
        stopMotion()
        if (scrollMode == ScrollMode.PAGED) zoom = 1f
        moveTo(page, offset)
    }

    fun turnPage(delta: Int) {
        if (!laidOut) return
        if (scrollMode == ScrollMode.PAGED) settle(delta) else goToPage(reportedPage + delta)
    }

    fun setHighlights(byPage: Map<Int, List<SearchHit>>, active: SearchHit?) {
        if (byPage === highlights && active === activeHit) return
        highlights = byPage
        activeHit = active
        invalidate()
    }

    /** Scrolls a search match into view. */
    fun reveal(hit: SearchHit) {
        if (!laidOut || hit.quads.size < 8 || hit.page !in 0 until pageCount) return
        stopMotion()
        val u = (hit.quads[0] + hit.quads[6]) / 2f
        val v = (hit.quads[1] + hit.quads[7]) / 2f
        if (scrollMode == ScrollMode.CONTINUOUS) {
            offY = (tops[hit.page] + v * heights[hit.page]) * zoom - height * 0.4
            val x = (u * width * zoom).toDouble()
            if (x < offX + width * 0.1 || x > offX + width * 0.9) offX = x - width / 2.0
        } else {
            if (current != hit.page) {
                current = hit.page
                zoom = 1f
                slide = 0f
            }
            panX = width / 2f - u * fitWidth(current) * zoom
            panY = height * 0.4f - v * fitHeight(current) * zoom
        }
        clamp()
        changed()
    }

    // ---------------------------------------------------------------- layout

    private fun aspect(page: Int): Double {
        val s = session ?: return 1.414
        var w = s.pageWidths[page]
        var h = s.pageHeights[page]
        if (w <= 0f || h <= 0f) {
            w = s.pageWidths[0]
            h = s.pageHeights[0]
        }
        return if (w > 0f && h > 0f) h.toDouble() / w else 1.414
    }

    private fun fitWidth(page: Int): Float = min(width.toFloat(), (height / aspect(page)).toFloat())
    private fun fitHeight(page: Int): Float = (fitWidth(page) * aspect(page)).toFloat()

    private fun relayout(at: DocPosition) {
        anchor = at
        if (session == null || width == 0 || height == 0) return
        tops = DoubleArray(pageCount)
        heights = DoubleArray(pageCount)
        var y = 0.0
        for (i in 0 until pageCount) {
            tops[i] = y
            heights[i] = width * aspect(i)
            y += heights[i] + gap
        }
        contentHeight = y - gap
        laidOut = true
        moveTo(at.page, at.offset)
    }

    private fun onSizes() {
        if (!laidOut) return
        // Most documents have one page size: skip the relayout (and keep any fling going) if nothing moved.
        val same = (0 until pageCount).all { abs(heights[it] - width * aspect(it)) < 0.5 }
        if (!same) {
            scroller.forceFinished(true)
            relayout(anchor)
        } else {
            invalidate()
        }
    }

    private fun moveTo(page: Int, offset: Float) {
        if (!laidOut) {
            anchor = DocPosition(page, offset)
            return
        }
        val p = page.coerceIn(0, pageCount - 1)
        if (scrollMode == ScrollMode.CONTINUOUS) {
            offY = (tops[p] + offset * heights[p]) * zoom - topInset
        } else {
            current = p
            slide = 0f
        }
        clamp()
        changed()
    }

    private fun scrollRange(): Double = contentHeight * zoom + topInset + bottomInset - height

    private fun clampAxis(position: Float, size: Float, view: Int): Float =
        if (size <= view) (view - size) / 2f else position.coerceIn(view - size, 0f)

    private fun clamp() {
        if (!laidOut) return
        if (scrollMode == ScrollMode.CONTINUOUS) {
            offX = offX.coerceIn(0.0, max(0.0, width * (zoom - 1.0)))
            val range = scrollRange()
            offY = if (range <= 0) {
                // Short document: centre it between the bars.
                -topInset + range / 2
            } else {
                offY.coerceIn(-topInset.toDouble(), -topInset + range)
            }
        } else {
            panX = clampAxis(panX, fitWidth(current) * zoom, width)
            panY = clampAxis(panY, fitHeight(current) * zoom, height)
        }
    }

    private fun pageAt(contentY: Double): Int {
        val i = tops.binarySearch(contentY)
        return (if (i >= 0) i else -i - 2).coerceIn(0, tops.size - 1)
    }

    /** Continuous mode: the page with the most visible height below the top bar; the earlier one wins a tie. */
    private fun mainPage(): Int {
        var best = pageAt((offY + topInset) / zoom)
        var bestVisible = 0.0
        var i = best
        while (i < pageCount) {
            val top = tops[i] * zoom - offY
            if (top >= height) break
            val visible = min(top + heights[i] * zoom, height.toDouble()) - max(top, topInset.toDouble())
            if (visible > bestVisible + 1) {
                best = i
                bestVisible = visible
            }
            i++
        }
        return best
    }

    /** After any movement: remember the position, report it, redraw. */
    private fun changed() {
        if (!laidOut) return
        val page: Int
        if (scrollMode == ScrollMode.CONTINUOUS) {
            val line = (offY + topInset) / zoom
            val first = pageAt(line)
            anchor = DocPosition(first, ((line - tops[first]) / heights[first]).toFloat())
            page = when {
                offY <= -topInset + 1 -> 0
                offY >= -topInset + scrollRange() - 1 -> pageCount - 1
                else -> mainPage()
            }
        } else {
            anchor = DocPosition(current, 0f)
            page = current
        }
        if (page != reportedPage) {
            reportedPage = page
            onPageChanged(page)
        }
        onPositionChanged(anchor)
        showThumb()
        if (brushing) warmVisible()
        invalidate()
    }

    private fun frames(): List<Frame> {
        val out = ArrayList<Frame>(6)
        if (!laidOut) return out
        if (scrollMode == ScrollMode.CONTINUOUS) {
            var i = pageAt(offY / zoom)
            while (i < pageCount) {
                val top = (tops[i] * zoom - offY).toFloat()
                if (top >= height) break
                val h = (heights[i] * zoom).toFloat()
                if (top + h > 0) out.add(Frame(i, (-offX).toFloat(), top, width * zoom, h, true))
                i++
            }
        } else {
            out.add(
                Frame(current, panX + slide, panY, fitWidth(current) * zoom, fitHeight(current) * zoom, true)
            )
            if (slide > 0f && current > 0) out.add(restingFrame(current - 1, slide - width - gap))
            if (slide < 0f && current < pageCount - 1) out.add(restingFrame(current + 1, slide + width + gap))
        }
        return out
    }

    /** A neighbouring page in paged mode: fit-page, centred, shifted horizontally. */
    private fun restingFrame(page: Int, shift: Float): Frame {
        val w = fitWidth(page)
        val h = fitHeight(page)
        return Frame(page, shift + (width - w) / 2f, (height - h) / 2f, w, h, false)
    }

    // ---------------------------------------------------------------- drawing and tiles

    private fun levelFor(z: Float): Float = LEVELS.firstOrNull { it >= z * 0.92f } ?: LEVELS.last()

    private fun rasterWidth(page: Int, atLevel: Float): Int {
        val base = if (scrollMode == ScrollMode.CONTINUOUS) width.toFloat() else fitWidth(page)
        return (base * atLevel).roundToInt().coerceAtLeast(1)
    }

    private fun rasterHeight(page: Int, rasterWidth: Int): Int =
        (rasterWidth * aspect(page)).roundToInt().coerceAtLeast(1)

    private fun previewKey(page: Int): TileKey {
        val ratio = aspect(page)
        var w = min(width / 2, 480).coerceAtLeast(1)
        var h = (w * ratio).roundToInt().coerceAtLeast(1)
        if (h > 1400) {
            h = 1400
            w = (h / ratio).roundToInt().coerceAtLeast(1)
        }
        return TileKey(page, w, h, -1, 0)
    }

    private fun want(jobs: LinkedHashMap<TileKey, RenderJob>, key: TileKey, priority: Float) {
        if (key in failed || key in jobs || cache.get(key) != null) return
        jobs[key] = if (key.col < 0) {
            RenderJob(key, 0, 0, key.width, key.height, priority)
        } else {
            val x = key.col * TILE
            val y = key.row * TILE
            RenderJob(key, x, y, min(TILE, key.width - x), min(TILE, key.height - y), priority)
        }
    }

    /** Calls [action] for each tile of [f] (rasterised at rw x rh) within the view grown by [margin] px. */
    private inline fun tiles(f: Frame, rw: Int, rh: Int, margin: Float, action: (TileKey) -> Unit) {
        val sx = f.width / rw
        val sy = f.height / rh
        val left = max(0f, -f.left)
        val right = min(f.width, width - f.left)
        val top = max(0f, -margin - f.top)
        val bottom = min(f.height, height + margin - f.top)
        if (right <= left || bottom <= top) return
        val lastCol = (rw - 1) / TILE
        val lastRow = (rh - 1) / TILE
        val c0 = (left / sx / TILE).toInt().coerceIn(0, lastCol)
        val c1 = ((right / sx - 0.01f) / TILE).toInt().coerceIn(0, lastCol)
        val r0 = (top / sy / TILE).toInt().coerceIn(0, lastRow)
        val r1 = ((bottom / sy - 0.01f) / TILE).toInt().coerceIn(0, lastRow)
        for (row in r0..r1) for (col in c0..c1) action(TileKey(f.page, rw, rh, col, row))
    }

    private fun drawTile(canvas: Canvas, f: Frame, key: TileKey, bitmap: Bitmap) {
        val sx = f.width / key.width
        val sy = f.height / key.height
        val x = key.col * TILE
        val y = key.row * TILE
        rect.set(
            f.left + x * sx, f.top + y * sy,
            f.left + (x + bitmap.width) * sx, f.top + (y + bitmap.height) * sy,
        )
        canvas.drawBitmap(bitmap, null, rect, bitmapPaint)
    }

    private fun drawPage(canvas: Canvas, f: Frame, jobs: LinkedHashMap<TileKey, RenderJob>) {
        rect.set(f.left, f.top, f.left + f.width, f.top + f.height)
        canvas.drawRect(rect, pagePaint)
        val target = if (f.current) level else 1f
        val rw = rasterWidth(f.page, target)
        val rh = rasterHeight(f.page, rw)
        var missing = false
        tiles(f, rw, rh, 0f) { if (cache.get(it) == null) missing = true }

        val preview = previewKey(f.page)
        if (missing) {
            // Stand-ins underneath: the low-res page, then sharper tiles left over from the last zoom level.
            cache.get(preview)?.let {
                rect.set(f.left, f.top, f.left + f.width, f.top + f.height)
                canvas.drawBitmap(it, null, rect, bitmapPaint)
            }
            if (f.current && previousLevel > 0f && previousLevel != target) {
                val ow = rasterWidth(f.page, previousLevel)
                tiles(f, ow, rasterHeight(f.page, ow), 0f) { key ->
                    cache.get(key)?.let { drawTile(canvas, f, key, it) }
                }
            }
        }
        want(jobs, preview, if (missing) 0f else 3f)
        tiles(f, rw, rh, 0f) { key ->
            val bitmap = cache.get(key)
            if (bitmap != null) {
                drawTile(canvas, f, key, bitmap)
            } else {
                val cy = f.top + (key.row + 0.5f) * TILE * f.height / rh
                want(jobs, key, 1f + abs(cy - height / 2f) / height)
            }
        }

        drawMarkup(canvas, f)
        val dotted = marks[f.page]
        val dottedIds = markIds[f.page]
        dotted?.forEachIndexed { i, q ->
            if (dottedIds?.getOrNull(i) in quiet) return@forEachIndexed // a mark is its own sign
            drawExtract(canvas, q, f)
        }
        for (data in pending) {
            if (data in hushed) continue
            for (p in data.pieces()) {
                if (p.page != f.page) continue
                drawExtract(canvas, p.quads, f)
            }
        }
        for (fl in flashing) {
            if (fl.page != f.page) continue
            quadPath(fl.quads, f)
            canvas.drawPath(path, activeHitPaint)
        }
        if (!editing) {
            for (pk in picked) {
                if (pk.page != f.page) continue
                quadPath(pk.quads, f)
                canvas.drawPath(path, activeHitPaint)
            }
        }
        highlights[f.page]?.forEach { hit ->
            quadPath(hit.quads, f)
            canvas.drawPath(path, if (hit === activeHit) activeHitPaint else hitPaint)
        }
        val s = sel
        if (s != null && (!editing || editPlain)) {
            for (pc in s.pieces()) {
                if (pc.page != f.page) continue
                quadPath(pc.quads, f)
                canvas.drawPath(path, selPaint)
            }
            // A block that was tapped out stays visible as a dashed frame, so that a tap puts it back.
            for (b in s.droppedBoxes(f.page)) {
                val pad = 2f * density
                rect.set(f.left + b[0] * f.width - pad, f.top + b[1] * f.height - pad, f.left + b[2] * f.width + pad, f.top + b[3] * f.height + pad)
                canvas.drawRoundRect(rect, 3f * density, 3f * density, droppedFill)
                canvas.drawRoundRect(rect, 3f * density, 3f * density, droppedLine)
            }
        }
    }

    /**
     * Paints the marks of the page the way a PDF reader shows them: a highlight multiplies its colour into the page (the
     * text stays readable), an underline and a strikethrough are lines, a squiggly underline a wavy line. On the night theme
     * the highlight is a plain see-through fill, since multiplying into a dark page would hide it.
     */
    private fun drawMarkup(canvas: Canvas, f: Frame) {
        var list = markup[f.page].orEmpty()
        // The mark whose ends are being dragged follows the handles, on every page they now reach.
        val live = sel?.takeIf { editing && !editPlain && editId.isNotEmpty() }
        if (live != null) {
            val style = markup.values.firstNotNullOfOrNull { l -> l.firstOrNull { it.id == editId } }
            if (style != null) {
                val here = live.pieces().filter { it.page == f.page }
                list = list.filter { it.id != editId } + here.map { MarkDraw(style.type, style.rgb, Marks.tight(it.quads), style.alpha, editId) }
            }
        }
        if (list.isEmpty()) return
        val night = pageTheme == PageTheme.NIGHT
        for (m in list) {
            val solid = 0xFF000000.toInt() or m.rgb
            val quads = m.quads
            if (m.type == "highlight") {
                markFill.color = solid
                markFill.alpha = (m.alpha * (if (night) 1.1f else 1f) * 255f).toInt().coerceIn(13, 255)
                // BlendMode.MULTIPLY, not PorterDuff.MULTIPLY: that one is [Sa*Da, Sc*Dc] and darkens the page under a see-through colour.
                markFill.blendMode = if (night) BlendMode.SRC_OVER else BlendMode.MULTIPLY
                roundedQuadPath(quads, f)
                canvas.drawPath(path, markFill)
                continue
            }
            markLine.color = solid
            markLine.alpha = (m.alpha * 255f).toInt().coerceIn(13, 255)
            var k = 0
            while (k + 7 < quads.size) {
                val q = quads
                val ulx = f.left + q[k] * f.width
                val uly = f.top + q[k + 1] * f.height
                val urx = f.left + q[k + 2] * f.width
                val ury = f.top + q[k + 3] * f.height
                val llx = f.left + q[k + 4] * f.width
                val lly = f.top + q[k + 5] * f.height
                val lrx = f.left + q[k + 6] * f.width
                val lry = f.top + q[k + 7] * f.height
                // Weight and wave are shares of the text height (MarkShape), so a mark looks the same at every zoom.
                val textHeight = max(hypot(llx - ulx, lly - uly), 1f)
                val weight = MarkShape.weight(textHeight)
                markLine.strokeWidth = weight
                path.reset()
                when (m.type) {
                    "strike" -> {
                        path.moveTo((ulx + llx) / 2f, (uly + lly) / 2f)
                        path.lineTo((urx + lrx) / 2f, (ury + lry) / 2f)
                    }
                    "squiggly" -> {
                        val len = hypot(lrx - llx, lry - lly)
                        if (len < 1f) {
                            k += 8
                            continue
                        }
                        // x along the line, y across it (down on a horizontal line); smooth curves, one per half wave
                        val ux = (lrx - llx) / len
                        val uy = (lry - lly) / len
                        val c = MarkShape.squiggle(len, textHeight)
                        val y0 = MarkShape.lineOffset(textHeight)
                        path.moveTo(llx - uy * y0, lly + ux * y0)
                        var i = 0
                        while (i + 5 < c.size) {
                            path.cubicTo(
                                llx + ux * c[i] - uy * c[i + 1], lly + uy * c[i] + ux * c[i + 1],
                                llx + ux * c[i + 2] - uy * c[i + 3], lly + uy * c[i + 2] + ux * c[i + 3],
                                llx + ux * c[i + 4] - uy * c[i + 5], lly + uy * c[i + 4] + ux * c[i + 5],
                            )
                            i += 6
                        }
                    }
                    else -> { // underline
                        val off = MarkShape.lineOffset(textHeight)
                        val len = max(hypot(lrx - llx, lry - lly), 1f)
                        val nx = -(lry - lly) / len
                        val ny = (lrx - llx) / len
                        path.moveTo(llx + nx * off, lly + ny * off)
                        path.lineTo(lrx + nx * off, lry + ny * off)
                    }
                }
                canvas.drawPath(path, markLine)
                k += 8
            }
        }
    }

    /**
     * The mark of an extracted passage ([quads] are its lines): looks and places follow [extractMark]; the geometry comes
     * from the baseline of the text (see [PageText.underlinesOf]), so it is right in fonts whose character boxes are tall.
     */
    private fun drawExtract(canvas: Canvas, quads: FloatArray, f: Frame) {
        var found = dotLines[quads]
        if (found == null) {
            val text = texts[f.page]
            if (text == null) { // the mark appears a moment later, in the right place
                if (dotLoading.add(f.page)) withText(f.page) {
                    dotLoading.remove(f.page)
                    invalidate()
                }
                return
            }
            found = text.underlinesOf(quads)
            dotLines[quads] = found
        }
        val lines: FloatArray = found
        val n = lines.size / 5
        if (n == 0) return
        val style = extractMark
        // each line as x1, y1, x2, y2 (its underline end points on screen) and em (font size on screen)
        fun x1(i: Int) = f.left + lines[i * 5] * f.width
        fun y1(i: Int) = f.top + lines[i * 5 + 1] * f.height
        fun x2(i: Int) = f.left + lines[i * 5 + 2] * f.width
        fun y2(i: Int) = f.top + lines[i * 5 + 3] * f.height
        fun em(i: Int) = lines[i * 5 + 4] * f.height
        val up = 1.15f // from the underline up to the tops of the capitals, in font sizes
        when (style) {
            ExtractMark.DOTS -> for (i in 0 until n) {
                val size = (0.22f * em(i)).coerceIn(2f * density, 3.4f * density).coerceAtMost(0.3f * em(i)).coerceAtLeast(1.5f * density)
                val length = hypot(x2(i) - x1(i), y2(i) - y1(i))
                val count = (length / (2.1f * size)).toInt() + 1
                if (dots.size < count * 2) dots = FloatArray(count * 2)
                for (d in 0 until count) {
                    val t = if (length > 0f) d * 2.1f * size / length else 0f
                    dots[d * 2] = x1(i) + (x2(i) - x1(i)) * t
                    dots[d * 2 + 1] = y1(i) + (y2(i) - y1(i)) * t
                }
                markPaint.strokeWidth = size
                canvas.drawPoints(dots, 0, count * 2, markPaint)
            }
            ExtractMark.WASH -> {
                washPath.rewind()
                for (i in 0 until n) {
                    val pad = 0.12f * em(i)
                    val rise = up * em(i)
                    washPath.moveTo(x1(i) - pad, y1(i) - rise)
                    washPath.lineTo(x2(i) + pad, y2(i) - rise)
                    washPath.lineTo(x2(i) + pad, y2(i))
                    washPath.lineTo(x1(i) - pad, y1(i))
                    washPath.close()
                }
                washPaint.color = if (pageTheme == PageTheme.NIGHT) 0x477092CC else 0x2E7092CC
                canvas.drawPath(washPath, washPaint) // one fill: where lines touch the tint does not double
            }
            ExtractMark.BAR, ExtractMark.BAR_CORNERS, ExtractMark.CORNERS -> {
                if (style != ExtractMark.CORNERS) {
                    // one bar for each run of lines that go down the page; a new column starts another
                    var from = 0
                    while (from < n) {
                        var to = from
                        var left = x1(from)
                        while (to + 1 < n && y1(to + 1) > y1(to) - 0.5f * em(to)) {
                            to++
                            left = min(left, x1(to))
                        }
                        val gap = max(0.5f * em(from), 5f * density)
                        signPaint.strokeWidth = 2.5f * density
                        canvas.drawLine(left - gap, y1(from) - up * em(from), left - gap, y2(to), signPaint)
                        from = to + 1
                    }
                }
                if (style != ExtractMark.BAR) {
                    val arm = max(0.5f * em(0), 5f * density)
                    val last = n - 1
                    val armEnd = max(0.5f * em(last), 5f * density)
                    cornerPath.rewind()
                    val sx = x1(0) - 0.12f * em(0)
                    val sy = y1(0) - up * em(0)
                    cornerPath.moveTo(sx + arm, sy)
                    cornerPath.lineTo(sx, sy)
                    cornerPath.lineTo(sx, sy + arm)
                    val ex = x2(last) + 0.12f * em(last)
                    val ey = y2(last)
                    cornerPath.moveTo(ex - armEnd, ey)
                    cornerPath.lineTo(ex, ey)
                    cornerPath.lineTo(ex, ey - armEnd)
                    signPaint.strokeWidth = 1.8f * density
                    canvas.drawPath(cornerPath, signPaint)
                }
            }
        }
    }

    /** Fills [path] with the quads (8 page-normalised floats each: ul, ur, ll, lr) mapped onto the frame. */
    /**
     * Like [quadPath], but every line of a highlight is a rounded rectangle (the look Xodo gives it; corners a third of the line
     * height). All lines stay ONE path, so a multiplied colour is not applied twice where two of them touch. A quad that is not a
     * proper rectangle (mirrored, empty) is drawn as it is.
     */
    private fun roundedQuadPath(q: FloatArray, f: Frame) {
        path.reset()
        var k = 0
        while (k + 7 < q.size) {
            val ulx = f.left + q[k] * f.width
            val uly = f.top + q[k + 1] * f.height
            val urx = f.left + q[k + 2] * f.width
            val ury = f.top + q[k + 3] * f.height
            val llx = f.left + q[k + 4] * f.width
            val lly = f.top + q[k + 5] * f.height
            val lrx = f.left + q[k + 6] * f.width
            val lry = f.top + q[k + 7] * f.height
            val w = hypot(urx - ulx, ury - uly)
            val h = hypot(llx - ulx, lly - uly)
            val turned = (urx - ulx) * (lly - uly) - (ury - uly) * (llx - ulx) > 0f // not mirrored
            if (w < 1f || h < 1f || !turned) {
                path.moveTo(ulx, uly)
                path.lineTo(urx, ury)
                path.lineTo(lrx, lry)
                path.lineTo(llx, lly)
                path.close()
            } else {
                val r = min(0.3f * h, w / 2f)
                val deg = Math.toDegrees(atan2(ury - uly, urx - ulx).toDouble()).toFloat()
                if (abs(deg) < 0.05f) {
                    path.addRoundRect(ulx, uly, ulx + w, uly + h, r, r, Path.Direction.CW)
                } else {
                    roundPart.reset()
                    roundPart.addRoundRect(0f, 0f, w, h, r, r, Path.Direction.CW)
                    roundTurn.setRotate(deg)
                    roundTurn.postTranslate(ulx, uly)
                    roundPart.transform(roundTurn)
                    path.addPath(roundPart)
                }
            }
            k += 8
        }
    }

    private fun quadPath(q: FloatArray, f: Frame) {
        path.reset()
        var k = 0
        while (k + 7 < q.size) {
            path.moveTo(f.left + q[k] * f.width, f.top + q[k + 1] * f.height)
            path.lineTo(f.left + q[k + 2] * f.width, f.top + q[k + 3] * f.height)
            path.lineTo(f.left + q[k + 6] * f.width, f.top + q[k + 7] * f.height)
            path.lineTo(f.left + q[k + 4] * f.width, f.top + q[k + 5] * f.height)
            path.close()
            k += 8
        }
    }

    /** Low-priority work for what is likely to be shown next. */
    private fun prefetch(visible: List<Frame>, jobs: LinkedHashMap<TileKey, RenderJob>) {
        if (visible.isEmpty()) return
        if (scrollMode == ScrollMode.CONTINUOUS) {
            val first = visible.first().page
            val last = visible.last().page
            for (p in intArrayOf(last + 1, first - 1, last + 2)) {
                if (p in 0 until pageCount) want(jobs, previewKey(p), 4f)
            }
            for (f in visible) {
                val rw = rasterWidth(f.page, level)
                tiles(f, rw, rasterHeight(f.page, rw), height / 2f) { want(jobs, it, 5f) }
            }
        } else {
            for (p in intArrayOf(current + 1, current - 1)) {
                if (p !in 0 until pageCount) continue
                want(jobs, previewKey(p), 4f)
                val f = restingFrame(p, 0f)
                val rw = rasterWidth(p, 1f)
                tiles(f, rw, rasterHeight(p, rw), 0f) { want(jobs, it, 5f) }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(backdrop)
        val s = session ?: return
        if (!laidOut) return
        // The render resolution is frozen while a zoom gesture or animation is running.
        if (!scaling && zoomAnimator?.isStarted != true) {
            val next = levelFor(zoom)
            if (next != level) {
                previousLevel = level
                level = next
            }
        }
        val visible = frames()
        val jobs = LinkedHashMap<TileKey, RenderJob>()
        for (f in visible) drawPage(canvas, f, jobs)
        prefetch(visible, jobs)
        val keys = ArrayList(jobs.keys)
        if (keys != submitted) {
            submitted = keys
            s.renderer.submit(ArrayList(jobs.values))
        }
        drawHandles(canvas, visible)
        reportBox(visible)
        drawTrail(canvas)
        drawThumb(canvas)
    }

    private fun dropTiles() {
        cache.evictAll()
        failed.clear()
        submitted = null
        previousLevel = 0f
        invalidate()
    }

    // ---------------------------------------------------------------- scroll handle (continuous mode)

    private var movedAt = 0L
    private var draggingThumb = false
    private var thumbGrab = 0f
    private val thumbWidth = 6f * density
    private val thumbHeight = 56f * density
    private val thumbTouch = 40f * density
    private val hideThumb = Runnable { invalidate() }
    private var exclusion = Rect()

    private fun thumbUsable() =
        laidOut && scrollMode == ScrollMode.CONTINUOUS && pageCount > 3 && scrollRange() > height * 2

    private fun thumbVisible() =
        thumbUsable() && (draggingThumb || SystemClock.uptimeMillis() - movedAt < THUMB_MS)

    private fun thumbTrack(): Float = (height - topInset - bottomInset - thumbHeight).coerceAtLeast(1f)

    private fun thumbTop(): Float =
        topInset + ((offY + topInset) / scrollRange()).toFloat().coerceIn(0f, 1f) * thumbTrack()

    private fun showThumb() {
        movedAt = SystemClock.uptimeMillis()
        removeCallbacks(hideThumb)
        postDelayed(hideThumb, THUMB_MS + 50)
    }

    private fun drawThumb(canvas: Canvas) {
        val next = Rect()
        if (thumbVisible()) {
            val top = thumbTop()
            val right = width - 3f * density
            val w = if (draggingThumb) thumbWidth * 1.8f else thumbWidth
            rect.set(right - w, top, right, top + thumbHeight)
            canvas.drawRoundRect(rect, w / 2, w / 2, thumbPaint)
            // Keep the system back gesture off the handle.
            next.set((width - thumbTouch).toInt(), top.toInt(), width, (top + thumbHeight).toInt())
            if (draggingThumb) {
                val label = "${reportedPage + 1}"
                val half = max(24f * density, labelPaint.measureText(label) / 2 + 14f * density)
                val cx = right - thumbTouch - half
                val cy = top + thumbHeight / 2
                rect.set(cx - half, cy - 20f * density, cx + half, cy + 20f * density)
                canvas.drawRoundRect(rect, 20f * density, 20f * density, thumbPaint)
                canvas.drawText(label, cx, cy - (labelPaint.ascent() + labelPaint.descent()) / 2, labelPaint)
            }
        }
        if (next != exclusion) {
            exclusion = next
            post { systemGestureExclusionRects = if (next.isEmpty) emptyList() else listOf(next) }
        }
    }

    private fun handleThumb(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!thumbVisible()) return false
            val top = thumbTop()
            val slack = thumbTouch / 3
            if (e.x < width - thumbTouch || e.y < top - slack || e.y > top + thumbHeight + slack) return false
            stopMotion()
            draggingThumb = true
            thumbGrab = e.y - top
            invalidate()
            return true
        }
        if (!draggingThumb) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val fraction = ((e.y - thumbGrab - topInset) / thumbTrack()).coerceIn(0f, 1f)
                offY = -topInset + fraction * scrollRange()
                clamp()
                changed()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                draggingThumb = false
                showThumb()
                invalidate()
            }
        }
        return true
    }

    // ---------------------------------------------------------------- gestures

    private val scroller = OverScroller(context)
    private var zoomAnimator: ValueAnimator? = null
    private var turnAnimator: ValueAnimator? = null
    private var scaling = false
    private var multiTouch = false
    private var stoppedFling = false
    private var quickScaled = false
    private var focusX = 0f
    private var focusY = 0f
    private var doubleTapX = 0f
    private var doubleTapY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val turnVelocity = 400f * density

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                stopMotion()
                scaling = true
                slide = 0f
                focusX = detector.focusX
                focusY = detector.focusY
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                quickScaled = true
                // Two-finger drag moves the page while zooming.
                pan(focusX - detector.focusX, focusY - detector.focusY)
                focusX = detector.focusX
                focusY = detector.focusY
                setZoom(zoom * detector.scaleFactor, focusX, focusY)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                scaling = false
                if (zoom < 1.04f) setZoom(1f, focusX, focusY)
                invalidate()
            }
        },
    )

    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                stoppedFling = !scroller.isFinished
                scroller.forceFinished(true)
                zoomAnimator?.cancel()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (scaleDetector.isInProgress || multiTouch || draggingThumb) return
                startSelectionAt(e.x, e.y)
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (scaleDetector.isInProgress) return false
                removeCallbacks(warm)
                if (scrollMode == ScrollMode.CONTINUOUS) pan(distanceX, distanceY)
                else pagedDrag(distanceX, distanceY)
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (multiTouch) return false
                fling(velocityX, velocityY)
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                tap(e.x, e.y)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                doubleTapX = e.x
                doubleTapY = e.y
                quickScaled = false
                return true
            }

            override fun onDoubleTapEvent(e: MotionEvent): Boolean {
                // Zoom on release; double-tap-and-drag is handled by the scale detector instead.
                if (e.actionMasked == MotionEvent.ACTION_UP && !quickScaled && !multiTouch &&
                    hypot(e.x - doubleTapX, e.y - doubleTapY) < slop * 2
                ) {
                    animateZoom(if (zoom > 1.05f) 1f else DOUBLE_TAP_ZOOM, e.x, e.y)
                }
                return true
            }
        },
    )

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!laidOut) return false
        if (handleThumb(event)) return true
        if (handleSelection(event)) return true
        if (handleBrush(event)) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouch = false
                finishTurn()
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = event.x
                downY = event.y
                postDelayed(warm, WARM_MS)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                removeCallbacks(warm)
            }
        }
        scaleDetector.onTouchEvent(event)
        gestures.onTouchEvent(event)
        val ended = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
        if (ended) removeCallbacks(warm)
        if (ended && scrollMode == ScrollMode.PAGED && slide != 0f && turnAnimator == null) {
            settle(if (slide < -width * 0.25f) 1 else if (slide > width * 0.25f) -1 else 0)
        }
        return true
    }

    private fun tap(x: Float, y: Float) {
        if (stoppedFling || width == 0) return
        if (sel != null && !editing) {
            if (!dropTap(x, y)) clearSelection()
            return
        }
        val f = frameAt(x, y)
        val point = f?.let { PagePoint(it.page, (x - it.left) / it.width, (y - it.top) / it.height) }
        onTap(point, x / width, y / height, if (f == null) emptyList() else marksAt(f, x, y))
    }

    /**
     * A tap on text while a selection is up: when it lands on a block of the selection (and the selection has more than one),
     * that block is left out of it, or put back if it was left out. True when that happened; otherwise the tap just closes the
     * selection.
     */
    private fun dropTap(x: Float, y: Float): Boolean {
        val s = sel ?: return false
        val f = frameAt(x, y) ?: return false
        val t = s.seenText(f.page) ?: texts[f.page] ?: return false
        val slack = 12f * density
        val i = t.charNear((x - f.left) / f.width, (y - f.top) / f.height, slack / f.width, slack / f.height)
        if (i < 0) return false
        val id = t.blockIdAt(i)
        if (id < 0 || !s.toggle(f.page, id)) return false
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        invalidate()
        return true
    }

    /** Ids of the extracted passages within a fingertip of (x, y), nearest first (at most 3). */
    private fun marksAt(f: Frame, x: Float, y: Float): List<String> {
        val quads = marks[f.page] ?: return emptyList()
        val ids = markIds[f.page] ?: return emptyList()
        val reach = 12f * density
        val found = ArrayList<Pair<Float, String>>()
        for ((i, q) in quads.withIndex()) {
            val id = ids.getOrNull(i) ?: continue
            var nearest = Float.MAX_VALUE
            var k = 0
            while (k + 7 < q.size) {
                val l = f.left + min(min(q[k], q[k + 2]), min(q[k + 4], q[k + 6])) * f.width
                val r = f.left + max(max(q[k], q[k + 2]), max(q[k + 4], q[k + 6])) * f.width
                val t = f.top + min(min(q[k + 1], q[k + 3]), min(q[k + 5], q[k + 7])) * f.height
                val b = f.top + max(max(q[k + 1], q[k + 3]), max(q[k + 5], q[k + 7])) * f.height
                nearest = min(nearest, hypot(max(max(l - x, x - r), 0f), max(max(t - y, y - b), 0f)))
                k += 8
            }
            if (nearest <= reach) found.add(nearest to id)
        }
        return found.sortedBy { it.first }.map { it.second }.distinct().take(3)
    }

    private fun pan(dx: Float, dy: Float) {
        if (scrollMode == ScrollMode.CONTINUOUS) {
            offX += dx
            offY += dy
        } else {
            panX -= dx
            panY -= dy
        }
        clamp()
        changed()
    }

    private fun limitSlide(value: Float): Float = when {
        current == 0 && value > 0f -> 0f
        current == pageCount - 1 && value < 0f -> 0f
        else -> value.coerceIn(-(width + gap), width + gap)
    }

    /** Paged mode: pan the zoomed page first; what is left over horizontally drags to the next page. */
    private fun pagedDrag(dx: Float, dy: Float) {
        if (slide != 0f) {
            val next = slide - dx
            slide = if ((next > 0f) != (slide > 0f)) 0f else limitSlide(next)
        } else {
            val before = panX
            panX -= dx
            panY -= dy
            clamp()
            val rest = dx - (before - panX)
            if (abs(rest) > 0.5f && abs(dx) > abs(dy)) slide = limitSlide(-rest)
        }
        invalidate()
    }

    private fun fling(vx: Float, vy: Float) {
        if (scrollMode == ScrollMode.CONTINUOUS) {
            val range = scrollRange()
            val maxX = max(0.0, width * (zoom - 1.0)).toInt()
            val minY = -topInset
            val maxY = if (range > 0) (-topInset + range).toInt() else minY
            if (range <= 0 && maxX == 0) return
            val startY = if (range > 0) offY.toInt() else minY
            scroller.fling(offX.toInt(), startY, -vx.toInt(), -vy.toInt(), 0, maxX, minY, maxY)
            // A short document stays centred: clamp() overrides y while x flings.
            postInvalidateOnAnimation()
        } else if (slide != 0f) {
            val direction = when {
                vx < -turnVelocity -> if (slide < 0f) 1 else 0
                vx > turnVelocity -> if (slide > 0f) -1 else 0
                slide < -width * 0.25f -> 1
                slide > width * 0.25f -> -1
                else -> 0
            }
            settle(direction)
        } else if (zoom > 1.01f) {
            val w = fitWidth(current) * zoom
            val h = fitHeight(current) * zoom
            val minX = if (w > width) (width - w).toInt() else panX.toInt()
            val maxX = if (w > width) 0 else panX.toInt()
            val minY = if (h > height) (height - h).toInt() else panY.toInt()
            val maxY = if (h > height) 0 else panY.toInt()
            scroller.fling(panX.toInt(), panY.toInt(), vx.toInt(), vy.toInt(), minX, maxX, minY, maxY)
            postInvalidateOnAnimation()
        }
    }

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        if (scrollMode == ScrollMode.CONTINUOUS) {
            offX = scroller.currX.toDouble()
            offY = scroller.currY.toDouble()
        } else {
            panX = scroller.currX.toFloat()
            panY = scroller.currY.toFloat()
        }
        clamp()
        changed()
        postInvalidateOnAnimation()
    }

    private fun setZoom(value: Float, fx: Float, fy: Float) {
        if (!laidOut) return
        val z = value.coerceIn(1f, MAX_ZOOM)
        // Keep the document point under (fx, fy) where it is.
        if (scrollMode == ScrollMode.CONTINUOUS) {
            val cx = (fx + offX) / zoom
            val cy = (fy + offY) / zoom
            zoom = z
            offX = cx * z - fx
            offY = cy * z - fy
        } else {
            val u = (fx - panX) / zoom
            val v = (fy - panY) / zoom
            zoom = z
            panX = fx - u * z
            panY = fy - v * z
        }
        clamp()
        changed()
    }

    private fun animateZoom(target: Float, fx: Float, fy: Float) {
        stopMotion()
        val animator = ValueAnimator.ofFloat(zoom, target)
        animator.duration = 250
        animator.interpolator = DecelerateInterpolator()
        animator.addUpdateListener { setZoom(it.animatedValue as Float, fx, fy) }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                zoomAnimator = null
                invalidate()
            }
        })
        zoomAnimator = animator
        animator.start()
    }

    /** Paged mode: animate to the previous (-1), same (0) or next (+1) page. */
    private fun settle(direction: Int) {
        finishTurn()
        val step = if ((direction > 0 && current >= pageCount - 1) || (direction < 0 && current <= 0)) 0 else direction
        val end = if (step > 0) -(width + gap) else if (step < 0) width + gap else 0f
        val animator = ValueAnimator.ofFloat(slide, end)
        animator.duration = 220
        animator.interpolator = DecelerateInterpolator()
        animator.addUpdateListener {
            slide = it.animatedValue as Float
            invalidate()
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                turnAnimator = null
                if (step != 0) {
                    current += step
                    zoom = 1f
                }
                slide = 0f
                clamp()
                changed()
            }
        })
        turnAnimator = animator
        animator.start()
    }

    /** Jumps a running page turn to its end. */
    private fun finishTurn() {
        turnAnimator?.end()
    }

    private fun stopMotion() {
        scroller.forceFinished(true)
        zoomAnimator?.cancel()
        finishTurn()
    }

    // ---------------------------------------------------------------- text selection (one page at a time)

    private enum class Press { NONE, WORDS, START, END }

    /** The part of a selection on one page: [start] until [end] in that page's [text]. */
    private class Piece(val page: Int, val text: PageText, val start: Int, val end: Int, quads: FloatArray? = null) {
        val quads: FloatArray = quads ?: text.quadsOf(TextSpan(start, end))
    }

    /**
     * The selected text. [page], [text], [start], [end] and [quads] are the part on the first page; in the continuous scroll
     * view the selection can run on over later pages ([more], each from its first character): then [end] is the end of the
     * first page's text and the selection ends where the last piece ends.
     */
    private inner class Sel(val page: Int, val text: PageText, var start: Int, var end: Int) {
        var quads = FloatArray(0)
        var more: List<Piece> = emptyList()
        private var seen = HashMap<Int, PageText>()
        /** Blocks the user tapped out of the selection: (page, block id as in [PageText.lineBlock]). */
        val dropped = HashSet<Pair<Int, Int>>()
        private var kept: List<Piece>? = null
        private var from = 0
        private var toPage = page
        private var to = 0

        init {
            seen[page] = text
            refresh()
        }

        val first: Piece get() = Piece(page, text, start, end, quads)

        fun seenText(p: Int): PageText? = seen[p]

        /** Makes the selection run on over [rest] (the pieces after the first page's, each from its page's text). */
        fun continueOver(rest: List<Piece>) {
            more = rest
            kept = null
            rest.forEach { seen[it.page] = it.text }
            toPage = rest.lastOrNull()?.page ?: page
            to = rest.lastOrNull()?.end ?: end
            from = start
        }

        /** Takes over the page texts [other] has loaded. */
        fun adopt(other: Sel) {
            seen.putAll(other.seen)
            dropped.addAll(other.dropped)
        }

        /** The whole extent, in reading order, with the blocks that were tapped out still in it. */
        fun extent(): List<Piece> = if (more.isEmpty()) listOf(first) else listOf(first) + more

        /**
         * What is selected, in reading order: [extent] without the blocks tapped out (a block in the middle splits its page's
         * part in two). When every block was tapped out, the whole extent (something must stay selected).
         */
        fun pieces(): List<Piece> {
            val all = extent()
            if (dropped.isEmpty()) return all
            kept?.let { return it }
            val out = ArrayList<Piece>()
            for (pc in all) {
                val ids = dropped.filter { it.first == pc.page }.mapTo(HashSet()) { it.second }
                if (ids.isEmpty()) out.add(pc) else pc.text.without(TextSpan(pc.start, pc.end), ids).mapTo(out) { Piece(pc.page, pc.text, it.start, it.end) }
            }
            return out.ifEmpty { all }.also { kept = it }
        }

        /** Every block of the extent (page, id), in reading order, dropped ones too. */
        private fun blocks(): List<Pair<Int, Int>> =
            extent().flatMap { pc -> pc.text.blocksOf(TextSpan(pc.start, pc.end)).map { pc.page to it.first } }

        /** True when more than one block is selected, so that one can be left out (the last one cannot). */
        fun canDrop(): Boolean = blocks().size - dropped.size >= 2 || dropped.isNotEmpty()

        /**
         * A tap on the block [id] of [pg]: leaves it out of the selection, or puts it back. False when the block is not part
         * of the selection or is the only one left in it.
         */
        fun toggle(pg: Int, id: Int): Boolean {
            val key = pg to id
            val all = blocks()
            if (key !in all) return false
            if (key in dropped) {
                dropped.remove(key)
            } else {
                if (all.count { it !in dropped } < 2) return false
                dropped.add(key)
            }
            kept = null
            invalidate()
            return true
        }

        fun clearDropped() {
            if (dropped.isEmpty()) return
            dropped.clear()
            kept = null
        }

        /** Screen-independent boxes (page-normalised l, t, r, b) of the blocks tapped out on [pg]. */
        fun droppedBoxes(pg: Int): List<FloatArray> {
            if (dropped.isEmpty()) return emptyList()
            val out = ArrayList<FloatArray>()
            for (pc in extent()) {
                if (pc.page != pg) continue
                for ((id, part) in pc.text.blocksOf(TextSpan(pc.start, pc.end))) {
                    if ((pg to id) !in dropped) continue
                    val q = pc.text.quadsOf(part)
                    var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
                    var k = 0
                    while (k + 1 < q.size) {
                        l = min(l, q[k]); r = max(r, q[k]); t = min(t, q[k + 1]); b = max(b, q[k + 1])
                        k += 2
                    }
                    if (l <= r) out.add(floatArrayOf(l, t, r, b))
                }
            }
            return out
        }

        val lastPage: Int get() = more.lastOrNull()?.page ?: page
        val lastEnd: Int get() = more.lastOrNull()?.end ?: end

        fun set(a: Int, b: Int) {
            if (a == start && b == end && more.isEmpty()) return
            start = a
            end = b
            more = emptyList()
            toPage = page
            refresh()
            invalidate()
        }

        /**
         * Makes the selection run from [a] on the first page to [b] on page [last] (which may be later). Pages in between are
         * selected whole; one whose text is not loaded yet is left out until it is (it is asked for, and this runs again).
         */
        fun span(a: Int, last: Int, b: Int) {
            from = a
            toPage = last
            to = b
            build()
        }

        private fun build() {
            val s = this
            val last = toPage
            if (last == page) {
                set(from, to)
                return
            }
            val firstText = text
            val tail = ArrayList<Piece>()
            for (q in page + 1..last) {
                val t = seen[q] ?: texts[q]
                if (t == null) {
                    withText(q) { if (sel === s) { seen[q] = it; build(); invalidate() } }
                    continue
                }
                seen[q] = t
                val all = t.all() ?: continue
                if (q == last) {
                    if (to > all.start) tail.add(Piece(q, t, all.start, to.coerceAtMost(t.length)))
                } else {
                    tail.add(Piece(q, t, all.start, all.end))
                }
            }
            start = from
            end = firstText.all()?.end ?: firstText.length
            if (start >= end) start = (end - 1).coerceAtLeast(0)
            more = tail
            refresh()
            invalidate()
        }

        private fun refresh() {
            kept = null
            quads = text.quadsOf(TextSpan(start, end))
        }
    }

    /** True while a selection is up that has several blocks (or has some tapped out): a tap on one leaves it out or puts it back. */
    fun canDropBlocks(): Boolean = sel?.takeIf { !editing }?.canDrop() == true

    /** Called when a selection appears (true) or goes away (false). */
    var onSelectionChanged: (Boolean) -> Unit = {}

    private var scope: CoroutineScope? = null
    private val texts = object : LinkedHashMap<Int, PageText>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PageText>?): Boolean = size > 6
    }
    private var sel: Sel? = null

    /** True while [sel] is the extent of a mark whose ends are being dragged: handles, no selection menu. */
    private var editing = false
    private var editId = ""
    /** The edited record is a plain extract, not a mark: its extent is tinted while its ends are dragged (a mark shows itself). */
    private var editPlain = false
    /** What the edited record covers (pages 1-based), as last saved: put back when a drag is cancelled. */
    private var editSpans: List<Span> = emptyList()
    private var press = Press.NONE
    private var longPressed = false
    private var touching = false
    private var anchorWord: TextSpan? = null
    private var grabX = 0f
    private var grabY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private val handleRadius = 9f * density
    private val warm = Runnable { frameAt(downX, downY)?.let { withText(it.page) { } } }

    private fun frameAt(x: Float, y: Float): Frame? =
        frames().firstOrNull { x >= it.left && x <= it.left + it.width && y >= it.top && y <= it.top + it.height }

    private fun frameFor(page: Int): Frame? = frames().firstOrNull { it.page == page }

    /** Runs [then] on the main thread with the text of [page] (loaded in the background the first time). */
    private fun withText(page: Int, then: (PageText) -> Unit) {
        texts[page]?.let {
            then(it)
            return
        }
        val s = session ?: return
        scope?.launch {
            val t = try {
                s.pageText(page)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                return@launch
            }
            if (session === s) {
                texts[page] = t
                then(t)
            }
        }
    }

    private fun resetSelection() {
        texts.clear()
        dotLines.clear()
        dotLoading.clear()
        press = Press.NONE
        removeCallbacks(autoScroll)
        if (sel != null) {
            val was = !editing
            sel = null
            editing = false
            editId = ""
            if (was) onSelectionChanged(false)
        }
    }

    fun clearSelection() {
        if (sel == null) return
        val was = !editing
        sel = null
        editing = false
        editId = ""
        press = Press.NONE
        removeCallbacks(autoScroll)
        if (was) onSelectionChanged(false)
        invalidate()
    }

    // ---------------------------------------------------------------- resizing a mark

    /** Called when the handles of a mark were let go at a new extent: the mark's id and what it now covers. */
    var onMarkResize: (String, SelectionData) -> Unit = { _, _ -> }

    /**
     * Shows the handles of the mark [id] at its recorded extent ([start], [end]: offsets into the text of [page], 0-based), so
     * that its ends can be dragged. Does nothing while a text is selected, while brushing, or while a handle is held.
     */
    fun editMark(id: String, spans: List<Span>, plain: Boolean = false, force: Boolean = false) {
        if (brushing || (sel != null && !editing) || press != Press.NONE || spans.isEmpty()) return
        val cur = sel
        if (!force && editing && editId == id && cur != null && coversSame(cur, spans)) return
        // A passage with blocks left out has several parts on one page: its ends cannot be dragged (the parts would run together).
        if (spans.map { it.page }.distinct().size != spans.size) {
            if (editing) endMarkEdit()
            return
        }
        val first = spans.first()
        withTexts(spans.map { it.page - 1 }) { got ->
            if (brushing || (sel != null && !editing) || press != Press.NONE) return@withTexts
            val pieces = spans.mapNotNull { sp ->
                val t = got[sp.page - 1] ?: return@mapNotNull null
                if (sp.start < 0 || sp.end > t.length || sp.start >= sp.end) null else Piece(sp.page - 1, t, sp.start, sp.end)
            }
            if (pieces.size != spans.size) {
                endMarkEdit()
                return@withTexts
            }
            val head = pieces.first()
            val ns = Sel(head.page, head.text, head.start, head.end)
            ns.continueOver(pieces.drop(1))
            sel = ns
            editing = true
            editId = id
            editPlain = plain
            editSpans = spans
            invalidate()
        }
    }

    private fun coversSame(s: Sel, spans: List<Span>): Boolean {
        val ps = s.pieces()
        return ps.size == spans.size && ps.indices.all { ps[it].page == spans[it].page - 1 && ps[it].start == spans[it].start && ps[it].end == spans[it].end }
    }

    /** Loads the texts of [pages] (0-based) and calls [then] with them by page; skipped when one cannot be read. */
    private fun withTexts(pages: List<Int>, then: (Map<Int, PageText>) -> Unit) {
        val got = HashMap<Int, PageText>()
        val need = pages.distinct()
        for (pg in need) {
            withText(pg) { t ->
                got[pg] = t
                if (got.size == need.size) then(got)
            }
        }
    }

    /** Takes the handles away (the card of the mark closed). Leaves a real selection alone. */
    fun endMarkEdit() {
        if (!editing) return
        editing = false
        editId = ""
        sel = null
        press = Press.NONE
        removeCallbacks(autoScroll)
        invalidate()
    }

    /** A handle was let go: hand the new extent over (or put the old one back when the touch was cancelled). */
    private fun finishResize(commit: Boolean) {
        val s = sel ?: return
        if (!commit || coversSame(s, editSpans)) {
            if (!coversSame(s, editSpans)) editMark(editId, editSpans, editPlain, force = true)
            return
        }
        val data = currentSelection()
        if (data == null) {
            editMark(editId, editSpans, editPlain, force = true)
            return
        }
        // What it covers now (the new record arrives in a moment and shows the same).
        editSpans = data.anchor().spans
        onMarkResize(editId, data)
    }

    // ---------------------------------------------------------------- where the selection is (for the menu beside it)

    /** The screen box of the selected text, or null when nothing is selected, a handle is being dragged, or it is off screen. */
    var onSelectionBox: (RectF?) -> Unit = {}
    private var boxReported: RectF? = null

    private fun reportBox(visible: List<Frame>) {
        val s = sel
        var box: RectF? = null
        if (s != null && !editing && press == Press.NONE) {
            var l = Float.MAX_VALUE
            var t = Float.MAX_VALUE
            var r = -Float.MAX_VALUE
            var b = -Float.MAX_VALUE
            // The part of the selection that is on screen (it may run over several pages).
            for (pc in s.pieces()) {
                val f = visible.firstOrNull { it.page == pc.page } ?: continue
                val q = pc.quads
                var k = 0
                while (k + 1 < q.size) {
                    l = min(l, f.left + q[k] * f.width)
                    r = max(r, f.left + q[k] * f.width)
                    t = min(t, f.top + q[k + 1] * f.height)
                    b = max(b, f.top + q[k + 1] * f.height)
                    k += 2
                }
            }
            if (l <= r && b > 0f && t < height) box = RectF(l, t.coerceAtLeast(0f), r, b.coerceAtMost(height.toFloat()))
        }
        if (box != boxReported) {
            boxReported = box
            onSelectionBox(box)
        }
    }

    // ---------------------------------------------------------------- brush mode

    /**
     * Brush mode: a finger dragged over text paints a selection (word by word, like the long-press drag), and lifting it
     * hands the selection to [onBrush]. A touch on blank space scrolls as usual, a tap on text is a plain tap, and a
     * second finger turns the gesture into pinch / two-finger scroll.
     */
    var brushing = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                clearSelection()
                warmVisible()
            } else {
                abortBrush()
                trailCount = 0
            }
        }

    /** Gets each painted selection. Call [brushDone] when it has been saved (or has failed) to drop its provisional mark. */
    var onBrush: (SelectionData) -> Unit = {}

    /** Height in px of the bars at the bottom, so the page scrolls before the finger reaches them. */
    var brushInset = 0f

    private var brushStroke = false
    private var brushPass = false
    private var brushReplay = false
    private var brushPage = -1
    private var brushText: PageText? = null
    private var brushWord: TextSpan? = null
    private var brushX = 0f
    private var brushY = 0f
    private val pending = ArrayList<SelectionData>()
    private val hushed = HashSet<SelectionData>()
    private val warming = HashSet<Int>()

    /** Loads the text of the pages on screen, so a stroke can begin on the very first touch. */
    private fun warmVisible() {
        for (f in frames()) {
            if (texts.containsKey(f.page) || !warming.add(f.page)) continue
            withText(f.page) { warming.remove(f.page) }
        }
    }

    /** Drops the provisional mark of a painted selection once its extract is saved. */
    fun brushDone(data: SelectionData) {
        hushed.remove(data)
        if (pending.remove(data)) invalidate()
    }

    /**
     * A painted selection that is an annotation (highlight, underline...) draws itself as soon as it is saved, so the
     * extract marker must not show under it for the moment in between.
     */
    fun hush(data: SelectionData) {
        hushed.add(data)
        invalidate()
    }


    private fun handleBrush(e: MotionEvent): Boolean {
        if (!brushing || brushReplay) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                brushPass = true
                brushText = null
                val f = frameAt(e.x, e.y) ?: return false
                val t = texts[f.page]
                if (t == null) {
                    warmVisible()
                    return false
                }
                val slack = 10f * density
                val i = t.charNear((e.x - f.left) / f.width, (e.y - f.top) / f.height, slack / f.width, slack / f.height)
                val w = (if (i >= 0) t.wordAt(i) else null) ?: return false
                // Text under the finger: wait for it to move (a stroke) or lift (a tap).
                brushPass = false
                brushPage = f.page
                brushText = t
                brushWord = w
                brushX = e.x
                brushY = e.y
                multiTouch = false
                stoppedFling = !scroller.isFinished
                stopMotion()
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val t = brushText
                if (brushPass || t == null) return false
                // Two fingers: it was a pinch or a two-finger scroll after all. Replay the first touch for the normal gesture code.
                brushText = null
                brushPass = true
                val fake = MotionEvent.obtain(e.downTime, e.eventTime, MotionEvent.ACTION_DOWN, brushX, brushY, 0)
                brushReplay = true
                try {
                    onTouchEvent(fake)
                } finally {
                    brushReplay = false
                    fake.recycle()
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val t = brushText ?: return false
                if (hypot(e.x - brushX, e.y - brushY) < slop * 1.5f) return true
                val w = brushWord ?: return true
                brushText = null
                editing = false
                sel = Sel(brushPage, t, w.start, w.end)
                anchorWord = w
                anchorPage = brushPage
                press = Press.WORDS
                brushStroke = true
                lastX = e.x
                lastY = e.y
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                trailCount = 0
                trailAdd(brushX, brushY, e.downTime)
                trailFeed(e)
                dragSelection()
                removeCallbacks(autoScroll)
                postOnAnimation(autoScroll)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (brushText == null) return false
                brushText = null
                tap(e.x, e.y)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (brushText == null) return false
                brushText = null
                return true
            }
        }
        return false
    }

    private fun commitBrush() {
        val data = currentSelection()
        sel = null
        invalidate()
        if (data == null) return
        pending.add(data)
        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        onBrush(data)
    }

    private fun abortBrush() {
        brushStroke = false
        brushText = null
        if (press != Press.NONE) {
            press = Press.NONE
            removeCallbacks(autoScroll)
        }
        if (sel != null) {
            sel = null
            editing = false
            invalidate()
        }
    }

    // The brush trail: a blue comet that follows the finger and thins out within [TRAIL_MS].
    private val trailX = FloatArray(TRAIL_MAX)
    private val trailY = FloatArray(TRAIL_MAX)
    private val trailT = LongArray(TRAIL_MAX)
    private var trailStart = 0
    private var trailCount = 0
    private val trailPath = Path()
    private val ribbonL = FloatArray(TRAIL_MAX)
    private val ribbonLY = FloatArray(TRAIL_MAX)
    private val ribbonR = FloatArray(TRAIL_MAX)
    private val ribbonRY = FloatArray(TRAIL_MAX)
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private fun trailAdd(x: Float, y: Float, t: Long) {
        if (trailCount == TRAIL_MAX) {
            trailStart = (trailStart + 1) % TRAIL_MAX
            trailCount--
        }
        val i = (trailStart + trailCount) % TRAIL_MAX
        trailX[i] = x
        trailY[i] = y
        trailT[i] = t
        trailCount++
    }

    private fun trailFeed(e: MotionEvent) {
        for (h in 0 until e.historySize) trailAdd(e.getHistoricalX(h), e.getHistoricalY(h), e.getHistoricalEventTime(h))
        trailAdd(e.x, e.y, e.eventTime)
    }

    /** One tapered ribbon along the trail points, [grow] times as wide as the core. */
    private fun trailRibbon(now: Long, grow: Float): Path {
        val n = trailCount
        val p = trailPath
        p.rewind()
        val lx = ribbonL
        val ly = ribbonLY
        val rx = ribbonR
        val ry = ribbonRY
        var nx = 0f
        var ny = -1f
        for (k in 0 until n) {
            val i = (trailStart + k) % TRAIL_MAX
            val a = (trailStart + maxOf(k - 1, 0)) % TRAIL_MAX
            val b = (trailStart + minOf(k + 1, n - 1)) % TRAIL_MAX
            val dx = trailX[b] - trailX[a]
            val dy = trailY[b] - trailY[a]
            val len = hypot(dx, dy)
            if (len > 0.01f) {
                nx = -dy / len
                ny = dx / len
            }
            val life = (1f - (now - trailT[i]).coerceAtLeast(0L).toFloat() / TRAIL_MS).coerceIn(0f, 1f)
            val hw = (0.3f + 3.7f * life) * density * grow
            lx[k] = trailX[i] + nx * hw
            ly[k] = trailY[i] + ny * hw
            rx[k] = trailX[i] - nx * hw
            ry[k] = trailY[i] - ny * hw
        }
        p.moveTo(lx[0], ly[0])
        for (k in 1 until n) p.lineTo(lx[k], ly[k])
        for (k in n - 1 downTo 0) p.lineTo(rx[k], ry[k])
        p.close()
        return p
    }

    private fun drawTrail(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        while (trailCount > 0 && now - trailT[trailStart] > TRAIL_MS) {
            trailStart = (trailStart + 1) % TRAIL_MAX
            trailCount--
        }
        if (trailCount == 0 && !brushStroke) return
        if (trailCount >= 2) {
            trailPaint.color = 0x502F80FF
            canvas.drawPath(trailRibbon(now, 2.8f), trailPaint)
            trailPaint.color = 0xE63D8BFF.toInt()
            canvas.drawPath(trailRibbon(now, 1f), trailPaint)
            trailPaint.color = 0xDDFFFFFF.toInt()
            canvas.drawPath(trailRibbon(now, 0.3f), trailPaint)
        }
        if (brushStroke) {
            trailPaint.color = 0x552F80FF
            canvas.drawCircle(lastX, lastY, 10f * density, trailPaint)
            trailPaint.color = 0xF03D8BFF.toInt()
            canvas.drawCircle(lastX, lastY, 4.5f * density, trailPaint)
            trailPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawCircle(lastX, lastY, 2f * density, trailPaint)
        }
        postInvalidateOnAnimation()
    }

    /** The selected text as running prose (line breaks joined, hyphenation repaired), or null. */
    fun selectedText(): String? {
        val s = sel ?: return null
        return s.pieces().map { it.text.proseOf(TextSpan(it.start, it.end)) }.filter { it.isNotBlank() }.joinToString("\n\n").ifBlank { null }
    }

    /**
     * What is selected, for extraction; null when nothing (or only blanks) is selected. A selection over several pages is the
     * part on the first page with the others in [SelectionData.rest] (one record: see [SelectionData.join]).
     */
    fun currentSelection(): SelectionData? {
        val s = sel ?: return null
        val pieces = s.pieces().filter { it.text.proseOf(TextSpan(it.start, it.end)).isNotBlank() }
        if (pieces.isEmpty()) return null
        // A list is looked for in the whole selection at once, so that its levels carry on over a page break.
        val shapes = ListShape.detectAll(pieces.map { it.text to TextSpan(it.start, it.end) })
        return SelectionData.join(pieces.mapIndexed { i, pc -> dataOf(pc, shapes?.get(i)) })
    }

    private fun dataOf(pc: Piece, shape: ListShape.Shape?): SelectionData {
        val span = TextSpan(pc.start, pc.end)
        val text = pc.text.proseOf(span)
        val (prefix, suffix) = pc.text.contextOf(span)
        // A list as printed keeps its lines, numbers and levels (Quote.layout); its items can be extracted one by one.
        if (shape != null) {
            val parts = shape.items.mapNotNull { item ->
                val from = if (item.marker != null) item.contentStart else item.start
                if (from >= item.end || item.content.isBlank()) return@mapNotNull null
                val part = TextSpan(from, item.end)
                val (pre, post) = pc.text.contextOf(part)
                SelectionPart(
                    pc.page, item.level, item.marker?.text.orEmpty(), item.marker?.kind == ListShape.Kind.ORDERED, from, item.end,
                    pc.text.quadsOf(part), item.content, pre, post,
                )
            }
            return SelectionData(pc.page, pc.start, pc.end, pc.quads.copyOf(), shape.prose, prefix, suffix, shape.layout, parts)
        }
        return SelectionData(pc.page, pc.start, pc.end, pc.quads.copyOf(), text, prefix, suffix)
    }

    /**
     * Extracted passages to underline with dots, by 0-based page: quads of 8 page-normalised floats each, and the id of each.
     * Ids in [quiet] (marks) are tapped like the others but get no dots: their own paint is their sign.
     */
    fun setExtractions(byPage: Map<Int, List<FloatArray>>, ids: Map<Int, List<String>> = emptyMap(), quiet: Set<String> = emptySet()) {
        if (byPage === marks && ids === markIds && quiet === this.quiet) return
        marks = byPage
        markIds = ids
        this.quiet = quiet
        dotLines.clear()
        invalidate()
    }

    /** A mark to paint: [type] is highlight | underline | strike | squiggly, [rgb] 0xRRGGBB. */
    class MarkDraw(val type: String, val rgb: Int, val quads: FloatArray, val alpha: Float = 0.4f, val id: String = "")

    /** The marks to paint, by 0-based page. */
    fun setMarkup(byPage: Map<Int, List<MarkDraw>>) {
        if (byPage === markup) return
        markup = byPage
        invalidate()
    }

    private var markup: Map<Int, List<MarkDraw>> = emptyMap()
    private var quiet: Set<String> = emptySet()

    private var marks: Map<Int, List<FloatArray>> = emptyMap()
    /** Annotation id of each quad list in [marks], same order; used to find the passage that was tapped. */
    private var markIds: Map<Int, List<String>> = emptyMap()
    private var picked: List<SearchHit> = emptyList()

    /** Keeps one passage lit (the one a card is showing; over a page break, all its parts: [spans], pages 1-based); empty clears it. */
    fun pick(spans: List<Span>) {
        picked = spans.map { SearchHit(it.page - 1, it.quads) }
        invalidate()
    }
    private var flashing: List<SearchHit> = emptyList()
    private val unflash = Runnable {
        flashing = emptyList()
        invalidate()
    }

    /** Scrolls to a passage and marks it for a few seconds (used by links from the notes); over a page break all its parts light up. */
    fun flash(spans: List<Span>) {
        val hits = spans.map { SearchHit(it.page - 1, it.quads) }
        flashing = hits
        hits.firstOrNull()?.let { reveal(it) }
        removeCallbacks(unflash)
        postDelayed(unflash, 3500L)
        invalidate()
    }

    fun selectParagraph() {
        val s = sel ?: return
        s.clearDropped()
        s.text.blockAt(s.start)?.let { s.set(it.start, it.end) }
    }

    fun selectWholePage() {
        val s = sel ?: return
        s.clearDropped()
        s.text.all()?.let { s.set(it.start, it.end) }
    }

    private fun startSelectionAt(x: Float, y: Float) {
        val f = frameAt(x, y) ?: return
        val u = (x - f.left) / f.width
        val v = (y - f.top) / f.height
        val slack = 16f * density
        withText(f.page) { t ->
            val i = t.charNear(u, v, slack / f.width, slack / f.height)
            val w = if (i >= 0) t.wordAt(i) else null
            if (w == null) return@withText
            val had = sel != null && !editing
            editing = false
            editId = ""
            sel = Sel(f.page, t, w.start, w.end)
            anchorWord = w
            anchorPage = f.page
            if (touching) {
                press = Press.WORDS
                longPressed = true
                lastX = x
                lastY = y
            }
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (!had) onSelectionChanged(true)
            invalidate()
        }
    }

    /** Screen x, y of the start handle's corner and half a line's height; null when that page is not on screen. */
    private fun startAnchor(s: Sel): FloatArray? {
        val f = frameFor(s.page) ?: return null
        val q = s.quads
        if (q.size < 8) return null
        return floatArrayOf(f.left + q[4] * f.width, f.top + q[5] * f.height, (q[5] - q[1]) * f.height / 2f)
    }

    /** The same for the end handle, on the last page of the selection. */
    private fun endAnchor(s: Sel): FloatArray? {
        val pc = s.more.lastOrNull() ?: s.first
        val f = frameFor(pc.page) ?: return null
        val q = pc.quads
        if (q.size < 8) return null
        val k = q.size - 8
        return floatArrayOf(f.left + q[k + 6] * f.width, f.top + q[k + 7] * f.height, (q[k + 7] - q[k + 3]) * f.height / 2f)
    }

    private fun drawHandles(canvas: Canvas, visible: List<Frame>) {
        if (brushStroke) return
        val s = sel ?: return
        val r = handleRadius
        // Teardrops hanging below the line: the pointed corner touches the text edge.
        startAnchor(s)?.let { a ->
            canvas.drawCircle(a[0] - r, a[1] + r, r, handlePaint)
            canvas.drawRect(a[0] - r, a[1], a[0], a[1] + r, handlePaint)
        }
        endAnchor(s)?.let { a ->
            canvas.drawCircle(a[0] + r, a[1] + r, r, handlePaint)
            canvas.drawRect(a[0], a[1], a[0] + r, a[1] + r, handlePaint)
        }
    }

    private fun hitHandle(x: Float, y: Float): Press {
        val s = sel ?: return Press.NONE
        val r = handleRadius
        val reach = 26f * density
        val a = startAnchor(s)
        val b = endAnchor(s)
        val ds = if (a == null) Float.MAX_VALUE else hypot(x - (a[0] - r), y - (a[1] + r))
        val de = if (b == null) Float.MAX_VALUE else hypot(x - (b[0] + r), y - (b[1] + r))
        return when {
            ds > reach && de > reach -> Press.NONE
            ds <= de -> Press.START
            else -> Press.END
        }
    }

    /** Handle grabbing and the drag after a long press. Returns true when the event is consumed. */
    private fun handleSelection(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                press = Press.NONE
                val s = sel ?: return false
                val h = hitHandle(e.x, e.y)
                if (h == Press.NONE) return false
                val a = (if (h == Press.START) startAnchor(s) else endAnchor(s)) ?: return false
                stopMotion()
                parent?.requestDisallowInterceptTouchEvent(true)
                // Track the text next to the handle, not the finger under it.
                grabX = a[0] - e.x
                grabY = a[1] - a[2] - e.y
                press = h
                longPressed = false
                lastX = e.x
                lastY = e.y
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (press == Press.NONE) return false
                lastX = e.x
                lastY = e.y
                if (brushStroke) trailFeed(e)
                dragSelection()
                removeCallbacks(autoScroll)
                postOnAnimation(autoScroll)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> return press != Press.NONE
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                if (press == Press.NONE) return false
                val viaLongPress = longPressed
                val stroke = brushStroke
                val resizing = editing && press != Press.WORDS
                press = Press.NONE
                longPressed = false
                removeCallbacks(autoScroll)
                if (stroke) {
                    brushStroke = false
                    if (e.actionMasked == MotionEvent.ACTION_UP) commitBrush() else abortBrush()
                }
                // After a long press the gesture detector is still waiting for the end of that touch.
                if (viaLongPress) gestures.onTouchEvent(e)
                if (resizing) finishResize(e.actionMasked == MotionEvent.ACTION_UP)
                invalidate()
                return true
            }
        }
        return false
    }

    /** Where the long-press drag started: its page and word (the other end of the selection while the finger moves). */
    private var anchorPage = 0

    /** The page whose frame is under [y], or the nearest one (between pages, above the first, below the last). */
    private fun frameNear(y: Float): Frame? {
        var best: Frame? = null
        var bestD = Float.MAX_VALUE
        for (f in frames()) {
            val d = if (y < f.top) f.top - y else if (y > f.top + f.height) y - (f.top + f.height) else 0f
            if (d < bestD) {
                bestD = d
                best = f
            }
        }
        return best
    }

    private fun dragSelection() {
        val s = sel ?: return
        val x = if (press == Press.WORDS) lastX else lastX + grabX
        val y = if (press == Press.WORDS) lastY else lastY + grabY
        // In the continuous scroll view a selection (and the ends of a mark or extract) can run over several pages; in the page
        // view it stays on its page.
        val across = scrollMode == ScrollMode.CONTINUOUS
        val f = (if (across) frameNear(y) else null) ?: frameFor(s.page) ?: return
        val u = ((x - f.left) / f.width).coerceIn(0f, 1f)
        val v = ((y - f.top) / f.height).coerceIn(0f, 1f)
        val t = s.seenText(f.page) ?: texts[f.page]
        if (t == null) { // not loaded yet: try again when it is
            val at = f.page
            withText(at) { if (sel != null && press != Press.NONE) dragSelection() }
            return
        }
        // The new first and last position of the selection: page + offset each.
        var fp = s.page
        var fs = s.start
        var lp = s.lastPage
        var le = s.lastEnd
        when (press) {
            Press.WORDS -> {
                val i = t.charAt(u, v)
                val anchor = anchorWord
                if (i < 0 || anchor == null) return
                val w = t.wordAt(i) ?: TextSpan(i, min(i + 1, t.length))
                val ap = anchorPage
                if (f.page == ap) {
                    fp = ap; fs = min(anchor.start, w.start); lp = ap; le = max(anchor.end, w.end)
                } else if (f.page > ap) {
                    fp = ap; fs = anchor.start; lp = f.page; le = w.end
                } else {
                    fp = f.page; fs = w.start; lp = ap; le = anchor.end
                }
            }
            Press.START -> {
                val c = t.caretAt(u, v)
                if (c < 0) return
                if (f.page > lp || (f.page == lp && c >= le)) { // the start cannot pass the end
                    fp = lp
                    fs = (le - 1).coerceAtLeast(0)
                } else {
                    fp = f.page
                    fs = c.coerceAtLeast(0)
                }
            }
            Press.END -> {
                val c = t.caretAt(u, v)
                if (c < 0) return
                if (f.page < fp || (f.page == fp && c <= fs)) {
                    lp = fp
                    le = fs + 1
                } else {
                    lp = f.page
                    le = c.coerceAtMost(t.length)
                }
            }
            Press.NONE -> return
        }
        if (fp == s.page) {
            s.span(fs, lp, le)
        } else {
            // The selection now begins on another page: a new one that keeps what is known about the pages.
            val first = s.seenText(fp) ?: texts[fp] ?: return
            val ns = Sel(fp, first, fs, first.all()?.end ?: first.length)
            ns.adopt(s)
            sel = ns
            ns.span(fs, lp, le)
            invalidate()
        }
    }

    /** While a handle is dragged near an edge, the page scrolls under the finger. */
    private val autoScroll = object : Runnable {
        override fun run() {
            if (press == Press.NONE) return
            val zone = 56f * density
            val up = topInset + 40f * density
            val down = height - 56f * density - (if (brushStroke) brushInset else 0f)
            val step = 8f * density
            var dx = 0f
            var dy = 0f
            if (lastY < up) dy = -step * ((up - lastY) / zone).coerceIn(0f, 1f)
            else if (lastY > down) dy = step * ((lastY - down) / zone).coerceIn(0f, 1f)
            if (lastX < 32f * density) dx = -step * ((32f * density - lastX) / zone).coerceIn(0f, 1f)
            else if (lastX > width - 32f * density) dx = step * ((lastX - (width - 32f * density)) / zone).coerceIn(0f, 1f)
            if (dx == 0f && dy == 0f) return
            pan(dx, dy)
            dragSelection()
            postOnAnimation(this)
        }
    }


    // ---------------------------------------------------------------- lifecycle

    private fun attachSession() {
        val s = session ?: return
        s.renderer.listener = tileListener
        s.onSizesChanged = { onSizes() }
        s.onMarksHidden = { dropTiles() } // originals of imported marks are not drawn any more: pictures made before show them
    }

    private fun detachSession() {
        val s = session ?: return
        s.renderer.submit(emptyList())
        s.renderer.listener = null
        s.onSizesChanged = null
        s.onMarksHidden = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        stopMotion()
        dropTiles()
        relayout(anchor)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        attachSession()
        submitted = null
        invalidate()
    }

    /** In the background keep only the tiles used last (what was on screen). */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            cache.trimToSize(cache.maxSize() / 4)
            submitted = null
        } else {
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        stopMotion()
        removeCallbacks(hideThumb)
        removeCallbacks(warm)
        removeCallbacks(autoScroll)
        removeCallbacks(unflash)
        scope?.cancel()
        scope = null
        detachSession()
        dropTiles()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val TILE = 512
        const val MAX_ZOOM = 12f
        const val DOUBLE_TAP_ZOOM = 2.5f
        const val THUMB_MS = 1500L
        const val WARM_MS = 150L
        val LEVELS = floatArrayOf(1f, 1.5f, 2f, 3f, 4f, 6f, 8f, 12f)
    }
}

/** Brush trail: how long a point of the comet lives (ms) and how many points are kept. */
private const val TRAIL_MS = 380L
private const val TRAIL_MAX = 96
