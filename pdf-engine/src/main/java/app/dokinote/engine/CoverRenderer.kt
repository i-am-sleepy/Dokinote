package app.dokinote.engine

import android.graphics.Bitmap
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import java.io.File
import kotlin.math.roundToInt

/** First-page preview for file lists. */
object CoverRenderer {
    /**
     * Blocking. Renders the top of page 1, [width] px wide and at most [maxHeight] px tall.
     * Returns null for password-protected files; throws when the file cannot be read.
     */
    fun render(file: File, width: Int, maxHeight: Int): Bitmap? {
        val d = Document.openDocument(file.absolutePath)
        try {
            if (d.needsPassword()) return null
            if (d.isReflowable()) d.layout(ReflowLayout.W, ReflowLayout.H, ReflowLayout.EM)
            val p = d.loadPage(0)
            try {
                val b = p.getBounds()
                val s = width / (b.x1 - b.x0)
                val height = ((b.y1 - b.y0) * s).roundToInt().coerceIn(1, maxHeight)
                val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val dev = AndroidDrawDevice(bmp, 0, 0)
                try {
                    p.run(dev, Matrix(s, 0f, 0f, s, -b.x0 * s, -b.y0 * s), null)
                    dev.close()
                } finally {
                    dev.destroy()
                }
                return bmp
            } finally {
                p.destroy()
            }
        } finally {
            d.destroy()
        }
    }
}
