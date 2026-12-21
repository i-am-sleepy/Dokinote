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
 * The file's own instructions ([MediaCue]) are followed: volume or mute, loop, trimmed start and end; in a slide show a
 * clip that is set to start by itself is started by [autoplay] when its slide appears.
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

    /** Starts the first clip of the slide that the file says plays by itself (a video before audio). */
    fun autoplay(clips: List<ShapeBox>, rectOf: (ShapeBox) -> RectF) {
        val pick = clips.firstOrNull { it.cue?.auto == true && it.kind == ShapeKind.VIDEO }
            ?: clips.firstOrNull { it.cue?.auto == true }
            ?: return
        if (active != null) return
        start(pick, rectOf(pick))
    }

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
        val cue = shape.cue
        val vol = if (cue == null) 1f else if (cue.muted) 0f else cue.volume.coerceIn(0f, 1f)
        val trimmed = cue != null && (cue.trimStartMs > 0 || cue.trimEndMs > 0)
        val startAt = cue?.trimStartMs ?: 0
        try {
            if (shape.kind == ShapeKind.VIDEO) {
                val v = VideoView(activity)
                v.setVideoPath(f.path)
                v.setOnPreparedListener {
                    it.isLooping = cue?.loop == true && !trimmed
                    if (cue != null) it.setVolume(vol, vol)
                    if (startAt > 0) v.seekTo(startAt)
                    v.start()
                    playing = true
                    watchEnd(shape)
                    onChange()
                }
                v.setOnCompletionListener { again(shape) }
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
                    it.isLooping = cue?.loop == true && !trimmed
                    if (cue != null) it.setVolume(vol, vol)
                    if (startAt > 0) it.seekTo(startAt)
                    it.start()
                    playing = true
                    watchEnd(shape)
                    onChange()
                }
                a.setOnCompletionListener { again(shape) }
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

    /** The clip reached its end: start over if it loops, otherwise stop. */
    private fun again(shape: ShapeBox) {
        val cue = shape.cue
        if (active !== shape || cue == null || !cue.loop) {
            stop()
            return
        }
        seekTo(cue.trimStartMs)
        runCatching { video?.start() ?: audio?.start() }
    }

    private fun seekTo(ms: Int) {
        runCatching { video?.seekTo(ms) ?: audio?.seekTo(ms) }
    }

    private val ticker = object : Runnable {
        override fun run() {
            val shape = active ?: return
            val cue = shape.cue ?: return
            val v = video
            val a = audio
            val (pos, dur) = try {
                if (v != null) v.currentPosition to v.duration else if (a != null) a.currentPosition to a.duration else return
            } catch (_: IllegalStateException) {
                return
            }
            if (dur > 0 && pos >= dur - cue.trimEndMs) {
                again(shape)
                if (active !== shape) return
            }
            main.postDelayed(this, 100)
        }
    }

    /** Looks out for the trimmed end of the clip (the player itself only knows the end of the file). */
    private fun watchEnd(shape: ShapeBox) {
        main.removeCallbacks(ticker)
        if ((shape.cue?.trimEndMs ?: 0) > 0) main.postDelayed(ticker, 100)
    }

    fun stop() {
        main.removeCallbacks(ticker)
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
