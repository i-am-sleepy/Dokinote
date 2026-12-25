package app.dokinote.office.slides

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.dokinote.office.lok.EngProto
import app.dokinote.office.lok.EngineB
import app.dokinote.office.slides.anim.AnimNode
import app.dokinote.office.slides.anim.AnimPlayer
import app.dokinote.office.slides.anim.AnimTree
import app.dokinote.office.slides.anim.Box
import app.dokinote.office.slides.anim.PieceInfo
import app.dokinote.office.slides.anim.TextPieces
import app.dokinote.office.viewer.EngineClient
import java.io.File
import java.util.WeakHashMap

/** What the on-screen controls show. Compose reads these. */
class SlideState(val count: Int, val fileTitle: String) {
    var index by mutableIntStateOf(0)
    var meta by mutableStateOf<List<SlideMeta>?>(null)
    var chrome by mutableStateOf(true)
    var slideshow by mutableStateOf(false)
    var overview by mutableStateOf(false)
    var notes by mutableStateOf(false)
    var hud by mutableStateOf(false)
    var banner by mutableStateOf<String?>(null)

    fun slide(i: Int): SlideMeta? = meta?.getOrNull(i)
    fun titleOf(i: Int): String = slide(i)?.title?.takeIf { it.isNotEmpty() } ?: "Slide ${i + 1}"
}

/**
 * The presentation viewer (Claude B): replaces the document canvas for slide decks. It owns the slide canvas
 * ([SlideView]), the picture scheduler ([SlideRenderer]) and the controls drawn over it ([SlideChrome.kt]), and sits on top of
 * the viewer's own views, which stay untouched underneath. The viewer calls [show] when a presentation has been
 * opened and forwards render answers to [onTile].
 */
