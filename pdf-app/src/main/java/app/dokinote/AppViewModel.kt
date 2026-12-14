package app.dokinote

import android.app.Application
import app.dokinote.annot.OutlineRow
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import app.dokinote.data.DocActions
import app.dokinote.data.DocRef
import app.dokinote.data.Storage
import app.dokinote.data.Stores
import app.dokinote.engine.DocSession
import app.dokinote.engine.DocSource
import app.dokinote.engine.PasswordRequired
import app.dokinote.vault.VaultStore
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors

sealed interface DocState {
    data object Loading : DocState
    class Password(val wrong: Boolean) : DocState
    class Failed(val message: String) : DocState
    class Ready(val session: DocSession) : DocState
}

/** Where to scroll to once a document is open: [page] is 1-based, [ann] the extract to mark (annotation track). */
class Reveal(val page: Int, val ann: String?)

/** One open (or opening) document. Survives configuration changes with the view model. */
class ViewerModel(ref: DocRef) {
    /** What was asked to open; changes only when an edited copy of a PDF from another app is saved to the Dokinote folder. */
    var ref: DocRef = ref
    var reveal by mutableStateOf<Reveal?>(null)
    var state by mutableStateOf<DocState>(DocState.Loading)
    /** Reading position: page index and fraction of that page above the top edge. */
    var page by mutableIntStateOf(0)
    var offset = 0f
    /** How this document is remembered in recents (a real or cached file path); null until opened. */
    var stored: DocRef? = null
    var generation = 0
    var closed = false

    /** The outline as the reader has it (edits included); null until the outline screen first reads it. */
    var outlineRows by mutableStateOf<List<OutlineRow>?>(null)
    /** False when the file's outline cannot be edited in place (for example an entry could not be found again in the file). */
    var outlineEditable = true
    var outlineNextKey = 1L
    /** The outline as the file has it (to tell whether there is anything to write). */
    var outlineBase: List<OutlineRow>? = null
    /** True while an edited outline is being written into the PDF. */
    var outlineSaving by mutableStateOf(false)
}

sealed class Screen(val id: Int) {
    data object Home : Screen(0)
    class Folder(id: Int, val path: String) : Screen(id)
    class Settings(id: Int) : Screen(id)
    class Viewer(id: Int, val model: ViewerModel) : Screen(id)
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    val appContext: android.content.Context get() = app
    private val stores = Stores.get(app)
    val prefs = stores.prefs
    val recents = stores.recents
    val index = stores.index
    val covers = stores.covers
    val bookmarks = stores.bookmarks

    var hasAccess by mutableStateOf(Storage.hasAccess(app))
        private set

    /** Navigation back stack; never empty once the activity has started. */
    val stack = mutableStateListOf<Screen>(Screen.Home)

    /** Set after the activity has handled its first intent. */
    var started = false

    private val scope = MainScope()
    private val main = Handler(Looper.getMainLooper())
    private val loader = Executors.newCachedThreadPool()
    private var nextId = 1
    private var lastScan = 0L

