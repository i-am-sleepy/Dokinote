package app.dokinote.office.slides

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.max

/**
 * The slide canvas: swipe between slides (the slides follow the finger), pinch and double-tap zoom with pan, and in a
 * slide show tap to go forward / back with the slide's own transition. Pictures come from [SlideRenderer]; while one is
 * still being painted the small preview is drawn in its place.
 */
class SlideView(context: Context, private val ui: SlideUi) : View(context) {
    private val density = resources.displayMetrics.density
    private val gap = 20f * density
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val placeholder = Paint().apply { color = 0xFF1B1D21.toInt() }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8A8F98.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 16f * density
    }
    private val rect = RectF()

    var index = 0
        private set
    private var zoom = 1f
    private var tx = 0f
    private var ty = 0f
    private var dragX = 0f
    private var scaling = false
    private var anim: ValueAnimator? = null
    private var velocity: VelocityTracker? = null
    private var hasNext = false
    private var hasPrev = false

    private class Playing(val from: Int, val to: Int, val tr: SlideTransition, val scene: MorphScene? = null, val toPic: Bitmap? = null) {
        var t = 0f
    }

    private var playing: Playing? = null

    // ------------------------------------------------------------------ animations in a slide show
    private var slideAnim: SlideAnim? = null
    private var resumeStep: Int? = null
    private var backwardNav = false
    private val animPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val animRect = RectF()
    private val painter = LayerPainter()

    private val count get() = ui.renderer.count

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    // ------------------------------------------------------------------ geometry

    private fun fit(): FloatArray = SlideGeometry.fit(width.toFloat(), height.toFloat(), ui.renderer.aspect)

    private fun display(): FloatArray = SlideGeometry.display(width.toFloat(), height.toFloat(), fit(), zoom, tx, ty)

    private fun neighbor(dir: Int): Int = SlideGeometry.step(index, dir, count, { ui.isHidden(it) }, ui.slideshow)

    private fun refocus() {
        if (width <= 0 || height <= 0 || count == 0) return
        val px = SlideGeometry.mainPixels(fit()[2], ui.renderer.aspect, 1.25f, MAX_PIXELS)
        ui.renderer.focus(index, px[0], px[1])
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        ui.stopMedia()
        zoom = 1f
        tx = 0f
        ty = 0f
        dragX = 0f
        refocus()
        if (ui.slideshow && w > 0 && h > 0) {
            // A show turns the phone sideways: the layers fetched for the old size would be stretched and soft, so fetch them
            // again at the new size and carry on from the same step.
            slideAnim?.let { if (it.index == index) resumeStep = it.step }
            clearAnim()
            ui.dropPrefetch()
            requestAnim(false)
            prefetchNext()
        }
        if (w > 0 && h > 0) startAutoMedia() // turning the phone stopped the clip: a show starts it again
    }

    // ------------------------------------------------------------------ navigation

    /** Shows [target] at once, without animation. */
    fun jumpTo(target: Int) {
        if (count == 0) return
        stopAnimation()
        commit(target.coerceIn(0, count - 1))
    }

    /** Goes to [target]; a neighbouring slide slides in, a far one is shown at once. */
    fun goTo(target: Int) {
        if (target == index || target !in 0 until count) return
        stopAnimation()
        when (target) {
            neighbor(1) -> advance(1)
            neighbor(-1) -> advance(-1)
            else -> commit(target)
        }
    }

    /** One step forward (+1) or back (-1); in a slide show forward steps use the slide's transition. */
    fun advance(dir: Int) {
        if (playing != null || count == 0) return
        if (ui.slideshow && stepAnimation(dir)) return
        backwardNav = dir < 0
        stopAnimation()
        val target = neighbor(dir)
        if (target == index) return
        if (zoom > 1.01f) resetZoom()
        val tr = ui.slideMeta(target)?.transition
        if (ui.slideshow && dir > 0) {
            if (tr == null || tr.kind == SlideTransition.Kind.CUT || tr.durationMs <= 0) {
                commit(target)
            } else {
                playTransition(target, tr)
            }
        } else {
            animateDrag(-dir * (width + gap)) { commit(target) }
        }
    }

    private fun commit(target: Int) {
        playing?.scene?.release()
        ui.stopMedia()
        index = target
        zoom = 1f
        tx = 0f
        ty = 0f
        dragX = 0f
        playing = null
        ui.renderer.clearDetail()
        clearAnim()
        refocus()
        val backward = backwardNav
        backwardNav = false
        startAutoMedia()
        requestAnim(backward)
        prefetchNext()
        ui.onIndexChanged(index)
        contentDescription = ui.describe(index)
        scheduleAuto()
        invalidate()
    }

    private fun playTransition(target: Int, trIn: SlideTransition) {
        var tr = trIn
        var scene: MorphScene? = null
        // A slide with animations comes in as it looks before its first click, from the layers fetched in advance.
        val entry = entryPicture(target)
        if (tr.kind == SlideTransition.Kind.MORPH) {
            val f = ui.renderer.full(index)?.bmp
            val t2 = entry ?: ui.renderer.full(target)?.bmp
            if (f != null && t2 != null) {
                val pairs = MorphPlanner.plan(ui.slideMeta(index)?.shapes.orEmpty(), ui.slideMeta(target)?.shapes.orEmpty())
                scene = MorphScene.build(f, t2, pairs)
            }
            // No matching objects (or a picture is late): the best a flat picture can do is a slow fade.
            if (scene == null) {
                tr = SlideTransition(SlideTransition.Kind.FADE, durationMs = tr.durationMs.coerceAtMost(1000), name = tr.name, approximated = true)
            }
        }
        val p = Playing(index, target, tr, scene, entry)
        playing = p
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = tr.durationMs.toLong()
        a.interpolator = LinearInterpolator()
        a.addUpdateListener {
            p.t = it.animatedValue as Float
            invalidate()
        }
        a.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                anim = null
                if (playing === p) commit(p.to)
            }
        })
        anim = a
        a.start()
    }

    private fun animateDrag(to: Float, end: () -> Unit) {
        val a = ValueAnimator.ofFloat(dragX, to)
        val span = width + gap
        a.duration = (abs(to - dragX) / span * 260f).toLong().coerceIn(90L, 260L)
        a.interpolator = DecelerateInterpolator(1.6f)
        a.addUpdateListener {
            dragX = it.animatedValue as Float
            invalidate()
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                anim = null
                end()
            }
        })
        anim = a
        a.start()
    }

    private fun stopAnimation() {
        val a = anim
        anim = null
        a?.cancel()
        removeCallbacks(autoTask)
        val p = playing
        if (p != null) {
            playing = null
            commit(p.to)
        }
    }

    // ------------------------------------------------------------------ slide show timing

    private val autoTask = Runnable {
        if (ui.slideshow && playing == null && dragX == 0f && anim == null) advance(1)
    }

    fun scheduleAuto() {
        removeCallbacks(autoTask)
        // A running animation step is never cut short by auto-advance; drawAnim asks again when the step has ended.
        if (!ui.slideshow || slideAnim?.running == true) return
        val ms = ui.slideMeta(index)?.advanceAfterMs ?: return
        if (ms > 0 && neighbor(1) != index) postDelayed(autoTask, ms.toLong())
    }

    // ------------------------------------------------------------------ zoom

    private fun resetZoom() {
        zoom = 1f
        tx = 0f
        ty = 0f
        ui.renderer.clearDetail()
        invalidate()
    }

    private fun zoomTo(newZoom: Float, fx: Float, fy: Float) {
        val z = SlideGeometry.clampZoom(newZoom)
        val p = SlideGeometry.zoomAbout(zoom, z, fx, fy, width.toFloat(), height.toFloat(), tx, ty)
        zoom = z
        val c = SlideGeometry.clampPan(width.toFloat(), height.toFloat(), fit(), zoom, p[0], p[1])
        tx = c[0]
        ty = c[1]
        invalidate()
    }

    private fun animateZoom(target: Float, fx: Float, fy: Float) {
        stopAnimation()
        val z0 = zoom
        val tx0 = tx
        val ty0 = ty
        val end: FloatArray = if (target <= 1f) {
            floatArrayOf(0f, 0f)
        } else {
            val p = SlideGeometry.zoomAbout(z0, target, fx, fy, width.toFloat(), height.toFloat(), tx0, ty0)
            SlideGeometry.clampPan(width.toFloat(), height.toFloat(), fit(), target, p[0], p[1])
        }
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 220
        a.interpolator = DecelerateInterpolator()
        a.addUpdateListener {
            val k = it.animatedValue as Float
            zoom = z0 + (target - z0) * k
            tx = tx0 + (end[0] - tx0) * k
            ty = ty0 + (end[1] - ty0) * k
            invalidate()
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                anim = null
                if (zoom <= 1.01f) resetZoom() else scheduleDetail()
            }
        })
        anim = a
        a.start()
    }

    private val detailTask = Runnable { requestDetailNow() }

    private fun scheduleDetail() {
        removeCallbacks(detailTask)
        if (zoom > 1.15f) postDelayed(detailTask, 160)
    }

    /** Asks for a sharp picture of what is on screen (and a margin around it) once the fingers rest. */
    private fun requestDetailNow() {
        if (width <= 0 || zoom <= 1.15f) return
        val disp = display()
        val vis = SlideGeometry.visibleRegion(width.toFloat(), height.toFloat(), disp)
        val region = SlideGeometry.expand(vis, 0.15f)
        val sw = (region[2] - region[0]) * disp[2]
        val sh = (region[3] - region[1]) * disp[3]
        val px = SlideGeometry.regionPixels(sw, sh, 1f, MAX_PIXELS)
        ui.renderer.requestDetail(index, region, px[0], px[1])
    }

    // ------------------------------------------------------------------ touch

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
                ui.stopMedia()
                stopAnimation()
                scaling = true
                dragX = 0f
                return true
            }

            override fun onScale(d: ScaleGestureDetector): Boolean {
                zoomTo(zoom * d.scaleFactor, d.focusX, d.focusY)
                return true
            }

            override fun onScaleEnd(d: ScaleGestureDetector) {
                scaling = false
                if (zoom < 1.05f) resetZoom() else scheduleDetail()
            }
        },
    )

    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                hasNext = neighbor(1) != index
                hasPrev = neighbor(-1) != index
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (scaling || playing != null) return false
                ui.stopMedia()
                if (zoom > 1.01f) {
                    removeCallbacks(detailTask)
                    val c = SlideGeometry.clampPan(width.toFloat(), height.toFloat(), fit(), zoom, tx - dx, ty - dy)
                    tx = c[0]
                    ty = c[1]
                } else {
                    var next = dragX - dx
                    if ((next < 0f && !hasNext) || (next > 0f && !hasPrev)) next = dragX - dx * 0.3f
                    dragX = next
                }
                invalidate()
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (!ui.slideshow) return false
                tap(e.x, e.y)
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (ui.slideshow) return false
                tap(e.x, e.y)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (ui.slideshow || playing != null) return false
                animateZoom(if (zoom > 1.2f) 1f else 2.5f, e.x, e.y)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (ui.slideshow) ui.showHud()
            }
        },
    )

    private fun tap(x: Float, y: Float) {
        if (playing != null) return
        val clip = mediaAt(x, y)
        if (clip != null) {
            ui.toggleMedia(clip.first, clip.second)
            return
        }
        if (ui.slideshow) {
            if (tapTrigger(x, y)) return
            if (x < width * 0.3f) advance(-1) else advance(1)
        } else {
            ui.toggleChrome()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (count == 0) return true
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            velocity?.recycle()
            velocity = VelocityTracker.obtain()
            removeCallbacks(autoTask)
            // A settling slide is finished at once so the new touch starts from a clean state.
            anim?.takeIf { playing == null }?.end()
        }
        velocity?.addMovement(e)
        scaleDetector.onTouchEvent(e)
        gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) endTouch()
        return true
    }

    private fun endTouch() {
        val vt = velocity
        var vx = 0f
        if (vt != null) {
            vt.computeCurrentVelocity(1000)
            vx = vt.xVelocity
            vt.recycle()
        }
        velocity = null
        if (scaling || playing != null) return
        if (zoom > 1.01f) {
            scheduleDetail()
            return
        }
        if (dragX == 0f) {
            scheduleAuto()
            return
        }
        val w = width.toFloat()
        val dir = when {
            dragX < -w * 0.22f || (vx < -900f && dragX < 0f) -> 1
            dragX > w * 0.22f || (vx > 900f && dragX > 0f) -> -1
            else -> 0
        }
        val target = if (dir != 0) neighbor(dir) else index
        if (target != index) {
            animateDrag(-dir * (w + gap)) { commit(target) }
        } else {
            animateDrag(0f) { scheduleAuto() }
        }
    }

    // ------------------------------------------------------------------ keys (keyboards, presenter clickers)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val volume = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if (volume && !ui.slideshow) return super.onKeyDown(keyCode, event) // keep the system volume keys outside a show
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MEDIA_NEXT -> { advance(1); true }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { advance(-1); true }
            KeyEvent.KEYCODE_MOVE_HOME -> { goTo(0); true }
            KeyEvent.KEYCODE_MOVE_END -> { goTo(count - 1); true }
            KeyEvent.KEYCODE_ESCAPE -> if (ui.slideshow) { ui.exitSlideshow(); true } else super.onKeyDown(keyCode, event)
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        // Swallow the matching key-up of volume keys used in a show, so the system does not also change the volume.
        val volume = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP
        return if (volume && ui.slideshow) true else super.onKeyUp(keyCode, event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestFocus()
    }

    override fun onDetachedFromWindow() {
        clearAnim()
        playing?.scene?.release()
        removeCallbacks(autoTask)
        removeCallbacks(detailTask)
        anim?.cancel()
        anim = null
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        if (count == 0 || width <= 0) return
        val fit = fit()
        val p = playing
        when {
            p != null && p.scene != null -> {
                rect.set(fit[0], fit[1], fit[0] + fit[2], fit[1] + fit[3])
                p.scene.draw(canvas, rect, p.t, paint)
            }
            p != null -> {
                rect.set(fit[0], fit[1], fit[0] + fit[2], fit[1] + fit[3])
                SlideTransitions.draw(
                    canvas, p.tr, rect, ui.renderer.full(p.from)?.bmp ?: ui.renderer.thumb(p.from),
                    p.toPic?.takeIf { !it.isRecycled } ?: ui.renderer.full(p.to)?.bmp ?: ui.renderer.thumb(p.to), p.t, paint,
                )
            }
            zoom > 1.001f -> drawZoomed(canvas)
            slideAnim.let { it != null && it.index == index && ui.slideshow } && dragX == 0f -> drawAnim(canvas, slideAnim!!, fit)
            else -> {
                for (k in -1..1) {
                    val i = when (k) {
                        0 -> index
                        else -> neighbor(k).takeIf { it != index } ?: continue
                    }
                    val off = dragX + k * (width + gap)
                    if (off >= width || off <= -width) continue
                    rect.set(fit[0] + off, fit[1], fit[0] + fit[2] + off, fit[1] + fit[3])
                    // A slide with animations is not shown complete while its layers are on their way (it would jump to its first state).
                    if (!(k == 0 && animPending())) drawSlide(canvas, i, rect)
                    if (k == 0 && dragX == 0f) drawMedia(canvas, floatArrayOf(rect.left, rect.top, rect.width(), rect.height()))
                }
            }
        }
    }

    private fun drawSlide(canvas: Canvas, i: Int, r: RectF) {
        val bmp = ui.renderer.full(i)?.bmp ?: ui.renderer.thumb(i)
        if (bmp != null) {
            canvas.drawBitmap(bmp, null, r, paint)
        } else {
            canvas.drawRect(r, placeholder)
            canvas.drawText("${i + 1}", r.centerX(), r.centerY() + label.textSize / 3f, label)
        }
    }

    private fun drawZoomed(canvas: Canvas) {
        val d = display()
        rect.set(d[0], d[1], d[0] + d[2], d[1] + d[3])
        drawSlide(canvas, index, rect)
        val det = ui.renderer.detail
        if (det != null && det.part == index) {
            val r = det.region
            rect.set(d[0] + r[0] * d[2], d[1] + r[1] * d[3], d[0] + r[2] * d[2], d[1] + r[3] * d[3])
            canvas.drawBitmap(det.bmp, null, rect, paint)
        }
        drawMedia(canvas, d)
    }

    // ------------------------------------------------------------------ video / audio buttons

    private val mediaFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3000000.toInt() }
    private val mediaInk = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val mediaPath = android.graphics.Path()

    /** In a slide show, starts the video or audio the file says plays by itself when its slide appears. */
    private fun startAutoMedia() {
        if (!ui.slideshow) return
        val clips = ui.mediaShapes(index)
        if (clips.none { it.cue?.auto == true }) return
        val f = fit()
        val d = floatArrayOf(f[0], f[1], f[2], f[3])
        ui.media.autoplay(clips) { shapeRect(it, d) }
    }

    private fun shapeRect(s: ShapeBox, d: FloatArray) =
        RectF(d[0] + s.x * d[2], d[1] + s.y * d[3], d[0] + (s.x + s.w) * d[2], d[1] + (s.y + s.h) * d[3])

    /** A play button over every video / audio clip of the slide on screen (not over one that is playing as video). */
    private fun drawMedia(canvas: Canvas, d: FloatArray) {
        val clips = ui.mediaShapes(index)
        if (clips.isEmpty()) return
        val media = ui.media
        for (c in clips) {
            val active = media.active === c
            if (active && media.videoShown) continue
            if (ui.slideshow && c.cue?.auto == true) continue // it starts by itself, as in PowerPoint: no button
            val r = shapeRect(c, d)
            val rad = (minOf(r.width(), r.height()) * 0.28f).coerceIn(16f * density, 34f * density)
            val cx = r.centerX()
            val cy = r.centerY()
            canvas.drawCircle(cx, cy, rad, mediaFill)
            when {
                active && media.preparing -> {
                    canvas.drawText("…", cx, cy + rad * 0.3f, mediaInk.also { it.textAlign = Paint.Align.CENTER; it.textSize = rad * 0.9f })
                }
                active && media.playing -> {
                    val bar = rad * 0.16f
                    canvas.drawRect(cx - bar * 1.8f, cy - rad * 0.4f, cx - bar * 0.5f, cy + rad * 0.4f, mediaInk)
                    canvas.drawRect(cx + bar * 0.5f, cy - rad * 0.4f, cx + bar * 1.8f, cy + rad * 0.4f, mediaInk)
                }
                else -> {
                    mediaPath.reset()
                    mediaPath.moveTo(cx - rad * 0.28f, cy - rad * 0.42f)
                    mediaPath.lineTo(cx - rad * 0.28f, cy + rad * 0.42f)
                    mediaPath.lineTo(cx + rad * 0.48f, cy)
                    mediaPath.close()
                    canvas.drawPath(mediaPath, mediaInk)
                }
            }
        }
    }

    private fun mediaAt(x: Float, y: Float): Pair<ShapeBox, RectF>? {
        if (zoom <= 1.001f && dragX != 0f) return null
        val d = if (zoom > 1.001f) display() else fit().let { floatArrayOf(it[0], it[1], it[2], it[3]) }
        for (c in ui.mediaShapes(index)) {
            val r = shapeRect(c, d)
            if (r.contains(x, y)) return c to r
        }
        return null
    }

    // ------------------------------------------------------------------ animation steps and drawing

    private fun wantsAnim(i: Int) = ui.slideshow && ui.animationAvailable(i)

    private fun animPending(): Boolean = wantsAnim(index) && (slideAnim?.index != index)

    private fun clearAnim() {
        slideAnim?.layers?.recycle()
        slideAnim = null
    }

    /** The slide [i] before its first click, put together from layers fetched ahead; null when they are not there. */
    private fun entryPicture(i: Int): Bitmap? {
        if (!ui.slideshow) return null
        val a = ui.preloaded(i) ?: return null
        a.layers.entry?.let { return it }
        val base = a.layers.base
        val bmp = try {
            Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            return null
        }
        val c = Canvas(bmp)
        val r = RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
        animPaint.alpha = 255
        c.drawBitmap(base, null, r, animPaint)
        val state = a.player.stateAt(-1, 0.0)
        for ((hash, layer) in a.layers.animated) {
            val p = state[hash] ?: continue
            painter.draw(c, r, layer, p)
        }
        a.layers.entry = bmp
        return bmp
    }

    /** In a show, quietly fetches the layers of the slides on either side, so stepping to them does not wait. */
    private fun prefetchNext() {
        if (!ui.slideshow || width <= 0) return
        val next = neighbor(1)
        val prev = neighbor(-1)
        ui.keepPrefetch(index, next, prev)
        val px = SlideGeometry.mainPixels(fit()[2], ui.renderer.aspect, 1.0f, 1_800_000)
        if (next != index && ui.animationAvailable(next)) ui.prefetchAnimation(next, px[0], px[1])
        if (prev != index && prev != next && ui.animationAvailable(prev)) ui.prefetchAnimation(prev, px[0], px[1])
    }

    private fun requestAnim(atEnd: Boolean) {
        if (!wantsAnim(index) || width <= 0) return
        val px = SlideGeometry.mainPixels(fit()[2], ui.renderer.aspect, 1.0f, 1_800_000)
        ui.prepareAnimation(index, atEnd, px[0], px[1])
    }

    /** The show started or ended: the slide on screen gets (or loses) its animations. */
    fun slideshowChanged() {
        clearAnim()
        requestAnim(false)
        if (ui.slideshow) prefetchNext() else if (playing == null) ui.dropPrefetch()
        if (width > 0) startAutoMedia()
        invalidate()
    }

    /** Layers are asked for at the picture width of the moment; an answer for another width is for a window size that is gone. */
    private fun animWidth(): Int = SlideGeometry.mainPixels(fit()[2], ui.renderer.aspect, 1.0f, 1_800_000)[0]

    fun animReady(a: SlideAnim, atEnd: Boolean) {
        if (a.index != index || !ui.slideshow || (a.reqW != 0 && width > 0 && a.reqW != animWidth())) {
            a.layers.recycle()
            return
        }
        clearAnim()
        slideAnim = a
        val resume = resumeStep
        resumeStep = null
        if (resume != null && resume >= 0 && resume < a.player.stepCount) {
            a.step = resume
            a.t = FOREVER_T
        } else if (atEnd && a.player.stepCount > 0) {
            a.step = a.player.stepCount - 1
            a.t = FOREVER_T
        } else if (a.player.firstStepIsAutomatic && a.player.stepCount > 0) {
            startStep(a, 0)
        }
        invalidate()
    }

    /** The layers could not be fetched: the slide is shown complete, without its animations. */
    fun animFailed() {
        invalidate()
    }

    private fun startStep(a: SlideAnim, s: Int) {
        removeCallbacks(autoTask)
        a.step = s
        a.t = 0.0
        a.running = true
        a.startMs = SystemClock.uptimeMillis()
        invalidate()
    }

    /** Seconds since each started interactive sequence began, oldest first (for the player). */
    private fun triggeredList(a: SlideAnim, now: Long): List<Pair<Int, Double>> =
        if (a.triggered.isEmpty()) emptyList() else a.triggered.map { (i, at) -> i to (now - at) / 1000.0 }

    private fun triggersRunning(a: SlideAnim, now: Long): Boolean =
        a.triggered.any { (i, at) -> (now - at) / 1000.0 < a.player.interactiveDuration(i) }

    /**
     * A tap on a shape that starts effects (PowerPoint's "trigger") plays them instead of stepping on. A shape that is
     * not on the slide yet cannot be tapped, and a running sequence is not restarted. True when the tap was used.
     */
    private fun tapTrigger(x: Float, y: Float): Boolean {
        val a = slideAnim ?: return false
        if (a.index != index || a.player.interactiveCount == 0) return false
        val f = fit()
        val fx = ((x - f[0]) / f[2]).toDouble()
        val fy = ((y - f[1]) / f[3]).toDouble()
        val hits = a.player.interactivesAt(fx, fy)
        if (hits.isEmpty()) return false
        val now = SystemClock.uptimeMillis()
        val t = if (a.running) (now - a.startMs) / 1000.0 else a.t
        val state = a.player.stateAt(a.step, t, triggeredList(a, now))
        var used = false
        for (i in hits) {
            if (state[a.player.interactiveTrigger(i)]?.visible == false) continue
            used = true
            val started = a.triggered[i]
            if (started != null && (now - started) / 1000.0 < a.player.interactiveDuration(i)) continue
            a.triggered.remove(i)
            a.triggered[i] = now
        }
        if (used) {
            removeCallbacks(autoTask)
            invalidate()
        }
        return used
    }

    /** A click / key inside a slide with animations plays the next step (or finishes the running one). True when it was used. */
    private fun stepAnimation(dir: Int): Boolean {
        val a = slideAnim ?: return false
        if (a.index != index) return false
        removeCallbacks(autoTask)
        if (dir > 0) {
            if (a.running) {
                a.running = false
                a.t = FOREVER_T
                invalidate()
                return true
            }
            if (a.step + 1 < a.player.stepCount) {
                startStep(a, a.step + 1)
                return true
            }
            return false
        }
        if (a.step >= 0) {
            a.running = false
            a.step -= 1
            a.t = FOREVER_T
            invalidate()
            return true
        }
        return false
    }

    private fun drawAnim(canvas: Canvas, a: SlideAnim, fit: FloatArray) {
        val r = RectF(fit[0], fit[1], fit[0] + fit[2], fit[1] + fit[3])
        var t = a.t
        if (a.running) {
            t = (SystemClock.uptimeMillis() - a.startMs) / 1000.0
            if (t >= a.player.stepDuration(a.step)) {
                a.running = false
                a.t = FOREVER_T
                t = FOREVER_T
                scheduleAuto()
            } else {
                postInvalidateOnAnimation()
            }
        }
        animPaint.alpha = 255
        canvas.drawBitmap(a.layers.base, null, r, animPaint)
        val now = SystemClock.uptimeMillis()
        if (triggersRunning(a, now)) postInvalidateOnAnimation()
        val state = a.player.stateAt(a.step, t, triggeredList(a, now))
        for ((hash, layer) in a.layers.animated) {
            val p = state[hash] ?: continue
            painter.draw(canvas, r, layer, p)
        }
        drawMedia(canvas, floatArrayOf(r.left, r.top, r.width(), r.height()))
    }

    /** Called by the renderer when a picture arrived. */
    fun pictureArrived() {
        invalidate()
    }

    private companion object {
        const val MAX_PIXELS = 2_000_000
        const val FOREVER_T = 1.0e9
    }
}
