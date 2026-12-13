package app.dokinote.office.home

import android.graphics.Bitmap
import android.content.Context
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import app.dokinote.office.viewer.DocView
import java.io.File

/**
 * Saves what the viewer shows when a document has just opened (its first page) as the document's preview on the
 * home screen. Claude B (viewer / app shell). The viewer calls [schedule] once from `onOpened`; nothing else in
 * the viewer is involved. Costs one draw of an already painted view plus a small JPEG written on a background thread.
 */
object CoverCapture {
    /** Intent extra set by the home screen: the disk id of this document's cover. */
    const val EXTRA_KEY = "dokinote.coverKey"

    private val main = Handler(Looper.getMainLooper())

    fun schedule(view: View, key: String?) {
        if (key.isNullOrEmpty()) return
        attempt(view, key, 0)
    }

    private fun attempt(view: View, key: String, n: Int) {
        main.postDelayed({
            if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return@postDelayed
            val bmp = grab(view)
            if (bmp == null || looksEmpty(bmp)) {
                bmp?.recycle()
                if (n < 5) attempt(view, key, n + 1) // tiles may not have arrived yet
                return@postDelayed
            }
            val dir = File(view.context.cacheDir, "covers").apply { mkdirs() }
            Thread {
                try {
                    val tmp = File(dir, "$key.cap.tmp")
                    tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                    tmp.renameTo(File(dir, "$key.jpg"))
                    File(dir, "$key.bad").delete()
                } catch (_: Exception) {
                } finally {
                    bmp.recycle()
                }
            }.start()
        }, if (n == 0) 900L else 700L)
    }

    /** Saves an already painted picture (the first slide of a deck) as the document's preview. Main thread. */
    fun save(context: Context, key: String, source: Bitmap) {
        if (source.isRecycled || source.width <= 0) return
        val h = (source.height * TARGET_W.toFloat() / source.width).toInt().coerceAtLeast(1)
        val small = try {
            Bitmap.createScaledBitmap(source, TARGET_W, h, true)
        } catch (_: Throwable) {
            return
        }
        val dir = File(context.cacheDir, "covers").apply { mkdirs() }
        Thread {
            try {
                val tmp = File(dir, "$key.cap.tmp")
                tmp.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                tmp.renameTo(File(dir, "$key.jpg"))
                File(dir, "$key.bad").delete()
            } catch (_: Exception) {
            } finally {
                small.recycle()
            }
        }.start()
    }

    /** The top of the view at about 240 px wide, without the status line the viewer draws at the bottom. */
    private fun grab(view: View): Bitmap? = try {
        val inset = (view as? DocView)?.bottomInset ?: 20f
        val cropH = (view.height - inset - 24f).toInt().coerceAtLeast(1)
        val scale = TARGET_W.toFloat() / view.width
        val w = TARGET_W
        val h = (cropH * scale).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(scale, scale)
        c.clipRect(0, 0, view.width, cropH)
        view.draw(c)
        bmp
    } catch (_: Throwable) {
        null
    }

    /** True when the picture is one flat colour (nothing painted yet). */
    private fun looksEmpty(bmp: Bitmap): Boolean {
        val first = bmp.getPixel(bmp.width / 2, bmp.height / 2)
        var same = 0
        val n = 40
        for (i in 0 until n) {
            val x = (bmp.width - 1) * (i % 8) / 7
            val y = (bmp.height - 1) * (i / 8) / 4
            if (bmp.getPixel(x, y) == first) same++
        }
        return same == n
    }

    private const val TARGET_W = 240
}
