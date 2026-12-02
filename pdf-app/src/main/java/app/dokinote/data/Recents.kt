package app.dokinote.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** [page] and [offset] are the reading position: page index and fraction of that page above the top edge. */
data class Recent(val ref: DocRef, val page: Int, val offset: Float, val pageCount: Int, val openedAt: Long)

/** Recently opened documents with reading positions, newest first. Main thread only. */
class Recents(context: Context) {
    private val file = File(context.filesDir, "recents.json")
    private val writer = Executors.newSingleThreadExecutor()

    var items by mutableStateOf(load())
        private set

    fun find(key: String): Recent? = items.firstOrNull { it.ref.key == key }

    /** Moves the document to the front, keeping its reading position. */
    fun opened(ref: DocRef, pageCount: Int) {
        val old = find(ref.key)
        val page = (old?.page ?: 0).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        val entry = Recent(ref, page, old?.offset ?: 0f, pageCount, System.currentTimeMillis())
        update((listOf(entry) + items.filter { it.ref.key != ref.key }).take(LIMIT))
    }

    fun savePosition(key: String, page: Int, offset: Float) {
        val old = find(key) ?: return
        if (old.page == page && old.offset == offset) return
        update(items.map { if (it.ref.key == key) it.copy(page = page, offset = offset) else it })
    }

    fun remove(key: String) = update(items.filter { it.ref.key != key })

    /** Drops files that no longer exist. Only call when storage access is granted. */
    suspend fun prune() {
        val snapshot = items
        val gone = withContext(Dispatchers.IO) {
            snapshot.filter { r -> r.ref.path?.let { !File(it).exists() } == true }.map { it.ref.key }.toSet()
        }
        if (gone.isNotEmpty()) update(items.filter { it.ref.key !in gone })
    }

    private fun update(next: List<Recent>) {
        items = next
        writer.execute { write(next) }
    }

    private fun load(): List<Recent> = try {
        if (!file.exists()) emptyList() else {
            val a = JSONArray(file.readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Recent(
                    DocRef(
                        o.getString("name"),
                        path = o.optString("path").ifEmpty { null },
                        uri = o.optString("uri").ifEmpty { null },
                    ),
                    o.optInt("page"), o.optDouble("offset", 0.0).toFloat(), o.optInt("count"), o.optLong("at"),
                )
            }.distinctBy { it.ref.key }
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun write(list: List<Recent>) {
        try {
            val a = JSONArray()
            for (r in list) {
                a.put(
                    JSONObject()
                        .put("name", r.ref.name).put("path", r.ref.path ?: "").put("uri", r.ref.uri ?: "")
                        .put("page", r.page).put("offset", r.offset.toDouble())
                        .put("count", r.pageCount).put("at", r.openedAt)
                )
            }
            val tmp = File(file.path + ".tmp")
            tmp.writeText(a.toString())
            tmp.renameTo(file)
        } catch (_: Exception) {
        }
    }

    private companion object { const val LIMIT = 40 }
}
