package app.dokinote.ui.viewer

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.AppViewModel
import app.dokinote.ViewerModel
import app.dokinote.annot.PageHistory
import app.dokinote.annot.PagePlan
import app.dokinote.annot.PageRanges
import app.dokinote.annot.PageSlot
import app.dokinote.annot.PageSource
import app.dokinote.data.DocActions
import app.dokinote.data.DocNotes
import app.dokinote.data.DocRef
import app.dokinote.data.PageEdits
import app.dokinote.data.Storage
import app.dokinote.engine.DocSession
import app.dokinote.ui.Icons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.min

/** What the page grid is for right now. */
enum class PagesMode { BROWSE, EDIT, EXTRACT }

private sealed interface PDlg {
    /** Pages were changed and the person is leaving edit mode: apply, throw away, or keep editing. */
    object Leave : PDlg
    object MoveTo : PDlg
    class Blank(val at: Int) : PDlg
    class Pick(val file: File, val name: String, val count: Int, val at: Int) : PDlg
    class Made(val file: File, val pages: Int) : PDlg
}

/**
 * The pages of the PDF as a grid of pictures, in the manner of Xodo: browsing (tap a page to go there), editing (pick pages with
 * check boxes, turn, delete, drag to reorder, move to a place, undo and redo, add blank pages, pages of another PDF or pictures)
 * and extracting (pick pages by hand or by range and make a new PDF of them). Edits are made on a plan in memory
 * ([PagePlan], with undo and redo) and written into the PDF when edit mode ends (see [PageEdits]).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PagesScreen(
    vm: AppViewModel,
    model: ViewerModel,
    session: DocSession,
    notes: DocNotes,
    page: Int,
    start: PagesMode,
    onGo: (Int) -> Unit,
    onClose: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val context = LocalContext.current
    val uiScope = rememberCoroutineScope()
    val n = session.pageCount

    val isPdf by produceState<Boolean?>(null, session) {
        value = try {
            session.info().format?.startsWith("PDF") == true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    var mode by remember { mutableStateOf(PagesMode.BROWSE) }
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var columns by rememberSaveable { mutableIntStateOf(3) }
    var dialog by remember { mutableStateOf<PDlg?>(null) }
    var busy by remember { mutableStateOf(false) }

    // Pictures and PDFs picked to be added were copied into the cache for this visit; they go when it ends unused.
    DisposableEffect(Unit) { onDispose { if (!busy) PageEdits.clearImports(context) } }

    /** A refusal for the person; when it is because Dokinote has no all-files access, the settings screen for it opens too. */
    fun refuse(why: String) {
        onMessage(why)
        if (!Storage.hasAccess(context)) Storage.requestAllFiles(context)
    }
    var menu by remember { mutableStateOf(false) }
    var fab by remember { mutableStateOf(false) }
    var range by remember { mutableStateOf("") }
    var rangeBad by remember { mutableStateOf(false) }
    var keepText by remember { mutableStateOf(true) }

    var history by remember(session) { mutableStateOf(PageHistory(PagePlan.of(n))) }
    var rev by remember { mutableIntStateOf(0) }
    // The plan while a page is being dragged (it becomes a step of the history when the finger lets go).
    var held by remember { mutableStateOf<PagePlan?>(null) }
    val plan: PagePlan = held ?: remember(history, rev) { history.plan }
    val base = remember(session) { PagePlan.of(n) }
    val shown = if (mode == PagesMode.EDIT) plan else base
    val changed = !plan.isUntouched(n)

    val live = remember(shown) { shown.slots.mapTo(HashSet()) { it.id } }
    val picked: Set<Long> = remember(selected, live) { selected.filterTo(HashSet()) { it in live } }
    val bookmarks = vm.bookmarks.list(model.ref.key)
    val marked = remember(bookmarks) { bookmarks.mapTo(HashSet()) { it.page } }

    fun commit(next: PagePlan) {
        history.push(next)
        rev++
    }

    /** A copy of each picked page right after it; the copies become the picked pages (so they can be moved or turned at once). */
    fun duplicate() {
        val before = plan.slots.mapTo(HashSet()) { it.id }
        val next = plan.duplicate(picked)
        commit(next)
        selected = next.slots.map { it.id }.filterTo(HashSet()) { it !in before }
    }

    /** The new PDF always goes to the Dokinote folder, so only that folder must be usable (the PDF itself is only read). */
    fun whyNotExtract(): String? = when {
        isPdf != true -> "Only the pages of a PDF can be extracted."
        PageEdits.openFile(model) == null -> "This PDF has no file to take pages from."
        else -> Storage.prepareAppFolder().second
    }

    fun enter(m: PagesMode) {
        when (m) {
            PagesMode.BROWSE -> {
                mode = m
                selected = emptySet()
            }
            PagesMode.EDIT -> {
                val why = PageEdits.whyNot(vm, model, isPdf == true)
                if (why != null) refuse(why) else {
                    mode = m
                    selected = emptySet()
                }
            }
            PagesMode.EXTRACT -> {
                val why = whyNotExtract()
                if (why != null) refuse(why) else {
                    mode = m
                    selected = emptySet()
                    range = ""
                    rangeBad = false
                }
            }
        }
    }

    var started by remember { mutableStateOf(false) }
    LaunchedEffect(isPdf) {
        if (isPdf != null && !started) {
            started = true
            if (start != PagesMode.BROWSE) enter(start)
        }
    }

    fun leaveEdit() {
        if (changed) dialog = PDlg.Leave else enter(PagesMode.BROWSE)
    }

    fun discard() {
        dialog = null
        history = PageHistory(base)
        rev++
        enter(PagesMode.BROWSE)
    }

    fun applyPlan() {
        dialog = null
        busy = true
        PageEdits.start(vm, model, session, notes, plan, keepText, page) { msg ->
            busy = false
            if (msg != null) onMessage(msg)
        }
    }

    fun insertAt(): Int = picked.map { plan.indexOf(it) }.filter { it >= 0 }.maxOrNull()?.plus(1) ?: plan.size
    fun whereWords(at: Int): String = if (at >= plan.size) "at the end" else "after page $at"

    fun setPicked(ids: Set<Long>) {
        selected = ids
        range = PageRanges.format(ids.map { it.toInt() }.sorted())
        rangeBad = false
    }

    fun tap(slot: PageSlot) {
        when (mode) {
            PagesMode.BROWSE -> {
                val i = (slot.source as? PageSource.Original)?.index ?: return
                onGo(i)
                onClose()
            }
            PagesMode.EDIT -> selected = if (slot.id in picked) picked - slot.id else picked + slot.id
            PagesMode.EXTRACT -> setPicked(if (slot.id in picked) picked - slot.id else picked + slot.id)
        }
    }

    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            uiScope.launch {
                busy = true
                val file = withContext(Dispatchers.IO) { copyIn(context, uri, "pdf") }
                val count = if (file == null) 0 else session.thumbs.count(file)
                busy = false
                when {
                    file == null -> onMessage("That file could not be read.")
                    count < 0 -> onMessage("That PDF has a password, so its pages cannot be added.")
                    count == 0 -> onMessage("That file has no pages that can be read.")
                    else -> {
                        val at = insertAt()
                        dialog = PDlg.Pick(file, DocActions.refFor(context, uri).name, count, at)
                    }
                }
            }
        }
    }
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            uiScope.launch {
                busy = true
                val files = withContext(Dispatchers.IO) { uris.mapNotNull { copyIn(context, it, "img") } }
                busy = false
                if (files.isEmpty()) onMessage("Those pictures could not be read.") else {
                    commit(plan.insert(insertAt(), files.map { PageSource.FromImage(it.absolutePath) }))
                }
            }
        }
    }

    val gridState = rememberLazyGridState()
    val reorder = remember(gridState) {
        with(density) { GridReorder(gridState, uiScope, 72.dp.toPx(), 16.dp.toPx(), 900.dp.toPx()) }
    }
    SideEffect {
        reorder.order = { (held ?: history.plan).slots.map { it.id } }
        reorder.move = { a, b ->
            val cur = held ?: history.plan
            val t = cur.indexOf(b)
            if (t >= 0) held = cur.moveTo(setOf(a), t)
        }
        reorder.dropped = {
            held?.let { commit(it) }
            held = null
        }
    }
    LaunchedEffect(reorder.dragKey) { reorder.whileHeld() }

    BackHandler(true) {
        when {
            busy -> Unit
            mode == PagesMode.EDIT -> leaveEdit()
            mode == PagesMode.EXTRACT -> enter(PagesMode.BROWSE)
            else -> onClose()
        }
    }

    val title = when (mode) {
        PagesMode.BROWSE -> "Pages"
        PagesMode.EDIT -> if (picked.isEmpty()) "Edit" else "${picked.size} selected"
        PagesMode.EXTRACT -> if (picked.isEmpty()) "Extract pages" else "${picked.size} selected"
    }

    Surface(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }, color = colors.background) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(enabled = !busy, onClick = {
                            when (mode) {
                                PagesMode.EDIT -> leaveEdit()
                                PagesMode.EXTRACT -> enter(PagesMode.BROWSE)
                                PagesMode.BROWSE -> onClose()
                            }
                        }) { Icon(Icons.ArrowBack, "Back") }
                    },
                    actions = {
                        when (mode) {
                            PagesMode.BROWSE -> {
                                IconButton(enabled = !busy, onClick = { enter(PagesMode.EDIT) }) { Icon(Icons.Edit, "Edit pages") }
                                Box {
                                    IconButton(onClick = { menu = true }) { Icon(Icons.MoreVert, "Page options") }
                                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                        MenuRow(Icons.Edit, "Edit pages") { menu = false; enter(PagesMode.EDIT) }
                                        MenuRow(Icons.ContentCut, "Extract pages") { menu = false; enter(PagesMode.EXTRACT) }
                                        ColumnsRows(columns) { menu = false; columns = it }
                                    }
                                }
                            }
                            PagesMode.EDIT -> {
                                IconButton(enabled = history.canUndo && !busy, onClick = {
                                    history.undo()
                                    rev++
                                }) { Icon(Icons.Undo, "Undo") }
                                IconButton(enabled = history.canRedo && !busy, onClick = {
                                    history.redo()
                                    rev++
                                }) { Icon(Icons.Redo, "Redo") }
                                IconButton(enabled = picked.isNotEmpty() && !busy, onClick = { commit(plan.rotate(picked, 1)) }) {
                                    Icon(Icons.RotateRight, "Turn clockwise")
                                }
                                IconButton(enabled = picked.isNotEmpty() && picked.size < plan.size && !busy, onClick = {
                                    commit(plan.delete(picked))
                                    selected = emptySet()
                                }) { Icon(Icons.Delete, "Delete") }
                                Box {
                                    IconButton(onClick = { menu = true }) { Icon(Icons.MoreVert, "Page options") }
                                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                        MenuRow(Icons.CheckBox, "Select all") { menu = false; selected = live }
                                        MenuRow(Icons.CheckBoxBlank, "Select none") { menu = false; selected = emptySet() }
                                        if (picked.isNotEmpty()) MenuRow(Icons.ContentCopy, "Duplicate") { menu = false; duplicate() }
                                        if (picked.isNotEmpty()) MenuRow(Icons.FolderMove, "Move to…") { menu = false; dialog = PDlg.MoveTo }
                                        ColumnsRows(columns) { menu = false; columns = it }
                                    }
                                }
                            }
                            PagesMode.EXTRACT -> {
                                IconButton(onClick = { setPicked(base.slots.mapTo(HashSet()) { it.id }) }) { Icon(Icons.CheckBox, "Select all") }
                                IconButton(onClick = { setPicked(emptySet()) }) { Icon(Icons.CheckBoxBlank, "Select none") }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surfaceContainer),
                    windowInsets = WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                )

                if (mode == PagesMode.EXTRACT) {
                    RangeBar(
                        range = range, bad = rangeBad,
                        onChange = { text ->
                            range = text
                            val pages = PageRanges.parse(text, n)
                            if (pages == null) rangeBad = true else {
                                rangeBad = false
                                selected = pages.mapTo(HashSet()) { it.toLong() }
                            }
                        },
                        onPreset = { name ->
                            val pages = when (name) {
                                "All" -> PageRanges.parse("all", n)
                                "Odd" -> PageRanges.parse("odd", n)
                                "Even" -> PageRanges.parse("even", n)
                                "This page" -> listOf(page)
                                else -> emptyList()
                            }.orEmpty()
                            setPicked(pages.mapTo(HashSet()) { it.toLong() })
                        },
                    )
                }

                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val cellPx = with(density) { (maxWidth - 16.dp - 8.dp * (columns - 1)).toPx() / columns }
                    val thumbPx = (ceil(min(cellPx, 420f) / 32f) * 32f).toInt().coerceAtLeast(64)
                    val slots = shown.slots
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        state = gridState,
                        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = if (mode == PagesMode.EDIT) 96.dp else 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        userScrollEnabled = reorder.dragKey == null,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(slots, key = { _, s -> s.id }) { i, slot ->
                            val original = (slot.source as? PageSource.Original)?.index
                            PageCell(
                                session = session, slot = slot,
                                state = CellState(
                                    number = i + 1,
                                    selecting = mode != PagesMode.BROWSE,
                                    selected = slot.id in picked,
                                    current = original == page,
                                    bookmarked = original != null && mode != PagesMode.EDIT && original in marked,
                                ),
                                thumbPx = thumbPx,
                                reorder = if (mode == PagesMode.EDIT && !busy) reorder else null,
                                onClick = { tap(slot) },
                            )
                        }
                    }
                }

                if (mode == PagesMode.EXTRACT) {
                    Surface(color = colors.surfaceContainer) {
                        Button(
                            enabled = picked.isNotEmpty() && !busy,
                            onClick = {
                                val src = PageEdits.openFile(model) ?: return@Button
                                val pages = picked.map { it.toInt() }.sorted()
                                busy = true
                                uiScope.launch {
                                    try { notes.syncPdf() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
                                    val (made, why) = PageEdits.extract(vm, src, model.ref.name, pages)
                                    busy = false
                                    if (made != null) dialog = PDlg.Made(made, pages.size) else refuse(why ?: "Could not make the PDF.")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                                .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) { Text("EXTRACT (${picked.size})") }
                    }
                }
            }

            if (mode == PagesMode.EDIT) {
                Box(
                    Modifier.align(Alignment.BottomEnd)
                        .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .padding(16.dp),
                ) {
                    FloatingActionButton(onClick = { if (!busy) fab = true }) { Icon(Icons.Add, "Add pages") }
                    DropdownMenu(expanded = fab, onDismissRequest = { fab = false }) {
                        MenuRow(Icons.NoteAdd, "Blank page") {
                            fab = false
                            dialog = PDlg.Blank(insertAt())
                        }
                        MenuRow(Icons.PictureAsPdf, "Pages of another PDF") {
                            fab = false
                            pickPdf.launch("application/pdf")
                        }
                        MenuRow(Icons.Image, "From pictures") {
                            fab = false
                            pickImages.launch("image/*")
                        }
                    }
                }
            }

            when (val d = dialog) {
                null -> Unit
                PDlg.Leave -> LeaveDialog(
                    summary = plan.describe(n),
                    affected = PageEdits.affected(notes.extracts, plan.removed(n)),
                    keepText = keepText, onKeepText = { keepText = it },
                    onApply = { applyPlan() },
                    onDiscard = { discard() },
                    onDismiss = { dialog = null },
                )
                PDlg.MoveTo -> MoveToDialog(
                    count = picked.size, pages = plan.size,
                    onDismiss = { dialog = null },
                    onMove = { to ->
                        dialog = null
                        commit(plan.moveTo(picked, to - 1))
                    },
                )
                is PDlg.Blank -> AddPageDialog(
                    session = session,
                    current = (session.pageWidths.getOrElse(page) { 0f }).let { w ->
                        val h = session.pageHeights.getOrElse(page) { 0f }
                        if (w > 0f && h > 0f) w to h else (595.28f to 841.89f)
                    },
                    where = whereWords(d.at),
                    onDismiss = { dialog = null },
                    onAdd = { sources ->
                        dialog = null
                        commit(plan.insert(d.at, sources))
                    },
                )
                is PDlg.Pick -> ImportPicker(
                    session = session, file = d.file, name = d.name, count = d.count, where = whereWords(d.at),
                    onCancel = { dialog = null },
                    onAdd = { pages ->
                        dialog = null
                        commit(plan.insert(d.at, pages.map { PageSource.FromPdf(d.file.absolutePath, it) }))
                    },
                )
                is PDlg.Made -> AlertDialog(
                    onDismissRequest = { dialog = null },
                    title = { Text("PDF made") },
                    text = { Text("${d.pages} page${if (d.pages == 1) "" else "s"} saved in the Dokinote folder as ${d.file.name}.") },
                    confirmButton = {
                        TextButton(onClick = {
                            dialog = null
                            vm.open(DocRef(d.file.name, path = d.file.absolutePath))
                        }) { Text("OPEN") }
                    },
                    dismissButton = {
                        Row {
                            TextButton(onClick = { DocActions.share(context, d.file, d.file.name) }) { Text("SHARE") }
                            TextButton(onClick = { dialog = null }) { Text("CLOSE") }
                        }
                    },
                )
            }

            if (busy) {
                Box(
                    Modifier.fillMaxSize().background(colors.scrim.copy(alpha = 0.32f)).pointerInput(Unit) { detectTapGestures { } },
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator() }
            }
        }
    }
}

