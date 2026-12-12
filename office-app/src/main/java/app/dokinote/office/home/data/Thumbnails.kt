package app.dokinote.office.home.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import java.util.concurrent.LinkedBlockingDeque
import java.util.zip.ZipFile
import kotlin.concurrent.thread

sealed interface Cover {
    class Image(val bitmap: ImageBitmap) : Cover
    data object Locked : Cover
    data object Broken : Cover
}

/** Disk id of a document's cover; the viewer saves the first page it draws under the same id. */
fun coverId(file: File): String = sha1Hex("${file.path}|${file.length()}|${file.lastModified()}")

/**
 * Previews: memory cache, disk cache, then (in this order) a preview the file carries itself, the first PDF page
 * through Android's PdfRenderer, or a first page captured by the viewer when the document was opened.
 * The newest request is served first and requests that scroll away are dropped (same scheme as the PDF app).
 */
class Thumbnails(context: Context) {
    private val dir = File(context.cacheDir, "covers").apply { mkdirs() }

    /** Changes when covers may have appeared (for example after the viewer saved one); items reload. */
    var version by mutableIntStateOf(0)
        private set

    private val memory = object : LruCache<String, Cover>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Cover): Int =
            if (value is Cover.Image) value.bitmap.width * value.bitmap.height * 4 else 256
    }

    private class Task(val path: String, val key: String) {
        val result = CompletableDeferred<Cover>()
    }

    private val queue = LinkedBlockingDeque<Task>()

    init {
        repeat(2) { i ->
            thread(isDaemon = true, name = "cover-$i", priority = Thread.NORM_PRIORITY - 2) {
                while (true) {
                    val t = queue.takeFirst()
                    val cover = try {
                        memory.get(t.key) ?: produce(t.path)?.also { memory.put(t.key, it) } ?: Cover.Broken
                    } catch (_: Throwable) {
                        Cover.Broken
                    }
                    t.result.complete(cover)
                }
            }
        }
    }

    fun cached(path: String, stamp: Long): Cover? = memory.get("$path|$stamp")

    /** Forgets "no preview" answers so a cover saved meanwhile is found, and tells the screen. */
    fun refresh() {
        for (k in memory.snapshot().keys) if (memory.get(k) !is Cover.Image) memory.remove(k)
        version++
    }

    suspend fun load(path: String, stamp: Long): Cover {
        val key = "$path|$stamp"
        memory.get(key)?.let { return it }
        val task = Task(path, key)
        queue.offerFirst(task)
        try {
            return task.result.await()
        } finally {
            queue.remove(task)
        }
    }

    /** Null when the file cannot be read right now (not cached, so it is retried later). */
    private fun produce(path: String): Cover? {
        val file = File(path)
        if (!file.canRead()) return null
        val id = coverId(file)
        val image = File(dir, "$id.jpg")
        if (image.exists()) BitmapFactory.decodeFile(image.path)?.let { return Cover.Image(it.asImageBitmap()) }
        if (File(dir, "$id.locked").exists()) return Cover.Locked
        val bad = File(dir, "$id.bad")
        if (bad.exists()) return Cover.Broken

        // Crash guard: a file that took the process down twice is not rendered again.
        val busy = File(dir, "$id.busy")
        val tries = if (busy.exists()) busy.readText().toIntOrNull() ?: 0 else 0
        if (tries >= 2) return Cover.Broken
        busy.writeText((tries + 1).toString())
        try {
            val kind = Kind.ofName(file.name)
            val bmp: Bitmap? = try {
                when (kind) {
                    Kind.PDF -> renderPdf(file) ?: run { File(dir, "$id.locked").createNewFile(); return Cover.Locked }
                    null -> null
                    else -> embedded(file)
                }
            } catch (_: SecurityException) {
                File(dir, "$id.locked").createNewFile()
                return Cover.Locked
            } catch (_: Exception) {
                null
            }
            if (bmp == null) {
                // No preview inside the file: nothing is saved as an image, the viewer may save one when it is opened.
                if (kind != Kind.PDF) return Cover.Broken
                bad.createNewFile()
                return Cover.Broken
            }
            val tmp = File(dir, "$id.${Thread.currentThread().name}.tmp")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            tmp.renameTo(image)
            return Cover.Image(bmp.asImageBitmap())
        } finally {
            busy.delete()
        }
    }

    /** First page of a PDF through the platform renderer; null when it is password protected. */
    private fun renderPdf(file: File): Bitmap? {
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            val renderer = try {
                PdfRenderer(pfd)
            } catch (_: SecurityException) {
                return null
            }
            try {
                if (renderer.pageCount == 0) return null
                val page = renderer.openPage(0)
                try {
                    val h = (WIDTH.toFloat() * page.height / page.width).toInt().coerceIn(1, MAX_HEIGHT)
                    val bmp = Bitmap.createBitmap(WIDTH, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bmp
                } finally {
                    page.close()
                }
            } finally {
                renderer.close()
            }
        } finally {
            pfd.close()
        }
    }

    /** The small preview picture many Office files carry (Word, PowerPoint, Excel, OpenDocument). */
    private fun embedded(file: File): Bitmap? {
        val ext = file.extension.lowercase()
        if (ext !in ZIP_FORMATS) return null
        ZipFile(file).use { zip ->
            for (name in THUMB_ENTRIES) {
                val e = zip.getEntry(name) ?: continue
                if (e.size <= 0 || e.size > 4_000_000) continue
                val bytes = zip.getInputStream(e).use { it.readBytes() }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0) continue
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= WIDTH) sample *= 2
                val raw = BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample },
                ) ?: continue
                // Flatten onto white (some previews are transparent PNGs).
                val out = Bitmap.createBitmap(raw.width, raw.height, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                c.drawColor(Color.WHITE)
                c.drawBitmap(raw, 0f, 0f, null)
                return out
            }
        }
        return null
    }

    private companion object {
        const val WIDTH = 240
        const val MAX_HEIGHT = 340
        val ZIP_FORMATS = setOf("docx", "docm", "pptx", "pptm", "ppsx", "xlsx", "xlsm", "odt", "odp", "ods")
        val THUMB_ENTRIES = listOf(
            "docProps/thumbnail.jpeg", "docProps/thumbnail.jpg", "docProps/thumbnail.png", "Thumbnails/thumbnail.png",
        )
    }
}
