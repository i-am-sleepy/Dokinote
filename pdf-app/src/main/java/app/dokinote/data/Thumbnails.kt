package app.dokinote.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.dokinote.engine.CoverRenderer
import app.dokinote.engine.Hash
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import java.util.concurrent.LinkedBlockingDeque
import kotlin.concurrent.thread

sealed interface Cover {
    class Image(val bitmap: ImageBitmap) : Cover
    data object Locked : Cover
    data object Broken : Cover
}

/**
 * First-page previews: memory cache, disk cache, then MuPDF on two background threads. The newest request is
 * served first (what is on screen now) and requests that scroll away are dropped.
 */
class Thumbnails(context: Context) {
    private val dir = File(context.cacheDir, "covers").apply { mkdirs() }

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

    /** [stamp] changes when the file changes (its modification time), 0 if unknown. */
    fun cached(path: String, stamp: Long): Cover? = memory.get("$path|$stamp")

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
        val id = Hash.sha1Hex("$path|${file.length()}|${file.lastModified()}")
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
            val bmp = try {
                CoverRenderer.render(file, WIDTH, MAX_HEIGHT)
            } catch (_: Exception) {
                bad.createNewFile()
                return Cover.Broken
            }
            if (bmp == null) {
                File(dir, "$id.locked").createNewFile()
                return Cover.Locked
            }
            val tmp = File(dir, "$id.${Thread.currentThread().name}.tmp")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            tmp.renameTo(image)
            return Cover.Image(bmp.asImageBitmap())
        } finally {
            busy.delete()
        }
    }

    private companion object {
        const val WIDTH = 240
        const val MAX_HEIGHT = 340
    }
}
