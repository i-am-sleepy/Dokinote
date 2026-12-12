package app.dokinote.office.home.data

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
 * Every Word / Slides / Sheets / PDF file on shared storage. The last result is cached and shown at once, then
 * replaced by a fresh walk of the file system (adapted from the PDF app's index). State is read by Compose.
 */
class FileIndex(private val ctx: Context) {
    var files by mutableStateOf<List<DocFile>>(emptyList())
        private set
    var scanning by mutableStateOf(false)
        private set

    private val cache = File(ctx.filesDir, "doc-index.tsv")
    private var cacheLoaded = false
    private val main = Handler(Looper.getMainLooper())
    private val exts = Kind.extensions

    /** Shows the saved list without scanning. */
    suspend fun loadCache() {
        if (cacheLoaded) return
        cacheLoaded = true
        val cached = withContext(Dispatchers.IO) { readCache() }
        if (files.isEmpty()) files = cached
    }

    suspend fun refresh() {
        if (scanning) return
        scanning = true
        try {
            loadCache()
            val progressive = files.isEmpty() // very first scan: show files as they are found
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

    /** Applies a change made by this app (rename, delete, new file) at once, without waiting for a scan. Main thread. */
    fun patch(change: (List<DocFile>) -> List<DocFile>) {
        val next = change(files)
        files = next
        Thread { writeCache(next) }.start()
    }

    private fun wanted(name: String): Boolean {
        if (name.startsWith(".") || name.startsWith("~$")) return false
        val dot = name.lastIndexOf('.')
        return dot > 0 && name.substring(dot + 1).lowercase() in exts
    }

    private fun scan(roots: List<String>, checkActive: () -> Unit, onPartial: (List<DocFile>) -> Unit): List<DocFile> {
        val out = LinkedHashMap<String, DocFile>()
        var lastPublish = SystemClock.uptimeMillis()
        for (root in roots) {
            // App-private folders are unreadable and slow. Android/media is kept (messenger documents live there).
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
                    if (wanted(name) && attrs.isRegularFile && attrs.size() > 0) {
                        val path = file.toString()
                        out[path] = DocFile(path, name, attrs.size(), attrs.lastModifiedTime().toMillis())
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

    private fun readCache(): List<DocFile> = try {
        if (!cache.exists()) emptyList() else cache.readLines().mapNotNull { line ->
            val p = line.split('\t', limit = 3)
            val size = p.getOrNull(0)?.toLongOrNull()
            val modified = p.getOrNull(1)?.toLongOrNull()
            val path = p.getOrNull(2)
            if (size == null || modified == null || path == null) null
            else DocFile(path, path.substringAfterLast('/'), size, modified)
        }.distinctBy { it.path }
    } catch (_: IOException) {
        emptyList()
    }

    @Synchronized
    private fun writeCache(list: List<DocFile>) {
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