@Composable
private fun MenuRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(icon, null) }, onClick = onClick)
}

@Composable
private fun ColumnsRows(current: Int, onPick: (Int) -> Unit) {
    for (c in 2..4) {
        DropdownMenuItem(
            text = { Text("$c pages across") },
            leadingIcon = { Icon(if (c == current) Icons.Check else Icons.GridView, null) },
            onClick = { onPick(c) },
        )
    }
}

@Composable
private fun RangeBar(range: String, bad: Boolean, onChange: (String) -> Unit, onPreset: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        OutlinedTextField(
            value = range, onValueChange = onChange, singleLine = true, isError = bad,
            label = { Text("Page range") },
            placeholder = { Text("for example 1-5, 8, 11-") },
            supportingText = if (bad) ({ Text("Use page numbers, ranges like 3-7, and commas.") }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in listOf("All", "Odd", "Even", "This page", "None")) {
                FilterChip(selected = false, onClick = { onPreset(p) }, label = { Text(p) })
            }
        }
    }
}

@Composable
private fun LeaveDialog(
    summary: String, affected: Int, keepText: Boolean, onKeepText: (Boolean) -> Unit,
    onApply: () -> Unit, onDiscard: () -> Unit, onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Change the PDF?") },
        text = {
            Column {
                Text("$summary.", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "This changes the PDF file itself. Once you apply it there is no undo.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (affected > 0) {
                    Text(
                        "$affected extract${if (affected == 1) "" else "s"} or mark${if (affected == 1) " is" else "s are"} on pages you are deleting. What should happen to ${if (affected == 1) "it" else "them"}?",
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                    )
                    Choice("Keep their text in my notes", keepText) { onKeepText(true) }
                    Choice("Delete them too", !keepText) { onKeepText(false) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onApply) { Text("APPLY") } },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text("KEEP EDITING") }
                TextButton(onClick = onDiscard) { Text("DISCARD", color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

@Composable
private fun Choice(label: String, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = on, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun MoveToDialog(count: Int, pages: Int, onDismiss: () -> Unit, onMove: (Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    val to = text.toIntOrNull()?.takeIf { it in 1..pages }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move $count page${if (count == 1) "" else "s"}") },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { v -> text = v.filter { it.isDigit() }.take(5) },
                singleLine = true, isError = text.isNotEmpty() && to == null,
                label = { Text("To page number") },
                supportingText = { Text("1 to $pages. The pages will start at that number.") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        confirmButton = { TextButton(enabled = to != null, onClick = { to?.let(onMove) }) { Text("MOVE") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("CANCEL") } },
    )
}

/** The pages of another PDF as a grid to pick from; [onAdd] gets the picked pages (0-based, in order). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ImportPicker(
    session: DocSession, file: File, name: String, count: Int, where: String,
    onCancel: () -> Unit, onAdd: (List<Int>) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var picked by remember { mutableStateOf<Set<Int>>((0 until count).toSet()) }
    BackHandler(true) { onCancel() }
    Surface(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }, color = colors.background) {
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = {
                    Column {
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        Text("Pick pages to add $where", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    }
                },
                navigationIcon = { IconButton(onClick = onCancel) { Icon(Icons.Close, "Cancel") } },
                actions = {
                    IconButton(onClick = { picked = (0 until count).toSet() }) { Icon(Icons.CheckBox, "Select all") }
                    IconButton(onClick = { picked = emptySet() }) { Icon(Icons.CheckBoxBlank, "Select none") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surfaceContainer),
                windowInsets = WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                itemsIndexed((0 until count).toList(), key = { _, i -> i }) { _, i ->
                    PageCell(
                        session = session,
                        slot = PageSlot(i.toLong(), PageSource.FromPdf(file.absolutePath, i)),
                        state = CellState(number = i + 1, selecting = true, selected = i in picked, current = false, bookmarked = false),
                        thumbPx = 192, reorder = null,
                        onClick = { picked = if (i in picked) picked - i else picked + i },
                    )
                }
            }
            Surface(color = colors.surfaceContainer) {
                Button(
                    enabled = picked.isNotEmpty(),
                    onClick = { onAdd(picked.sorted()) },
                    modifier = Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) { Text("ADD (${picked.size})") }
            }
        }
    }
}

/** Copies what a picker returned into the app's cache so the PDF engine can read it as a file; null when it cannot be read. */
private fun copyIn(context: Context, uri: Uri, ext: String): File? {
    return try {
        val dir = File(context.cacheDir, "page-imports").apply { mkdirs() }
        val out = File(dir, "${UUID.randomUUID()}.$ext")
        val input = context.contentResolver.openInputStream(uri) ?: return null
        input.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
        out
    } catch (e: Exception) {
        null
    }
}
