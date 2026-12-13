package app.dokinote.office.slides

import android.app.Activity
import android.graphics.RectF
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import android.widget.VideoView
import app.dokinote.office.home.data.sha1Hex
import java.io.File
import java.util.zip.ZipFile

/**
 * Plays the video and audio clips embedded in a presentation. A clip is copied out of the file into the cache when it
 * is first played (the platform players need a real file), a video is shown in a player laid over the slide's picture
 * of it, audio plays without a picture. Tap again to pause or resume; changing slide, zooming or leaving stops it.
 */
class SlideMedia(
    private val activity: Activity,
    private val frame: FrameLayout,
    private val file: File?,
    private val onChange: () -> Unit,
    private val message: (String) -> Unit,
) {
    var active: ShapeBox? = null
        private set
    var playing = false
        private set
    var preparing = false
        private set

    /** True while a video player covers the slide's own picture of the video. */
    val videoShown: Boolean get() = video != null

    private val main = Handler(Looper.getMainLooper())
    private val cacheDir = File(activity.cacheDir, "slidemedia")
    private var video: VideoView? = null
    private var audio: MediaPlayer? = null
    private var generation = 0

    /** Starts [shape], or pauses / resumes it when it is the one playing. [rect] is where it is on screen. */
    fun toggle(shape: ShapeBox, rect: RectF) {
        if (active === shape) {
            if (preparing) return
            val v = video
            val a = audio
            if (v != null) {
                if (v.isPlaying) v.pause() else v.start()
                playing = v.isPlaying
            } else if (a != null) {
                try {
                    if (a.isPlaying) a.pause() else a.start()
                    playing = a.isPlaying
                } catch (_: IllegalStateException) {
                    stop()
                }
            }
            onChange()
            return
        }
        stop()
        start(shape, rect)
    }

    private fun start(shape: ShapeBox, rect: RectF) {
        val entry = shape.media
        val src = file
        if (entry == null || src == null) {
            message("This clip is not stored in the presentation, so it cannot be played here.")
            return
        }
        active = shape
        preparing = true
        onChange()
        val gen = ++generation
        Thread {
            val result = try {
                extract(src, entry)
            } catch (_: Exception) {
                null
            }
            main.post {
                if (gen != generation) return@post
                if (result == null) {
                    stop()
                    message("Could not read this clip from the presentation.")
                } else {
                    play(shape, rect, result)
                }
            }
        }.start()
    }

    private fun extract(src: File, entry: String): File {
        cacheDir.mkdirs()
        val ext = entry.substringAfterLast('.', "bin")
        val out = File(cacheDir, sha1Hex(src.path + "|" + src.length() + "|" + entry) + "." + ext)
        if (out.exists() && out.length() > 0) return out
        ZipFile(src).use { zip ->
            val e = zip.getEntry(entry) ?: error("missing $entry")
            val tmp = File(out.path + ".tmp")
            zip.getInputStream(e).use { input -> tmp.outputStream().use { input.copyTo(it, 256 * 1024) } }
            tmp.renameTo(out)
        }
        return out
    }

    private fun play(shape: ShapeBox, rect: RectF, f: File) {
        preparing = false
        try {
            if (shape.kind == ShapeKind.VIDEO) {
                val v = VideoView(activity)
                v.setVideoPath(f.path)
                v.setOnPreparedListener {
                    it.isLooping = false
                    v.start()
                    playing = true
                    onChange()
                }
                v.setOnCompletionListener { stop() }
                v.setOnErrorListener { _, _, _ ->
                    stop()
                    message("This video format cannot be played here.")
                    true
                }
                v.setOnClickListener { toggle(shape, rect) }
                val lp = FrameLayout.LayoutParams(rect.width().toInt().coerceAtLeast(1), rect.height().toInt().coerceAtLeast(1))
                lp.leftMargin = rect.left.toInt()
                lp.topMargin = rect.top.toInt()
                frame.addView(v, 1, lp) // above the slide, below the controls
                video = v
            } else {
                val a = MediaPlayer()
                a.setDataSource(f.path)
                a.setOnPreparedListener {
                    it.start()
                    playing = true
                    onChange()
                }
                a.setOnCompletionListener { stop() }
                a.setOnErrorListener { _, _, _ ->
                    stop()
                    message("This audio format cannot be played here.")
                    true
                }
                a.prepareAsync()
                audio = a
            }
        } catch (_: Exception) {
            stop()
            message("This clip cannot be played here.")
        }
        onChange()
    }

    fun stop() {
        generation++
        active = null
        playing = false
        preparing = false
        video?.let {
            runCatching { it.stopPlayback() }
            frame.removeView(it)
        }
        video = null
        audio?.let { runCatching { it.release() } }
        audio = null
        onChange()
    }

    /** Stops and clears the copies made in the cache. */
    fun release() {
        stop()
        Thread { runCatching { cacheDir.deleteRecursively() } }.start()
    }
}