    fun onResume() {
        val now = Storage.hasAccess(app)
        val gained = now && !hasAccess
        hasAccess = now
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

    fun open(ref: DocRef) {
        val top = stack.lastOrNull()
        if (top is Screen.Viewer) {
            if (top.model.ref.key == ref.key) return // double tap
            stack.removeAt(stack.lastIndex)
            dispose(top.model)
        }
        val model = ViewerModel(ref)
        stack.add(Screen.Viewer(nextId++, model))
        load(model, null)
    }

    /** A document sent by another app: show only the viewer, so Back returns to that app. */
    fun openExternal(uri: Uri) {
        openOnly(DocActions.refFor(app, uri))
    }

    private fun openOnly(ref: DocRef): ViewerModel {
        for (s in stack) if (s is Screen.Viewer) dispose(s.model)
        val model = ViewerModel(ref)
        stack.clear()
        stack.add(Screen.Viewer(nextId++, model))
        load(model, null)
        return model
    }

    /**
     * A link from an Obsidian note, dokinote://open?doc=<id>&page=<n>&ann=<id>: finds the PDF through the vault's
     * document record and opens it at the passage. Back returns to the app that sent the link.
     */
    fun openNoteLink(uri: Uri) {
        val doc = uri.getQueryParameter("doc")
        val page = uri.getQueryParameter("page")?.toIntOrNull() ?: 1
        val ann = uri.getQueryParameter("ann")
        val vault = prefs.vaultPath
        fun say(text: String) {
            main.post { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }
        }
        if (doc.isNullOrBlank()) return say("This link is incomplete.")
        if (vault.isBlank()) return say("Choose your Obsidian vault in Settings first, so the PDF can be found.")
        loader.execute {
            val record = runCatching { VaultStore(File(vault)).readDoc(doc) }.getOrNull()
            val file = record?.paths?.map { File(it) }?.firstOrNull { it.isFile && it.canRead() }
            main.post {
                if (file == null) {
                    Toast.makeText(
                        app, "Cannot find this PDF on this phone. Open it once from the file browser, then try again.",
                        Toast.LENGTH_LONG,
                    ).show()
                    return@post
                }
                val ref = DocRef(file.name, path = file.absolutePath)
                val current = currentDocument
                val model = if (current != null && current.ref.key == ref.key) current else openOnly(ref)
                model.reveal = Reveal(page, ann)
            }
        }
    }

    fun load(model: ViewerModel, password: String?) {
        model.state = DocState.Loading
        val generation = ++model.generation
        // A plain thread, not a cancellable coroutine: an opened session must always arrive so it can be closed.
        loader.execute {
            val result = runCatching {
                val path = model.ref.path
                val file = if (path != null) File(path)
                else DocSource.toLocal(app, Uri.parse(requireNotNull(model.ref.uri))).file
                require(file.isFile && file.canRead()) { "The file cannot be read. It may have been moved or deleted." }
                Pair(DocSession.open(file, password), DocRef(model.ref.name, path = file.absolutePath))
            }
            main.post { loaded(model, generation, password, result) }
        }
    }

    private fun loaded(
        model: ViewerModel, generation: Int, password: String?, result: Result<Pair<DocSession, DocRef>>,
    ) {
        val opened = result.getOrNull()
        if (model.closed || generation != model.generation) {
            opened?.first?.close()
            return
        }
        if (opened == null) {
            val failure = result.exceptionOrNull()
            model.state = if (failure is PasswordRequired) DocState.Password(wrong = password != null)
            else DocState.Failed(failure?.message ?: "This file could not be opened.")
            return
        }
        val (session, ref) = opened
        model.stored = ref
        recents.find(ref.key)?.let {
            model.page = it.page.coerceIn(0, session.pageCount - 1)
            model.offset = it.offset
        }
        recents.opened(ref, session.pageCount)
        model.state = DocState.Ready(session)
    }

    /**
     * The file of an open document was changed under it (its pages were edited): closes the old session and opens the file
     * again at [page]. What is cached about the old file (the outline the reader holds) is dropped.
     */
    fun reload(model: ViewerModel, page: Int) {
        (model.state as? DocState.Ready)?.session?.close()
        model.page = page
        model.offset = 0f
        model.outlineRows = null
        model.outlineBase = null
        model.outlineEditable = true
        model.outlineNextKey = 1L
        model.stored?.let { recents.savePosition(it.key, page, 0f) }
        load(model, null)
    }

    /** True when [file] is only the working copy of a PDF that came from another app (see [DocSource.isCached]). */
    fun isCacheCopy(file: File): Boolean = DocSource.isCached(app, file)

    /** Returns false when there is nothing to go back to. */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        val gone = stack.removeAt(stack.lastIndex)
        if (gone is Screen.Viewer) dispose(gone.model)
        return true
    }

    fun savePosition(model: ViewerModel) {
        val ref = model.stored ?: return
        recents.savePosition(ref.key, model.page, model.offset)
    }

    /** The document on screen, if any. */
    val currentDocument: ViewerModel? get() = (stack.lastOrNull() as? Screen.Viewer)?.model

    private fun dispose(model: ViewerModel) {
        savePosition(model)
        model.closed = true
        (model.state as? DocState.Ready)?.session?.close()
    }

    override fun onCleared() {
        for (s in stack) if (s is Screen.Viewer) dispose(s.model)
        scope.cancel()
        loader.shutdown()
    }

    private companion object { const val RESCAN_MS = 20_000L }
}