class SlideUi private constructor(
    private val activity: ComponentActivity,
    private val client: EngineClient,
    info: EngineClient.DocInfo,
    private val file: File?,
    private val fileTitle: String,
    private val onReport: () -> Unit,
    private val status: () -> String?,
) {
    private val wTwip = info.wTwip
    private val hTwip = info.hTwip
    val state = SlideState(info.parts, fileTitle)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var slideViewRef: SlideView
    private val coverKey: String? = activity.intent?.getStringExtra(app.dokinote.office.home.CoverCapture.EXTRA_KEY)
    private var coverSaved = false
    val renderer = SlideRenderer(client, info.parts, info.wTwip, info.hTwip) {
        if (::slideViewRef.isInitialized) slideViewRef.pictureArrived()
        saveCover()
    }
    private val slideView: SlideView = SlideView(activity, this).also { slideViewRef = it }
    private val layers = SlideLayerLoader(client, info.wTwip, info.hTwip, renderer)
    private val animFailedSlides = HashSet<Int>()
    private val frame = FrameLayout(activity)
    private val overviewView = ComposeView(activity)
    val media = SlideMedia(activity, frame, file, { slideViewRef.invalidate() }, { state.banner = it })
    private var released = false
    private var savedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private var lastBanner = ""
    private var pptxMeta: List<SlideMeta>? = null
    private var loMeta: List<SlideMeta>? = null

    /** What LibreOffice reports about the presentation (slides, transitions, animation timeline); null until it arrives. */
    var lo: LoPresentation? = null
        private set

    val slideshow: Boolean get() = state.slideshow

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            when {
                state.overview -> setOverview(false)
                state.slideshow -> exitSlideshow()
                state.notes -> setNotes(false)
            }
        }
    }

    private val hideHud = Runnable { state.hud = false }

    private val pollStatus = object : Runnable {
        override fun run() {
            if (released) return
            mirrorStatus()
            main.postDelayed(this, 700)
        }
    }

    private fun start() {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        frame.setBackgroundColor(0xFF000000.toInt())
        frame.addView(slideView, FrameLayout.LayoutParams(-1, -1))
        frame.addView(
            ComposeView(activity).also { v -> v.setContent { SlideTheme { BottomChrome(this, state) } } },
            FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM),
        )
        frame.addView(
            ComposeView(activity).also { v -> v.setContent { SlideTheme { TopChrome(this, state) } } },
            FrameLayout.LayoutParams(-1, -2, Gravity.TOP),
        )
        frame.addView(
            ComposeView(activity).also { v -> v.setContent { SlideTheme { Hud(this, state) } } },
            FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END),
        )
        overviewView.setContent { SlideTheme { OverviewScreen(this, state) } }
        overviewView.visibility = View.GONE
        frame.addView(overviewView, FrameLayout.LayoutParams(-1, -1))
        content.addView(frame, ViewGroup.LayoutParams(-1, -1))

        activity.onBackPressedDispatcher.addCallback(activity, back)
        activity.lifecycle.addObserver(
            LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_DESTROY) release() },
        )
        WindowCompat.getInsetsController(activity.window, frame).isAppearanceLightStatusBars = false

        val start = (lastIndex[fileTitle] ?: 0).coerceIn(0, maxOf(0, state.count - 1))
        slideView.jumpTo(start)
        loadMeta()
        requestEngineData()
        main.postDelayed(pollStatus, 700)
    }

    /** Reads titles, notes, hidden flags and transitions from the file in the background. */
    private fun loadMeta() {
        val f = file ?: return
        Thread {
            val m = PptxMeta.read(f)
            val usable = when {
                m == null -> null
                m.size == state.count -> m
                // The engine may not count hidden slides at all.
                m.count { !it.hidden } == state.count -> m.filter { !it.hidden }
                else -> null
            }
            main.post {
                if (!released) {
                    pptxMeta = usable
                    applyMeta()
                }
            }
        }.start()
    }

    /** The file's own data (pptx) is richer; the engine's data fills in for formats we cannot read ourselves. */
    private fun applyMeta() {
        state.meta = pptxMeta ?: loMeta
        slideViewRef.invalidate()
    }

    private fun requestEngineData() {
        client.extraHandler = { what, d -> onEngineMessage(what, d) }
        client.sendExtra(EngineB.SS_INFO) { }
    }

    private fun onEngineMessage(what: Int, d: android.os.Bundle) {
        if (released) return
        if (what == EngineB.SS_BEGIN_R || what == EngineB.SS_NEXT_R) {
            layers.onMessage(what, d)
            return
        }
        if (what != EngineB.SS_INFO_R) return
        if (!d.getBoolean("ok")) {
            note("Slide show engine data unavailable: " + (d.getString("error") ?: "unknown reason"))
            return
        }
        val json = d.getString("json") ?: return
        Thread {
            val p = LoInfo.parse(json)
            main.post {
                if (released) return@post
                if (p == null) {
                    note("The engine's slide data could not be read.")
                    return@post
                }
                lo = p
                if (p.slides.size == state.count) loMeta = LoInfo.toMeta(p)
                applyMeta()
                note(LoInfo.summary(p))
            }
        }.start()
    }

    private fun note(text: String) {
        state.banner = text
        main.postDelayed({ if (state.banner == text) state.banner = null }, 7000)
    }

    /** True when the engine says this slide has animations and they can be played. */
    fun animationAvailable(i: Int): Boolean = lo?.slides?.getOrNull(i)?.hasAnimations == true && i !in animFailedSlides

    /** Layers fetched ahead of time for a slide next to the current one, so stepping into it does not wait. */
    private class Pre(val index: Int, val w: Int, val h: Int) {
        var anim: SlideAnim? = null
        var done = false
        var waiter: ((SlideAnim?) -> Unit)? = null
    }

    private val pres = ArrayList<Pre>(3)

    /** Starts fetching the layers of slide [i] quietly in the background (see [prepareAnimation], [preloaded]). */
    fun prefetchAnimation(i: Int, w: Int, h: Int) {
        val s = lo?.slides?.getOrNull(i) ?: return
        val json = s.raw.optJSONObject("animations")?.toString()
        if (!s.hasAnimations || json == null || i in animFailedSlides) return
        pres.firstOrNull { it.index == i }?.let { old ->
            if (old.w == w && old.h == h) return
            drop(old)
        }
        val p = Pre(i, w, h)
        pres.add(p)
        layers.load(i, s.hash, w, h) { set ->
            if (released || p !in pres) {
                set?.recycle()
                return@load
            }
            val tree = if (set != null) AnimTree.parse(json, state.slide(i)?.iterates.orEmpty()) else null
            if (set == null || tree == null) {
                set?.recycle()
                p.done = true
                pres.remove(p)
                p.waiter?.invoke(null)
                return@load
            }
            val player = makePlayer(tree, set, s)
            val a = SlideAnim(i, set, player, w)
            p.anim = a
            p.done = true
            val w2 = p.waiter
            if (w2 != null) {
                pres.remove(p)
                w2(a)
            }
        }
    }

    /**
     * The player for a slide. For text that builds by word or letter the picture of the text is cut into its words and
     * letters here (the engine paints a paragraph as one picture); [triggers] are the shapes a tap on which starts effects.
     */
    private fun makePlayer(tree: AnimNode, set: LayerSet, s: LoSlide): AnimPlayer {
        val pieces = HashMap<String, PieceInfo>()
        for (key in AnimTree.textBuildTargets(tree)) {
            val layer = set.animated[key] ?: continue
            val tp = layer.pieces ?: pieceMap(layer.bitmap)?.also { layer.pieces = it } ?: continue
            pieces[key] = PieceInfo(tp.words.size, tp.letters.size, tp.wordOfLetter)
        }
        return AnimPlayer(
            tree, set.animated.mapValues { it.value.box }, set.animated.mapValues { it.value.initVisible }, pieces,
            triggerBoxes(s),
        )
    }

    private fun pieceMap(bmp: android.graphics.Bitmap): TextPieces? = try {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        TextPieces.analyze(px, bmp.width, bmp.height)
    } catch (_: Throwable) {
        null
    }

    /** The shapes that start an interactive sequence when tapped, from the engine's "triggers" (twips), as slide fractions. */
    private fun triggerBoxes(s: LoSlide): Map<String, Box> {
        val arr = s.raw.optJSONArray("triggers") ?: return emptyMap()
        val tw = wTwip.toDouble()
        val th = hTwip.toDouble()
        if (tw <= 0 || th <= 0) return emptyMap()
        val out = HashMap<String, Box>()
        for (k in 0 until arr.length()) {
            val o = arr.optJSONObject(k) ?: continue
            val b = o.optJSONObject("bounds") ?: continue
            val hash = o.optString("hash").removePrefix("id")
            if (hash.isEmpty()) continue
            out[hash] = Box(b.optDouble("x") / tw, b.optDouble("y") / th, b.optDouble("width") / tw, b.optDouble("height") / th)
        }
        return out
    }

    /** The layers already fetched for slide [i] (not handed over yet), if any. */
    fun preloaded(i: Int): SlideAnim? = pres.firstOrNull { it.index == i }?.anim

    /** Throws away every prefetched slide that is not one of [keep] (a slide someone is waiting for is always kept). */
    fun keepPrefetch(vararg keep: Int) {
        for (p in pres.toList()) if (p.index !in keep && p.waiter == null) drop(p)
    }

    fun dropPrefetch() {
        for (p in pres.toList()) drop(p)
    }

    private fun drop(p: Pre) {
        p.anim?.layers?.recycle()
        pres.remove(p)
    }

    /** Fetches the slide's layers and timeline; [SlideView.animReady] / [SlideView.animFailed] answers. */
    fun prepareAnimation(i: Int, atEnd: Boolean, w: Int, h: Int) {
        val p = pres.firstOrNull { it.index == i && it.w == w && it.h == h }
        if (p != null) {
            val a = p.anim
            if (a != null) {
                pres.remove(p)
                slideViewRef.animReady(a, atEnd)
                return
            }
            if (!p.done) {
                p.waiter = { got -> if (got != null) slideViewRef.animReady(got, atEnd) else loadAnimation(i, atEnd, w, h) }
                return
            }
        }
        loadAnimation(i, atEnd, w, h)
    }

    private fun loadAnimation(i: Int, atEnd: Boolean, w: Int, h: Int) {
        val s = lo?.slides?.getOrNull(i) ?: return
        val json = s.raw.optJSONObject("animations")?.toString()
        if (!s.hasAnimations || json == null || i in animFailedSlides) return
        layers.load(i, s.hash, w, h) { set ->
            if (released) {
                set?.recycle()
                return@load
            }
            val tree = if (set != null) AnimTree.parse(json, state.slide(i)?.iterates.orEmpty()) else null
            if (set == null || tree == null) {
                set?.recycle()
                animFailedSlides.add(i)
                note("This slide's animations could not be loaded; it is shown without them.")
                slideViewRef.animFailed()
                return@load
            }
            val player = makePlayer(tree, set, s)
            slideViewRef.animReady(SlideAnim(i, set, player, w), atEnd)
        }
    }

    /** The first slide, once painted, becomes the document's preview on the home screen (once per open). */
    private fun saveCover() {
        val key = coverKey
        if (coverSaved || key == null || released) return
        val first = renderer.full(0) ?: return
        coverSaved = true
        app.dokinote.office.home.CoverCapture.save(activity, key, first.bmp)
    }

    /** Messages the viewer shows in its own (covered) status card, such as errors, are shown here too. */
    private fun mirrorStatus() {
        val t = status().orEmpty()
        if (t.isEmpty() || t == lastBanner) return
        if (t.startsWith("Opened in") || t.startsWith("Opening ") || t.startsWith("Reading ") || t.startsWith("Adding fonts")) return
        lastBanner = t
        state.banner = t
        main.postDelayed({ if (state.banner == t) state.banner = null }, 7000)
    }

    // ------------------------------------------------------------------ used by the slide canvas

    fun slideMeta(i: Int): SlideMeta? = state.slide(i)
    fun mediaShapes(i: Int): List<ShapeBox> =
        state.slide(i)?.shapes?.filter { it.kind == ShapeKind.VIDEO || it.kind == ShapeKind.AUDIO }.orEmpty()

    fun toggleMedia(s: ShapeBox, rect: android.graphics.RectF) = media.toggle(s, rect)
    fun stopMedia() = media.stop()
    fun isHidden(i: Int): Boolean = state.slide(i)?.hidden == true
    fun describe(i: Int): String = "Slide ${i + 1} of ${state.count}. " + state.titleOf(i)

    fun onIndexChanged(i: Int) {
        state.index = i
        lastIndex[fileTitle] = i
    }

    fun toggleChrome() {
        state.chrome = !state.chrome
        if (!state.chrome) {
            state.notes = false
            updateBack()
        }
        bars(!state.chrome)
    }

    fun showHud() {
        state.hud = true
        main.removeCallbacks(hideHud)
        main.postDelayed(hideHud, 3000)
    }

    // ------------------------------------------------------------------ used by the controls

    fun close() = activity.finish()

    fun showInfo() = onReport()

    fun pick(i: Int) {
        setOverview(false)
        slideView.goTo(i)
    }

    fun openOverview() = setOverview(true)

    fun setOverview(on: Boolean) {
        state.overview = on
        overviewView.visibility = if (on) View.VISIBLE else View.GONE
        if (on) state.notes = false
        updateBack()
    }

    fun toggleNotes() = setNotes(!state.notes)

    fun setNotes(on: Boolean) {
        state.notes = on
        updateBack()
    }

    fun dismissBanner() {
        state.banner = null
    }

    fun enterSlideshow() {
        if (state.slideshow) return
        state.slideshow = true
        state.chrome = false
        state.notes = false
        state.hud = false
        setOverview(false)
        bars(true)
        savedOrientation = activity.requestedOrientation
        activity.requestedOrientation = if (renderer.aspect >= 1f) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        // A show never starts on a hidden slide.
        if (isHidden(slideView.index)) {
            val next = SlideGeometry.step(slideView.index, 1, state.count, { isHidden(it) }, true)
            if (next != slideView.index) slideView.jumpTo(next)
        }
        slideView.scheduleAuto()
        slideView.slideshowChanged()
        updateBack()
    }

    fun exitSlideshow() {
        if (!state.slideshow) return
        state.slideshow = false
        state.hud = false
        state.chrome = true
        activity.requestedOrientation = savedOrientation
        bars(false)
        slideView.slideshowChanged()
        updateBack()
    }

    private fun updateBack() {
        back.isEnabled = state.overview || state.slideshow || state.notes
    }

    private fun bars(hidden: Boolean) {
        val c = WindowCompat.getInsetsController(activity.window, frame)
        if (hidden) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    fun release() {
        if (released) return
        released = true
        main.removeCallbacksAndMessages(null)
        back.remove()
        if (state.slideshow) {
            activity.requestedOrientation = savedOrientation
            state.slideshow = false
        }
        bars(false)
        client.extraHandler = null
        media.release()
        dropPrefetch()
        renderer.release()
        (frame.parent as? ViewGroup)?.removeView(frame)
        if (live[activity] === this) live.remove(activity)
    }

    companion object {
        private val live = WeakHashMap<Activity, SlideUi>()
        private val lastIndex = HashMap<String, Int>()

        /**
         * Takes over the screen for a presentation. Returns false for anything else, so the viewer shows it itself.
         * Called again after the engine was restarted: the old controls are replaced and the slide is kept.
         */
        fun show(
            activity: ComponentActivity,
            client: EngineClient,
            info: EngineClient.DocInfo,
            file: File?,
            title: String,
            status: () -> String?,
            onReport: () -> Unit,
        ): Boolean {
            if (info.type != EngProto.DOCTYPE_PRESENTATION || info.parts <= 0) return false
            live.remove(activity)?.release()
            val ui = SlideUi(activity, client, info, file, title, onReport, status)
            live[activity] = ui
            ui.start()
            return true
        }

        /** True when the engine's answer was for a slide picture. */
        fun onTile(activity: Activity, id: Int, ok: Boolean): Boolean = live[activity]?.renderer?.onTile(id, ok) ?: false
    }
}
