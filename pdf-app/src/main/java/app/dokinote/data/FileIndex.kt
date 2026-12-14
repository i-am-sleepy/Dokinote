package app.dokinote.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.coroutineContext

/**
 * Every PDF on shared storage. The last result is cached and shown at once, then replaced by a fresh walk
 * of the file system. State is read by Compose; call [refresh] from the main thread.
 */
class FileIndex(private val ctx: Context) {
    var files by mutableStateOf<List<PdfFile>>(emptyList())
        private set
    var scanning by mutableStateOf(false)
        private set

    private val cache = File(ctx.filesDir, "pdf-index.tsv")
    private var cacheLoaded = false
    private val main = Handler(Looper.getMainLooper())

    suspend fun refresh() {
        if (scanning) return
        scanning = true
        try {
            if (!cacheLoaded) {
                cacheLoaded = true
                val cached = withContext(Dispatchers.IO) { readCache() }
                if (files.isEmpty()) files = cached
            }
            // On the very first scan show files as they are found.
            val progressive = files.isEmpty()
            val roots = Storage.roots(ctx)
            val found = withContext(Dispatchers.IO) {
                val scanContext = coroutineContext
                scan(roots, { scanContext.ensureActive() }) { partial ->
                    if (progressive) main.post { files = partial }
                }
            }
            files = found
            withContext(Dispatchers.IO) { writeCache(found) }
        } finally {
            scanning = false
        }
    }

    /** A PDF Dokinote just made: it shows in the browser at once, without waiting for the next scan. Main thread. */
    fun add(file: File) {
        val f = PdfFile(file.absolutePath, file.name, file.length(), file.lastModified())
        files = listOf(f) + files.filter { it.path != f.path }
    }

    private fun scan(roots: List<String>, checkActive: () -> Unit, onPartial: (List<PdfFile>) -> Unit): List<PdfFile> {
        val out = LinkedHashMap<String, PdfFile>()
        var lastPublish = SystemClock.uptimeMillis()
        for (root in roots) {
            // App-private folders: unreadable and slow. Android/media is kept (messenger documents live there).
            val skip = setOf("$root/Android/data", "$root/Android/obb")
            val visitor = object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    checkActive()
                    val s = dir.toString()
                    val hidden = s != root && dir.fileName?.toString()?.startsWith(".") == true
                    return if (hidden || s in skip) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val name = file.fileName?.toString() ?: return FileVisitResult.CONTINUE
                    if (name.endsWith(".pdf", ignoreCase = true) && !name.startsWith(".") &&
                        attrs.isRegularFile && attrs.size() > 0
                    ) {
                        val path = file.toString()
                        out[path] = PdfFile(path, name, attrs.size(), attrs.lastModifiedTime().toMillis())
                        val now = SystemClock.uptimeMillis()
                        if (now - lastPublish > 300) {
                            lastPublish = now
                            onPartial(ArrayList(out.values))
                        }
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult = FileVisitResult.CONTINUE
            }
            try {
                Files.walkFileTree(Paths.get(root), visitor)
            } catch (_: IOException) {
            } catch (_: SecurityException) {
            }
        }
        return ArrayList(out.values)
    }

    private fun readCache(): List<PdfFile> = try {
        if (!cache.exists()) emptyList() else cache.readLines().mapNotNull { line ->
            val p = line.split('\t', limit = 3)
            val size = p.getOrNull(0)?.toLongOrNull()
            val modified = p.getOrNull(1)?.toLongOrNull()
            val path = p.getOrNull(2)
            if (size == null || modified == null || path == null) null
            else PdfFile(path, path.substringAfterLast('/'), size, modified)
        }.distinctBy { it.path }
    } catch (_: IOException) {
        emptyList()
    }

    private fun writeCache(list: List<PdfFile>) {
        try {
            val tmp = File(cache.path + ".tmp")
            tmp.bufferedWriter().use { w ->
                for (f in list) if ('\n' !in f.path) w.write("${f.size}\t${f.modified}\t${f.path}\n")
            }
            tmp.renameTo(cache)
        } catch (_: IOException) {
        }
    }
}
