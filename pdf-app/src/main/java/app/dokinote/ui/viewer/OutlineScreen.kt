package app.dokinote.ui.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.dokinote.ViewerModel
import app.dokinote.annot.Bookmark
import app.dokinote.annot.BookmarkOps
import app.dokinote.annot.OutlineOps
import app.dokinote.annot.OutlineRow
import app.dokinote.annot.Place
import app.dokinote.data.BookmarkStore
import app.dokinote.data.OutlineWrite
import app.dokinote.engine.DocSession
import app.dokinote.engine.OutlineReader
import app.dokinote.engine.PdfMarks
import app.dokinote.engine.PdfOutline
import app.dokinote.ui.Icons
import app.dokinote.ui.Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Saves outside the screen's own lifetime: closing the screen (or the reader) must not lose an outline being written. */
private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/**
 * Writes the outline the reader holds in [model] into [file] when it differs from what the file has, then reads it back from the
 * file. Returns a sentence for the user when it could not be written (the outline then goes back to what the file has).
 * Call on the main thread; the file work runs on a background thread.
 */
private suspend fun saveOutline(model: ViewerModel, file: File): String? {
    val rows = model.outlineRows
    val base = model.outlineBase
    if (rows == null || rows == base) {
        model.outlineSaving = false
        return null
    }
    val message: String? = try {
        when (val result = withContext(Dispatchers.IO) { PdfOutline.apply(file, OutlineWrite.entriesOf(rows)) }) {
            is PdfMarks.Result.Done -> {
                val fresh = try {
                    withContext(Dispatchers.IO) { OutlineReader.readFile(file) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (fresh != null && fresh.size == rows.size) {
                    val next = OutlineWrite.rowsOf(fresh, model.outlineNextKey)
                    model.outlineNextKey += next.size
                    model.outlineBase = next
                    model.outlineRows = next
                } else {
                    // Written, but the file could not be read back: what the reader holds is what was written.
                    model.outlineBase = rows
                }
                null
            }
            is PdfMarks.Result.Skipped -> {
                model.outlineRows = base
                "The contents were not saved: ${result.why}"
            }
            is PdfMarks.Result.Failed -> {
                model.outlineRows = base
                "Could not save the contents: ${result.why}"
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        model.outlineRows = base
        "Could not save the contents: ${e.message}"
    } finally {
        model.outlineSaving = false
    }
    return message
}

private sealed interface Dlg {
    class AddEntry(val after: Long?) : Dlg
    class EditEntry(val key: Long) : Dlg
    class MoveEntries(val keys: Set<Long>) : Dlg
    class DeleteEntries(val keys: Set<Long>) : Dlg
    object AddMark : Dlg
    class EditMark(val id: String) : Dlg
    class DeleteMarks(val ids: Set<String>) : Dlg
}

private class BarAction(val icon: ImageVector, val label: String, val enabled: Boolean, val onClick: () -> Unit)

/**
 * The contents of the PDF (its outline) and the reader's bookmarks, on one full-screen page with two tabs, in the manner of
 * Xodo: collapsible entries, search, and an edit mode (select, add, edit, move, delete, drag to reorder). Outline edits are
 * kept in memory ([ViewerModel.outlineRows]) and written into the PDF when edit mode ends; bookmarks are the app's own and are
 * saved at once.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun OutlineScreen(
    model: ViewerModel,
    session: DocSession,
    store: BookmarkStore,
    page: Int,
    pages: Int,
    startOnBookmarks: Boolean,
    onGo: (page: Int, y: Float) -> Unit,
    onClose: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val uiScope = rememberCoroutineScope()
    val docKey = model.ref.key
    val outlineContext = androidx.compose.ui.platform.LocalContext.current
    // The cached working copy of a PDF from another app is not a file to write the contents into.
    val path = model.ref.path?.takeIf { !app.dokinote.engine.DocSource.isCached(outlineContext, File(it)) }
    val file = session.file

    // The outline is read once per document; later visits see the reader's copy (with edits).
    LaunchedEffect(model) {
        if (model.outlineRows == null) {
            val items = try {
                session.outline()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            model.outlineEditable = OutlineWrite.editable(items)
            val loaded = OutlineWrite.rowsOf(items, model.outlineNextKey)
            model.outlineNextKey += loaded.size
            model.outlineBase = loaded
            model.outlineRows = loaded
        }
    }
    val isPdf by produceState(false, session) {
        value = try {
            session.info().format?.startsWith("PDF") == true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    val rows = model.outlineRows
    val list = rows ?: emptyList()
    val marks = store.list(docKey)

    var tab by remember { mutableIntStateOf(if (startOnBookmarks) 0 else 1) }
    var editing by remember { mutableStateOf(false) }
    var editingMarks by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var collapsed by remember { mutableStateOf<Set<Long>?>(null) }
    var picked by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var pickedMarks by remember { mutableStateOf<Set<String>>(emptySet()) }
    var dialog by remember { mutableStateOf<Dlg?>(null) }
    var reveal by remember { mutableStateOf<Long?>(null) }

    // Start with everything closed except the way down to where the reader is.
    LaunchedEffect(rows != null) {
        val r = rows
        if (r != null && collapsed == null) {
            val keep = HashSet<Long>()
            var i = OutlineOps.current(r, page)
            while (i >= 0) {
                i = OutlineOps.parent(r, i)
                if (i >= 0) keep.add(r[i].key)
            }
            collapsed = OutlineOps.parents(r) - keep
        }
    }
    val col = collapsed ?: emptySet()

    val outlineState = rememberLazyListState()
    val marksState = rememberLazyListState()
    val reorder = remember(outlineState) {
        with(density) { ListReorder<Long>(outlineState, uiScope, 56.dp.toPx(), 16.dp.toPx(), 44.dp.toPx(), 420.dp.toPx()) }
    }
    val marksReorder = remember(marksState) {
        with(density) { ListReorder<String>(marksState, uiScope, 56.dp.toPx(), 16.dp.toPx(), 44.dp.toPx(), 420.dp.toPx()) }
    }
    SideEffect {
        reorder.neighbour = { k, down -> OutlineOps.sibling(model.outlineRows.orEmpty(), k, down) }
        reorder.move = { k, down -> model.outlineRows?.let { model.outlineRows = OutlineOps.swap(it, k, down) } }
        reorder.order = {
            val now = model.outlineRows.orEmpty()
            OutlineOps.visible(now, collapsed ?: emptySet(), reorder.dragKey).map { now[it].key }
        }
        marksReorder.neighbour = { k, down -> BookmarkOps.neighbour(store.list(docKey), k, down) }
        marksReorder.move = { k, down -> store.set(docKey, BookmarkOps.swap(store.list(docKey), k, down)) }
        marksReorder.order = { store.list(docKey).map { it.id } }
    }
    LaunchedEffect(reorder.dragKey) { reorder.whileHeld() }
    LaunchedEffect(marksReorder.dragKey) { marksReorder.whileHeld() }

    val current = if (rows == null) -1 else OutlineOps.current(list, page)
    val results = searching && query.isNotBlank()
    val shown: List<Int> = if (results) OutlineOps.search(list, query) else OutlineOps.visible(list, col, reorder.dragKey)
    val shownMarks: List<Bookmark> = if (results) {
        val q = query.trim()
        marks.filter { it.label().contains(q, ignoreCase = true) || "${it.page + 1}" == q }
    } else marks

    // Scroll to the section the reader is in (once), and to an entry just added or moved.
    var scrolledToCurrent by remember { mutableStateOf(false) }
    LaunchedEffect(collapsed != null, rows != null) {
        if (collapsed != null && rows != null && !scrolledToCurrent) {
            scrolledToCurrent = true
            val at = shown.indexOf(current)
            if (at > 2) outlineState.scrollToItem(at - 2)
        }
    }
    LaunchedEffect(reveal, shown) {
        val k = reveal ?: return@LaunchedEffect
        val at = shown.indexOfFirst { list[it].key == k }
        if (at >= 0) {
            reveal = null
            outlineState.animateScrollToItem((at - 2).coerceAtLeast(0))
        }
    }

    // Why the outline cannot be edited right now (null when it can).
    val why: String? = when {
        model.outlineSaving -> "Saving the contents. Try again in a moment."
        path == null -> "This PDF was opened from another app, so its contents cannot be saved into it. Open it from a folder to edit them."
        !isPdf -> "Only the contents of a PDF can be edited."
        !File(path).canWrite() -> "This PDF is read-only, so its contents cannot be changed."
        !model.outlineEditable -> "The contents of this PDF are built in a way that cannot be edited here."
        else -> null
    }

    fun saveInBackground() {
        if (model.outlineRows != model.outlineBase && !model.outlineSaving) {
            model.outlineSaving = true
            writeScope.launch { saveOutline(model, file)?.let(onMessage) }
        }
    }

    fun finishOutline() {
        editing = false
        picked = emptySet()
        saveInBackground()
    }

    fun finishMarks() {
        editingMarks = false
        pickedMarks = emptySet()
    }

    // Edits not written yet (the screen goes away in edit mode, for example when the phone is turned) are not lost.
    DisposableEffect(model) {
        onDispose { saveInBackground() }
    }

    val editNow = if (tab == 1) editing else editingMarks
    fun leaveEdit() {
        if (tab == 1) finishOutline() else finishMarks()
    }

    BackHandler(true) {
        when {
            searching -> {
                searching = false
                query = ""
            }
            editNow -> leaveEdit()
            else -> onClose()
        }
    }

    val parents = remember(rows) { OutlineOps.parents(list) }
    val allClosed = parents.isNotEmpty() && parents.all { it in col }

    Surface(
        modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } },
        color = colors.background,
    ) {
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = {
                    if (searching) {
                        SearchField(query, { query = it }, if (tab == 1) "Search the contents" else "Search bookmarks")
                    } else {
                        val name = if (tab == 1) "Outline" else "Bookmarks"
                        Text(if (editNow) "Edit $name" else name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        when {
                            searching -> {
                                searching = false
                                query = ""
                            }
                            editNow -> leaveEdit()
                            else -> onClose()
                        }
                    }) { Icon(Icons.ArrowBack, "Back") }
                },
                actions = {
                    if (searching) {
                        if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Close, "Clear") }
                    } else if (editNow) {
                        TextButton(onClick = { leaveEdit() }) { Text("DONE") }
                    } else {
                        IconButton(onClick = { searching = true }) { Icon(Icons.Search, "Search") }
                        if (tab == 1 && parents.isNotEmpty()) {
                            IconButton(onClick = { collapsed = if (allClosed) emptySet() else parents }) {
                                Icon(if (allClosed) Icons.UnfoldMore else Icons.UnfoldLess, if (allClosed) "Open all" else "Close all")
                            }
                        }
                        TextButton(onClick = {
                            if (tab == 1) {
                                val reason = why
                                if (rows == null) return@TextButton
                                if (reason != null) onMessage(reason) else {
                                    editing = true
                                    picked = emptySet()
                                }
                            } else {
                                editingMarks = true
                                pickedMarks = emptySet()
                            }
                        }) { Text("EDIT") }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surfaceContainer),
                windowInsets = WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
            Row(Modifier.fillMaxWidth().background(colors.surfaceContainer)) {
                val tabsOn = !editing && !editingMarks
                TabItem(Icons.Bookmark, "Bookmarks", tab == 0, tabsOn) {
                    tab = 0
                    searching = false
                    query = ""
                }
                TabItem(Icons.Toc, "Outline", tab == 1, tabsOn) {
                    tab = 1
                    searching = false
                    query = ""
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (tab == 1) {
                    when {
                        rows == null || collapsed == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        list.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Message(
                                Icons.Toc, "No table of contents",
                                detail = if (editing) "Use Add to make the first entry." else "This document does not include one.",
                            )
                        }
                        shown.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Message(Icons.Search, "Nothing found")
                        }
                        else -> OutlineList(
                            rows = list, shown = shown, collapsed = col, current = current,
                            editing = editing, picked = picked, query = if (results) query else "",
                            reorder = reorder, state = outlineState,
                            onToggle = { k ->
                                val i = list.indexOfFirst { it.key == k }
                                if (k in col) {
                                    collapsed = col - k
                                } else {
                                    collapsed = col + k
                                    // Hidden rows cannot stay selected.
                                    if (i >= 0 && picked.isNotEmpty()) {
                                        val below = (i + 1 until OutlineOps.end(list, i)).map { list[it].key }.toSet()
                                        picked = picked - below
                                    }
                                }
                            },
                            onPick = { k -> picked = if (k in picked) picked - k else picked + k },
                            onOpen = { r ->
                                onGo(r.page, r.y)
                                onClose()
                            },
                        )
                    }
                } else {
                    when {
                        marks.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Message(
                                Icons.BookmarkBorder, "No bookmarks yet",
                                detail = "Tap the bookmark icon at the top of the reader to save the page you are on.",
                            )
                        }
                        shownMarks.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Message(Icons.Search, "Nothing found")
                        }
                        else -> MarksList(
                            shown = shownMarks, page = page, editing = editingMarks, picked = pickedMarks,
                            query = if (results) query else "", reorder = marksReorder, state = marksState,
                            onPick = { id -> pickedMarks = if (id in pickedMarks) pickedMarks - id else pickedMarks + id },
                            onOpen = { b ->
                                onGo(b.page, 0f)
                                onClose()
                            },
                        )
                    }
                }
                if (model.outlineSaving) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
            }

            if (tab == 1 && editing) {
                val one = picked.size == 1
                EditBar(
                    listOf(
                        BarAction(Icons.Add, "Add", true) { dialog = Dlg.AddEntry(if (one) picked.first() else null) },
                        BarAction(Icons.Edit, "Edit", one) { dialog = Dlg.EditEntry(picked.first()) },
                        BarAction(Icons.FolderMove, "Move", picked.isNotEmpty()) { dialog = Dlg.MoveEntries(picked) },
                        BarAction(Icons.Delete, "Delete", picked.isNotEmpty()) { dialog = Dlg.DeleteEntries(picked) },
                    ),
                )
            } else if (tab == 0 && editingMarks) {
                EditBar(
                    listOf(
                        BarAction(Icons.Add, "Add", true) { dialog = Dlg.AddMark },
                        BarAction(Icons.Edit, "Edit", pickedMarks.size == 1) { dialog = Dlg.EditMark(pickedMarks.first()) },
                        BarAction(Icons.Delete, "Delete", pickedMarks.isNotEmpty()) { dialog = Dlg.DeleteMarks(pickedMarks) },
                    ),
                )
            }
        }
    }

    when (val d = dialog) {
        null -> Unit
        is Dlg.AddEntry -> EntryDialog(
            heading = "Add to the contents", titleHint = "Title", titleRequired = true,
            title0 = "", page0 = page + 1, pages = pages, choosePlace = d.after != null,
            onDismiss = { dialog = null },
        ) { title, at, place ->
            dialog = null
            val k = model.outlineNextKey++
            model.outlineRows = OutlineOps.add(list, d.after, place, k, title, at)
            if (place == Place.INSIDE && d.after != null) collapsed = col - d.after
            picked = emptySet()
            reveal = k
        }
        is Dlg.EditEntry -> {
            val r = list.firstOrNull { it.key == d.key }
            if (r == null) dialog = null else EntryDialog(
                heading = "Edit entry", titleHint = "Title", titleRequired = true,
                title0 = r.title, page0 = (if (r.page >= 0) r.page else page) + 1, pages = pages, choosePlace = false,
                onDismiss = { dialog = null },
            ) { title, at, _ ->
                dialog = null
                model.outlineRows = OutlineOps.edit(list, d.key, title, at)
                picked = emptySet()
            }
        }
        is Dlg.MoveEntries -> MoveDialog(list, d.keys, onDismiss = { dialog = null }) { target ->
            dialog = null
            model.outlineRows = OutlineOps.moveInto(list, d.keys, target)
            if (target != null) collapsed = col - target
            reveal = OutlineOps.topmost(list, d.keys).firstOrNull()
            picked = emptySet()
        }
        is Dlg.DeleteEntries -> {
            val gone = list.size - OutlineOps.delete(list, d.keys).size
            val chosen = OutlineOps.topmost(list, d.keys).size
            ConfirmDelete(
                title = if (gone == 1) "Delete this entry?" else "Delete $gone entries?",
                detail = (if (gone > chosen) "The entries below the ones you chose go too. " else "") +
                    "The PDF is changed when you press DONE.",
                onDismiss = { dialog = null },
            ) {
                dialog = null
                model.outlineRows = OutlineOps.delete(list, d.keys)
                picked = emptySet()
            }
        }
        Dlg.AddMark -> EntryDialog(
            heading = "Add bookmark", titleHint = "Name (optional)", titleRequired = false,
            title0 = "", page0 = page + 1, pages = pages, choosePlace = false,
            onDismiss = { dialog = null },
        ) { title, at, _ ->
            dialog = null
            if (BookmarkOps.at(marks, at) != null) {
                onMessage("Page ${at + 1} already has a bookmark.")
            } else {
                store.set(docKey, BookmarkOps.add(marks, Bookmark(UUID.randomUUID().toString(), title, at, System.currentTimeMillis())))
            }
        }
        is Dlg.EditMark -> {
            val b = marks.firstOrNull { it.id == d.id }
            if (b == null) dialog = null else EntryDialog(
                heading = "Edit bookmark", titleHint = "Name (optional)", titleRequired = false,
                title0 = b.title, page0 = b.page + 1, pages = pages, choosePlace = false,
                onDismiss = { dialog = null },
            ) { title, at, _ ->
                dialog = null
                if (at == b.page) {
                    store.set(docKey, BookmarkOps.rename(marks, b.id, title))
                } else if (BookmarkOps.at(marks, at) != null) {
                    onMessage("Page ${at + 1} already has a bookmark.")
                } else {
                    val without = BookmarkOps.remove(marks, setOf(b.id))
                    store.set(docKey, BookmarkOps.add(without, b.copy(title = title, page = at)))
                }
                pickedMarks = emptySet()
            }
        }
        is Dlg.DeleteMarks -> ConfirmDelete(
            title = if (d.ids.size == 1) "Delete this bookmark?" else "Delete ${d.ids.size} bookmarks?",
            detail = "The pages stay in the PDF.",
            onDismiss = { dialog = null },
        ) {
            dialog = null
            store.set(docKey, BookmarkOps.remove(marks, d.ids))
            pickedMarks = emptySet()
        }
    }
}

@Composable
private fun RowScope.TabItem(icon: ImageVector, label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.weight(1f).clickable(enabled = enabled, onClick = onClick)) {
        Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = if (selected) colors.primary else colors.onSurfaceVariant)
        }
        Box(Modifier.fillMaxWidth().height(3.dp).background(if (selected) colors.primary else Color.Transparent))
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit, hint: String) {
    val colors = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        if (query.isEmpty()) Text(hint, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
        BasicTextField(
            value = query, onValueChange = onChange, singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditBar(actions: List<BarAction>) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            for (a in actions) {
                val tint = if (a.enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.38f)
                Column(
                    Modifier.clickable(enabled = a.enabled, onClick = a.onClick).padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(a.icon, null, tint = tint)
                    Text(a.label, style = MaterialTheme.typography.labelSmall, color = tint)
                }
            }
        }
    }
}

/** [text] with the parts that match [query] in bold on a tinted background. */
private fun highlight(text: String, query: String, tint: Color): AnnotatedString = buildAnnotatedString {
    val needle = query.trim()
    if (needle.isEmpty()) {
        append(text)
    } else {
        var from = 0
        while (true) {
            val at = text.indexOf(needle, from, ignoreCase = true)
            if (at < 0) break
            append(text.substring(from, at))
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, background = tint)) { append(text.substring(at, at + needle.length)) }
            from = at + needle.length
        }
        append(text.substring(from))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OutlineList(
    rows: List<OutlineRow>,
    shown: List<Int>,
    collapsed: Set<Long>,
    current: Int,
    editing: Boolean,
    picked: Set<Long>,
    query: String,
    reorder: ListReorder<Long>,
    state: LazyListState,
    onToggle: (Long) -> Unit,
    onPick: (Long) -> Unit,
    onOpen: (OutlineRow) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val results = query.isNotBlank()
    LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        items(count = shown.size, key = { rows[shown[it]].key }) { n ->
            val i = shown[n]
            val r = rows[i]
            PinWhileHeld(reorder, r.key)
            val floating = reorder.floating(r.key)
            val held = reorder.dragKey == r.key
            val kids = !results && OutlineOps.hasChildren(rows, i)
            val open = r.key !in collapsed
            val chosen = r.key in picked
            val here = !editing && i == current
            val bg = when {
                held -> colors.surfaceContainerHighest
                chosen -> colors.secondaryContainer
                here -> colors.secondaryContainer.copy(alpha = 0.6f)
                else -> Color.Transparent
            }
            val move = if (floating) {
                Modifier.zIndex(1f).graphicsLayer { translationY = reorder.translation(r.key) }
            } else {
                Modifier.animateItem(fadeInSpec = null, placementSpec = tween(160), fadeOutSpec = null)
            }
            val indent = if (results) 8 else 4 + minOf(r.level, 8) * 14
            Row(
                move.fillMaxWidth().background(bg)
                    .clickable(enabled = !floating && (editing || r.page >= 0)) { if (editing) onPick(r.key) else onOpen(r) }
                    .heightIn(min = 52.dp)
                    .padding(start = indent.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!results) {
                    Box(Modifier.size(36.dp).clickable(enabled = kids) { onToggle(r.key) }, contentAlignment = Alignment.Center) {
                        if (kids) {
                            Icon(
                                Icons.ChevronRight, if (open) "Close" else "Open",
                                Modifier.rotate(if (open) 90f else 0f), tint = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (editing) {
                    Icon(
                        if (chosen) Icons.CheckBox else Icons.CheckBoxBlank, null,
                        Modifier.padding(end = 8.dp), tint = if (chosen) colors.primary else colors.onSurfaceVariant,
                    )
                }
                Text(
                    highlight(r.title.ifBlank { "(no title)" }, query, colors.tertiaryContainer),
                    Modifier.weight(1f).padding(vertical = 10.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (here) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (editing) {
                    DragHandle(Modifier.pointerInput(r.key) {
                        detectDragGestures(
                            onDragStart = { at -> reorder.start(r.key, at) },
                            onDrag = { change, amount ->
                                change.consume()
                                reorder.drag(amount.y)
                            },
                            onDragEnd = { reorder.end() },
                            onDragCancel = { reorder.end() },
                        )
                    })
                } else if (r.page >= 0) {
                    Text(
                        "${r.page + 1}", Modifier.padding(horizontal = 12.dp),
                        style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MarksList(
    shown: List<Bookmark>,
    page: Int,
    editing: Boolean,
    picked: Set<String>,
    query: String,
    reorder: ListReorder<String>,
    state: LazyListState,
    onPick: (String) -> Unit,
    onOpen: (Bookmark) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        items(count = shown.size, key = { shown[it].id }) { n ->
            val b = shown[n]
            PinWhileHeld(reorder, b.id)
            val floating = reorder.floating(b.id)
            val held = reorder.dragKey == b.id
            val chosen = b.id in picked
            val here = !editing && b.page == page
            val bg = when {
                held -> colors.surfaceContainerHighest
                chosen -> colors.secondaryContainer
                here -> colors.secondaryContainer.copy(alpha = 0.6f)
                else -> Color.Transparent
            }
            val move = if (floating) {
                Modifier.zIndex(1f).graphicsLayer { translationY = reorder.translation(b.id) }
            } else {
                Modifier.animateItem(fadeInSpec = null, placementSpec = tween(160), fadeOutSpec = null)
            }
            Row(
                move.fillMaxWidth().background(bg)
                    .clickable(enabled = !floating) { if (editing) onPick(b.id) else onOpen(b) }
                    .heightIn(min = 52.dp)
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (editing) {
                    Icon(
                        if (chosen) Icons.CheckBox else Icons.CheckBoxBlank, null,
                        Modifier.padding(end = 12.dp), tint = if (chosen) colors.primary else colors.onSurfaceVariant,
                    )
                } else {
                    Icon(Icons.Bookmark, null, Modifier.padding(end = 12.dp), tint = colors.primary)
                }
                Text(
                    highlight(b.label(), query, colors.tertiaryContainer),
                    Modifier.weight(1f).padding(vertical = 10.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (here) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (editing) {
                    DragHandle(Modifier.pointerInput(b.id) {
                        detectDragGestures(
                            onDragStart = { at -> reorder.start(b.id, at) },
                            onDrag = { change, amount ->
                                change.consume()
                                reorder.drag(amount.y)
                            },
                            onDragEnd = { reorder.end() },
                            onDragCancel = { reorder.end() },
                        )
                    })
                } else if (b.title.isNotBlank()) {
                    Text(
                        "${b.page + 1}", Modifier.padding(horizontal = 12.dp),
                        style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun DragHandle(modifier: Modifier) {
    Box(modifier.size(44.dp), contentAlignment = Alignment.Center) {
        Icon(Icons.DragHandle, "Hold and drag to move", tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EntryDialog(
    heading: String,
    titleHint: String,
    titleRequired: Boolean,
    title0: String,
    page0: Int,
    pages: Int,
    choosePlace: Boolean,
    onDismiss: () -> Unit,
    onSave: (title: String, page: Int, place: Place) -> Unit,
) {
    var title by remember { mutableStateOf(title0) }
    var pageText by remember { mutableStateOf(page0.coerceIn(1, pages.coerceAtLeast(1)).toString()) }
    var place by remember { mutableStateOf(Place.AFTER) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val number = pageText.toIntOrNull()
    val pageOk = number != null && number in 1..pages
    val cleaned = title.replace(Regex("\\s+"), " ").trim()
    val ok = pageOk && (cleaned.isNotEmpty() || !titleRequired)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(heading) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title, onValueChange = { title = it }, label = { Text(titleHint) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                OutlinedTextField(
                    value = pageText, onValueChange = { pageText = it.filter(Char::isDigit).take(6) },
                    label = { Text("Page (1 to $pages)") }, singleLine = true,
                    isError = pageText.isNotEmpty() && !pageOk,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (choosePlace) {
                    PlaceChoice("After the selected entry", place == Place.AFTER) { place = Place.AFTER }
                    PlaceChoice("Inside the selected entry", place == Place.INSIDE) { place = Place.INSIDE }
                }
            }
        },
        confirmButton = { TextButton(enabled = ok, onClick = { onSave(cleaned, (number ?: 1) - 1, place) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PlaceChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Text(label, Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp))
    }
}

@Composable
private fun MoveDialog(rows: List<OutlineRow>, keys: Set<Long>, onDismiss: () -> Unit, onPick: (Long?) -> Unit) {
    // The selected entries and everything below them cannot be chosen: an entry cannot move into itself.
    val blocked = remember(rows, keys) {
        val out = HashSet<Long>()
        var i = 0
        while (i < rows.size) {
            if (rows[i].key in keys) {
                val e = OutlineOps.end(rows, i)
                for (j in i until e) out.add(rows[j].key)
                i = e
            } else i++
        }
        out
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (keys.size == 1) "Move the entry into" else "Move ${keys.size} entries into") },
        text = {
            Column {
                Text(
                    "They become the last entries inside the one you pick.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    item(key = "top") { MoveRow("Top level", 0) { onPick(null) } }
                    items(count = rows.size, key = { rows[it].key }) { i ->
                        val r = rows[i]
                        if (r.key !in blocked) MoveRow(r.title.ifBlank { "(no title)" }, r.level + 1) { onPick(r.key) }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun MoveRow(title: String, level: Int, onClick: () -> Unit) {
    Text(
        title,
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(start = (8 + minOf(level, 8) * 14).dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ConfirmDelete(title: String, detail: String, onDismiss: () -> Unit, onYes: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(detail) },
        confirmButton = { TextButton(onClick = onYes) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
