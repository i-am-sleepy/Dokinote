package app.dokinote.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.dokinote.annot.Bookmark
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * The reader's bookmarks, per document ([DocRef.key]: the file path, or the Uri when there is none). They live in the app's
 * own storage (`bookmarks.json`), not in the PDF. Main thread only.
 */
class BookmarkStore(context: Context) {
    private val file = File(context.filesDir, "bookmarks.json")
    private val writer = Executors.newSingleThreadExecutor()

    private var all by mutableStateOf(load())

    /** The bookmarks of [key], in the reader's order. Reading it inside a composable makes that recompose when they change. */
    fun list(key: String): List<Bookmark> = all[key].orEmpty()

    fun set(key: String, list: List<Bookmark>) {
        val next = if (list.isEmpty()) all - key else all + (key to list)
        all = next
        writer.execute { write(next) }
    }

    /** A document was renamed or moved: its bookmarks follow it. */
    fun rekey(old: String, new: String) {
        val list = all[old] ?: return
        val next = (all - old) + (new to list)
        all = next
        writer.execute { write(next) }
    }

    /** A document was deleted: its bookmarks go too. */
    fun forget(key: String) {
        if (key !in all) return
        val next = all - key
        all = next
        writer.execute { write(next) }
    }

    private fun load(): Map<String, List<Bookmark>> = try {
        if (!file.exists()) emptyMap() else {
            val root = JSONObject(file.readText())
            val out = LinkedHashMap<String, List<Bookmark>>()
            for (k in root.keys()) {
                val a = root.getJSONArray(k)
                out[k] = (0 until a.length()).map { i ->
                    val o = a.getJSONObject(i)
                    Bookmark(o.getString("id"), o.optString("title"), o.optInt("page"), o.optLong("at"))
                }
            }
            out
        }
    } catch (_: Exception) {
        emptyMap()
    }

    private fun write(map: Map<String, List<Bookmark>>) {
        try {
            val root = JSONObject()
            for ((k, list) in map) {
                val a = JSONArray()
                for (b in list) a.put(JSONObject().put("id", b.id).put("title", b.title).put("page", b.page).put("at", b.created))
                root.put(k, a)
            }
            val tmp = File(file.path + ".tmp")
            tmp.writeText(root.toString())
            tmp.renameTo(file)
        } catch (_: Exception) {
        }
    }
}
