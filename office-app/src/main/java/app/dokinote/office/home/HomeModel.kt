package app.dokinote.office.home

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import app.dokinote.office.home.data.DocActions
import app.dokinote.office.home.data.DocFile
import app.dokinote.office.home.data.DocRef
import app.dokinote.office.home.data.Stores
import app.dokinote.office.home.data.Storage
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

sealed class Screen(val id: Int) {
    data object Home : Screen(0)
    class Folder(id: Int, val path: String) : Screen(id)
    class Settings(id: Int) : Screen(id)
}

/** State of the home screen: navigation, the shared stores, and the file changes made from the menus. */
class HomeModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val stores = Stores.get(app)
    val prefs = stores.prefs
    val recents = stores.recents
    val index = stores.index
    val covers = stores.covers
    val stars = stores.stars

    var hasAccess by mutableStateOf(Storage.hasAccess(app))
        private set

    /** Navigation back stack; never empty. */
    val stack = mutableStateListOf<Screen>(Screen.Home)

    private val scope = MainScope()
    private var nextId = 1
    private var lastScan = 0L

    init {
        // The saved list is on screen as soon as it is read, before any scan.
        scope.launch { index.loadCache() }
    }

    fun onResume() {
        val now = Storage.hasAccess(app)
        val gained = now && !hasAccess
        hasAccess = now
        covers.refresh() // previews saved by the viewer meanwhile
        if (now && (gained || lastScan == 0L || SystemClock.elapsedRealtime() - lastScan > RESCAN_MS)) refresh()
    }

    fun refresh() {
        if (!hasAccess) return
        lastScan = SystemClock.elapsedRealtime()
        scope.launch {
            index.refresh()
            recents.prune()
        }
    }

    fun openSettings() {
        if (stack.last() !is Screen.Settings) stack.add(Screen.Settings(nextId++))
    }

    fun openFolder(path: String) {
        val top = stack.last()
        if (top is Screen.Folder && top.path == path) return
        stack.add(Screen.Folder(nextId++, path))
    }

    fun replaceFolder(path: String) {
        if (stack.last() is Screen.Folder) stack[stack.lastIndex] = Screen.Folder(nextId++, path)
    }

    /** Returns false when there is nothing to go back to. */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        return true
    }

    /** [context] must be an Activity. */
    fun open(context: Context, ref: DocRef) {
        recents.opened(ref)
        DocActions.open(context, ref)
    }

    // ---------------------------------------------------------------- file changes

    /** @return an error message, or null when done */
    fun rename(file: File, base: String): String? {
        val r = DocActions.rename(file, base)
        val to = r.file ?: return r.error
        if (to != file) {
            val old = file.path
            index.patch { list -> list.map { if (it.path == old) DocFile(to.path, to.name, to.length(), to.lastModified()) else it } }
            recents.renamed(old, DocRef(to.name, path = to.path))
            stars.renamed(old, to.path)
        }
        return null
    }

    fun duplicate(file: File): String? {
        val r = DocActions.duplicate(file)
        val copy = r.file ?: return r.error
        index.patch { it + DocFile(copy.path, copy.name, copy.length(), copy.lastModified()) }
        return null
    }

    fun delete(file: File): Boolean {
        if (!DocActions.delete(file)) return false
        val p = file.path
        index.patch { list -> list.filter { it.path != p } }
        recents.remove(p)
        stars.remove(p)
        return true
    }

    /** Creates a blank Word document and opens it. [context] must be an Activity. */
    fun createBlank(context: Context, name: String) {
        val r = DocActions.createBlankDocx(context, name)
        val file = r.file
        if (file == null) {
            Toast.makeText(context, r.error ?: "Could not create the document", Toast.LENGTH_SHORT).show()
            return
        }
        index.patch { it + DocFile(file.path, file.name, file.length(), file.lastModified()) }
        open(context, DocRef(file.name, path = file.path))
    }

    override fun onCleared() {
        scope.cancel()
    }

    private companion object { const val RESCAN_MS = 20_000L }
}
