package app.dokinote.ui.viewer

import android.graphics.RectF
import android.app.Activity
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import java.util.UUID
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import app.dokinote.annot.Annotation
import app.dokinote.annot.Bookmark
import app.dokinote.annot.BookmarkOps
import app.dokinote.annot.Ids
import app.dokinote.annot.Marks
import app.dokinote.annot.Merge
import app.dokinote.data.LiveMark
import app.dokinote.data.LiveMirror
import app.dokinote.data.LiveSnap
import app.dokinote.data.SelectionData
import app.dokinote.data.DocNotes
import app.dokinote.data.NoteTarget
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.dokinote.AppViewModel
import app.dokinote.DocState
import app.dokinote.ViewerModel
import app.dokinote.data.DocActions
import app.dokinote.data.PageTheme
import app.dokinote.data.ScrollMode
import app.dokinote.engine.DocSession
import app.dokinote.engine.SearchHit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Panel { NONE, CONTENTS, BOOKMARKS, OPTIONS, JUMP, DETAILS, PAGES, EDIT_PAGES, EXTRACT_PAGES }

/** In-document search state; the search itself runs in [Reader]. */
class SearchState {
    var open by mutableStateOf(false)
    var query by mutableStateOf("")
    var hits by mutableStateOf<List<SearchHit>>(emptyList())
    var active by mutableStateOf<SearchHit?>(null)
    var running by mutableStateOf(false)
    var finished by mutableStateOf(false)
}

private const val MAX_HITS = 1000

@Composable
fun ViewerScreen(vm: AppViewModel, model: ViewerModel, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when (val state = model.state) {
            DocState.Loading -> LoadingPane(model.ref.name, onBack)
            is DocState.Password -> PasswordPane(model.ref.name, state.wrong, { vm.load(model, it) }, onBack)
            is DocState.Failed -> FailedPane(model.ref.name, state.message, onBack)
            is DocState.Ready -> key(state.session) { Reader(vm, model, state.session, onBack) }
        }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

@Composable
private fun Reader(vm: AppViewModel, model: ViewerModel, session: DocSession, onBack: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val prefs = vm.prefs
    val scope = rememberCoroutineScope()
    val pages = session.pageCount

    var view by remember { mutableStateOf<DocumentView?>(null) }
    var chrome by rememberSaveable { mutableStateOf(true) }
    var page by remember { mutableIntStateOf(model.page) }
    var panel by remember { mutableStateOf(Panel.NONE) }
    var topHeight by remember { mutableIntStateOf(0) }
    var bottomHeight by remember { mutableIntStateOf(0) }
    var linkToOpen by remember { mutableStateOf<String?>(null) }
    var selecting by remember { mutableStateOf(false) }
    // Where the selected text is on screen (null while a handle is dragged); the menu beside it follows.
    val selBox = remember { mutableStateOf<RectF?>(null) }
    val dropHint = remember { mutableStateOf(false) }
    val boxShown by remember { derivedStateOf { selBox.value != null } }
    val search = remember { SearchState() }

    // Notes: extracts of this document, the vault folder, and the Extract sheet.
    val notes = remember(session) { DocNotes(session, model.ref.name, model.ref.path ?: model.stored?.path, prefs) }
    LaunchedEffect(notes, prefs.vaultPath) {
        notes.refresh()
        notes.importExternal() // marks other apps put into the PDF become editable marks (once, in the background)
    }
    LaunchedEffect(notes.importMessage) { notes.importMessage?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }
    var extractSel by remember { mutableStateOf<SelectionData?>(null) }
    var pickingVault by remember { mutableStateOf(false) }
    // Dotted marks for plain extracts (switchable); marks (highlight, underline, ...) are always painted and tappable.
    val tappable = remember(notes.extracts, prefs.showMarks) {
        if (prefs.showMarks) notes.extracts else notes.extracts.filter { it.mark.isNotEmpty() }
    }
    // A passage over a page break has a part on each of its pages, all with the same id (tapping any of them finds it).
    val marks = remember(tappable) { tappable.flatMap { a -> a.anchor!!.spans.map { it.page - 1 to it.quads } }.groupBy({ it.first }, { it.second }) }
    val markIds = remember(tappable) { tappable.flatMap { a -> a.anchor!!.spans.map { it.page - 1 to a.id } }.groupBy({ it.first }, { it.second }) }
    val markup = remember(notes.extracts) {
        notes.extracts.filter { it.mark in Marks.types }
            .flatMap { a ->
                a.anchor!!.spans.map { sp ->
                    sp.page - 1 to DocumentView.MarkDraw(a.mark, Marks.rgb(a.color), Marks.tight(sp.quads), Marks.opacityOf(a), a.id)
                }
            }
            .groupBy({ it.first }, { it.second })
    }
    val quiet = remember(notes.extracts) { notes.extracts.filter { it.mark in Marks.types }.mapTo(HashSet<String>()) { it.id } }
    // Tap on a dotted passage: a card over the page with its text and actions (the passage stays lit).
    var passageIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var passageAt by remember { mutableIntStateOf(0) }
    var passageTop by remember { mutableStateOf(false) }
    var deletingPassage by remember { mutableStateOf<Annotation?>(null) }
    var editingPassage by remember { mutableStateOf<Annotation?>(null) }
    var noteFocus by remember { mutableStateOf("") }
    val passages = passageIds.mapNotNull { id -> notes.extracts.firstOrNull { it.id == id } }
    val density = LocalDensity.current
    fun report(r: Result<String>) {
        r.onSuccess { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(context, "Could not change the notes: ${it.message}", Toast.LENGTH_LONG).show() }
    }

    // A link from a note asked to show a passage: scroll to its page, then mark the passage once its record is loaded.
    val reveal = model.reveal
    LaunchedEffect(reveal, view) {
        val v = view
        if (reveal == null || v == null) return@LaunchedEffect
        v.goToPage((reveal.page - 1).coerceIn(0, pages - 1))
        val target = reveal.ann
        if (target != null) {
            val ann = withTimeoutOrNull(4000) {
                snapshotFlow { notes.extracts.firstOrNull { it.id == target } }.filterNotNull().first()
            }
            val a = ann?.anchor
            if (a != null) v.flash(a.spans)
        }
        model.reveal = null
    }

    fun startExtract() {
        if (!notes.enabled) return
        val sel = view?.currentSelection() ?: return
        extractSel = sel
        if (prefs.vaultPath.isBlank() || !File(prefs.vaultPath).isDirectory) pickingVault = true
    }

    // Brush mode: strokes over text become extracts at once. They are saved one after another, in the order painted.
    val brush = remember(prefs) { BrushState(prefs) }
    val splashes = remember { Channel<Splash>(Channel.UNLIMITED) }
    var stackHeight by remember { mutableIntStateOf(0) }
    /** Takes back the last extract or mark a brush made. */
    fun undoLast() {
        if (brush.done.isNotEmpty()) {
            val id = brush.done.removeAt(brush.done.lastIndex)
            scope.launch { report(notes.delete(id)) }
        }
    }

    fun openBrush(family: BrushFamily) {
        if (brush.on && brush.family == family) {
            brush.on = false
        } else if (!notes.enabled && family == BrushFamily.EXTRACT) {
            Toast.makeText(context, "Notes are switched off for this PDF", Toast.LENGTH_LONG).show()
        } else if (prefs.vaultPath.isBlank() || !File(prefs.vaultPath).isDirectory) {
            pickingVault = true
        } else {
            if (!brush.on) brush.target = if (!notes.enabled) "" else notes.lastTopic.takeIf { id -> notes.topics.any { it.id == id } } ?: ""
            brush.open(family)
        }
    }
    // Marks are written into the PDF a moment after the last change, and once more when the PDF is left. A PDF that
    // cannot be changed keeps them in the vault only (they stay painted); the reason is shown once.
    LaunchedEffect(notes.extracts) {
        delay(2500)
        notes.syncPdf()
    }
    LaunchedEffect(notes.pdfNote) { notes.pdfNote?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }
    DisposableEffect(notes) {
        onDispose {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { notes.syncPdf() }
        }
    }
    LaunchedEffect(notes) {
        for (s in splashes) {
            val target = s.target.takeIf { id -> id.isEmpty() || notes.topics.any { it.id == id } } ?: ""
            val (role, list) = s.plan(notes.lists, target)
            val made = Ids.newId()
            val save: suspend () -> Unit = {
                val result = notes.add(s.sel, role, "", list, NoteTarget(topicId = target), s.mark, s.color, s.opacity, made)
                view?.brushDone(s.sel)
                result
                    .onSuccess { brush.done.add(made) }
                    .onFailure { e -> Toast.makeText(context, "Could not save: ${e.message}", Toast.LENGTH_LONG).show() }
            }
            // A mark or extract on its own does not wait for the one before it (they are saved in the order they were made);
            // an item of a list does, because it may join the list the previous one just made.
            if (list == null) launch { save() } else save()
        }
    }

    // Notes: the note under the PDF, live, with drag reordering (also the list of everything extracted from this PDF).
    var noteOpen by rememberSaveable { mutableStateOf(false) }
    var noteTall by rememberSaveable { mutableStateOf(false) }
    var noteTarget by rememberSaveable { mutableStateOf("") }
    fun toggleNote() {
        if (noteOpen) {
            noteOpen = false
        } else if (prefs.vaultPath.isBlank() || !File(prefs.vaultPath).isDirectory) {
            pickingVault = true
        } else {
            val wanted = if (brush.on) brush.target else notes.lastTopic
            noteTarget = wanted.takeIf { id -> notes.topics.any { it.id == id } } ?: ""
            noteOpen = true
            passageIds = emptyList()
        }
    }
    // While brushing, the note view follows the note the brush paints into.
    LaunchedEffect(brush.target, brush.on) {
        if (brush.on) notes.rememberTopic(brush.target)
        if (noteOpen && brush.on) noteTarget = brush.target
    }
    fun openNote(rel: String) {
        val vault = File(prefs.vaultPath).name
        val uri = Uri.parse("obsidian://open?vault=" + Uri.encode(vault) + "&file=" + Uri.encode(rel.removeSuffix(".md")))
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            Toast.makeText(context, "Obsidian did not open (is it installed?)", Toast.LENGTH_LONG).show()
        }
    }

    // Immersive reading: the system bars follow the app bars.
    val root = LocalView.current
    val window = context.activity()?.window
    val showBars = chrome || search.open
    LaunchedEffect(showBars) {
        if (window != null) {
            val bars = WindowCompat.getInsetsController(window, root)
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (showBars) bars.show(WindowInsetsCompat.Type.systemBars())
            else bars.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (window != null) {
                WindowCompat.getInsetsController(window, root).show(WindowInsetsCompat.Type.systemBars())
            }
            vm.savePosition(model)
        }
    }

    fun closeSearch() {
        search.open = false
        search.query = ""
        focus.clearFocus()
    }
    // Live to Obsidian: the page, selection and dotted marks go into the vault for the Obsidian plugin (see LiveMirror).
    // The bookmark button: bookmarks the page on screen, or takes its bookmark away.
    fun toggleBookmark() {
        val key = model.ref.key
        val have = vm.bookmarks.list(key)
        val here = BookmarkOps.at(have, page)
        if (here != null) {
            vm.bookmarks.set(key, BookmarkOps.remove(have, setOf(here.id)))
            Toast.makeText(context, "Bookmark removed", Toast.LENGTH_SHORT).show()
        } else {
            vm.bookmarks.set(key, BookmarkOps.add(have, Bookmark(UUID.randomUUID().toString(), "", page, System.currentTimeMillis())))
            Toast.makeText(context, "Page ${page + 1} bookmarked", Toast.LENGTH_SHORT).show()
        }
    }

    fun toggleLive() {
        if (!prefs.liveObsidian && (prefs.vaultPath.isBlank() || !File(prefs.vaultPath).isDirectory)) {
            pickingVault = true
        } else {
            prefs.liveObsidian = !prefs.liveObsidian
            Toast.makeText(context, if (prefs.liveObsidian) "Live to Obsidian is on" else "Live to Obsidian is off", Toast.LENGTH_SHORT).show()
        }
    }
    val liveOn = prefs.liveObsidian && prefs.vaultPath.isNotBlank()
    val mirror = remember(session, liveOn) { LiveMirror(session) }
    LaunchedEffect(mirror) {
        if (!liveOn) return@LaunchedEffect
        var last = ""
        while (true) {
            val sel = view?.currentSelection()
            val pg = (sel?.page ?: page).coerceIn(0, pages - 1)
            val key = "$pg|${sel?.start}:${sel?.end}|${sel?.rest?.size}|${sel?.text?.hashCode()}|${System.identityHashCode(notes.extracts)}|${System.identityHashCode(notes.lists)}|${notes.docId}"
            if (key != last) {
                val marks = notes.extracts.flatMap { a -> a.anchor!!.spans.filter { it.page - 1 == pg }.map { sp -> a to sp } }.map { (a, sp) ->
                    // A mark inside an extract has no block of its own: it points at the block of that extract.
                    val block = Merge.blockOf(a, notes.extracts, notes.lists)
                    val list = notes.lists.firstOrNull { it.id == block }
                    LiveMark(a.id, block, notes.notePathOf(list ?: a).orEmpty(), a.role, sp.quads)
                }
                val snap = LiveSnap(
                    notes.docId, model.ref.name.substringBeforeLast('.'), pages, pg,
                    sel?.text, sel?.quads, marks, notes.notePath,
                )
                runCatching { mirror.write(File(prefs.vaultPath), snap) }
                    .onSuccess { last = key }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            }
            delay(250)
        }
    }
    DisposableEffect(mirror) {
        onDispose { if (liveOn) mirror.stop(File(prefs.vaultPath)) }
    }

    BackHandler(enabled = search.open) { closeSearch() }
    BackHandler(enabled = passages.isNotEmpty() && !selecting && !search.open) { passageIds = emptyList() }
    BackHandler(enabled = selecting && !search.open) { view?.clearSelection() }
    BackHandler(enabled = brush.on && !selecting && !search.open) { brush.on = false }
    BackHandler(enabled = noteOpen && !brush.on && !selecting && !search.open) { noteOpen = false }

    fun copySelection() {
        val text = view?.selectedText() ?: return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("PDF text", text))
        // Android 13+ shows its own confirmation.
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }

    // Marks from the menu beside a selection: saved like a brush stroke (same colours, same note).
    fun markSelection(kind: BrushKind) {
        val type = kind.markType ?: return
        val data = view?.currentSelection() ?: return
        if (prefs.vaultPath.isBlank() || !File(prefs.vaultPath).isDirectory) {
            pickingVault = true
            return
        }
        val wanted = if (!notes.enabled) "" else if (brush.on) brush.target else notes.lastTopic
        val target = wanted.takeIf { id -> notes.topics.any { it.id == id } } ?: ""
        splashes.trySend(Splash(data, kind, 0, 0, false, false, false, target, type, brush.colorFor(type), brush.opacityFor(type)))
        view?.clearSelection()
    }

    // The handles of a tapped mark or extract were dragged: save its new extent. On failure the handles go back to the recorded one.
    var resync by remember { mutableIntStateOf(0) }
    fun resizeMark(id: String, sel: SelectionData) {
        scope.launch {
            notes.resize(id, sel).onFailure { e ->
                Toast.makeText(context, "Could not change the mark: ${e.message}", Toast.LENGTH_LONG).show()
                resync++
            }
        }
    }

    // Page by page from the current one, wrapping around; results appear as they are found.
    LaunchedEffect(search.open, search.query) {
        search.hits = emptyList()
        search.active = null
        search.running = false
        search.finished = false
        val needle = search.query.trim()
        if (!search.open || needle.isEmpty()) return@LaunchedEffect
        delay(350)
        search.running = true
        val start = page.coerceIn(0, pages - 1)
        val before = ArrayList<SearchHit>()
        val after = ArrayList<SearchHit>()
        for (k in 0 until pages) {
            val p = (start + k) % pages
            val found = try {
                session.searchPage(p, needle)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            if (found.isEmpty()) continue
            if (p >= start) after.addAll(found) else before.addAll(found)
            search.hits = before + after
            if (search.active == null) {
                search.active = found[0]
                view?.reveal(found[0])
            }
            if (before.size + after.size >= MAX_HITS) break
        }
        search.running = false
        search.finished = true
    }

    fun stepMatch(delta: Int) {
        val hits = search.hits
        if (hits.isEmpty()) return
        val next = hits[(hits.indexOf(search.active) + delta).mod(hits.size)]
        search.active = next
        view?.reveal(next)
    }

    fun tapped(target: DocumentView, point: PagePoint?, x: Float, y: Float, hits: List<String>) {
        scope.launch {
            val link = if (point == null) null else try {
                session.links(point.page).firstOrNull { it.contains(point.u, point.v) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            val external = link?.uri
            val paged = prefs.scrollMode == ScrollMode.PAGED
            if (external != null) {
                linkToOpen = external
            } else if (link != null && link.page >= 0) {
                target.goToPage(link.page, link.y)
            } else if (!search.open) {
                // A dotted passage opens its card (not at the page-turn edges); a tap elsewhere first closes the card.
                val edge = paged && (x < 0.18f || x > 0.82f)
                if (hits.isNotEmpty() && !edge) {
                    passageIds = hits
                    passageAt = 0
                    passageTop = y > 0.5f
                } else if (passageIds.isNotEmpty()) {
                    passageIds = emptyList()
                } else if (paged && x < 0.18f) {
                    target.turnPage(-1) // page-by-page mode: the outer edges turn pages
                } else if (paged && x > 0.82f) {
                    target.turnPage(1)
                } else {
                    chrome = !chrome
                }
            }
        }
    }

    val colors = MaterialTheme.colorScheme
    val backdrop = if (prefs.pageTheme == PageTheme.NIGHT) Color(0xFF181818) else colors.surfaceContainerHighest
    val grouped = remember(search.hits) { search.hits.groupBy { it.page } }

    // Declared outside the Column so that AnimatedVisibility inside is not resolved against ColumnScope.
    val screen: @Composable BoxScope.() -> Unit = {
        AndroidView(
            factory = { ctx ->
                DocumentView(ctx).also { v ->
                    v.onPageChanged = { page = it }
                    v.onPositionChanged = {
                        model.page = it.page
                        model.offset = it.offset
                    }
                    v.onTap = { point, x, y, hits -> tapped(v, point, x, y, hits) }
                    v.onSelectionChanged = { selecting = it }
                    v.onSelectionBox = {
                        selBox.value = it
                        dropHint.value = it != null && v.canDropBlocks()
                    }
                    v.onBrush = { data ->
                        val splash = brush.splash(data)
                        if (splash.mark.isNotEmpty()) v.hush(data)
                        splashes.trySend(splash)
                    }
                    v.scrollMode = prefs.scrollMode
                    v.setDocument(session, DocPosition(model.page, model.offset))
                    view = v
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = { v ->
                v.backdrop = backdrop.toArgb()
                v.setAccent(colors.primary.toArgb(), colors.onPrimary.toArgb())
                v.pageTheme = prefs.pageTheme
                v.sharp = prefs.sharpRendering
                v.keepScreenOn = prefs.keepScreenOn
                v.setReadingInsets(topHeight, bottomHeight)
                v.scrollMode = prefs.scrollMode
                v.setHighlights(grouped, search.active)
                v.extractMark = prefs.extractMark
                v.setExtractions(marks, markIds, quiet)
                v.setMarkup(markup)
                v.onMarkResize = { id, sel -> resizeMark(id, sel) }
                v.brushing = brush.painting && !search.open && !selecting
                v.brushInset = stackHeight.toFloat()
            },
        )

        AnimatedVisibility(
            visible = showBars,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
        ) {
            Box(Modifier.onSizeChanged { if (it.height > topHeight) topHeight = it.height }) {
                if (search.open) {
                    SearchBar(search, onClose = { closeSearch() }, onStep = { stepMatch(it) })
                } else {
                    ViewerTopBar(
                        title = model.ref.name,
                        subtitle = "Page ${page + 1} of $pages",
                        onBack = onBack,
                        onSearch = { search.open = true },
                        onJump = { panel = Panel.JUMP },
                        onShare = { DocActions.share(context, session.file, model.ref.name) },
                        onPrint = { context.activity()?.let { DocActions.print(it, session.file, model.ref.name) } },
                        onDetails = { panel = Panel.DETAILS },
                        extractCount = notes.extracts.size,
                        onNoteView = { toggleNote() },
                        liveOn = prefs.liveObsidian,
                        onLive = { toggleLive() },
                        bookmarked = BookmarkOps.at(vm.bookmarks.list(model.ref.key), page) != null,
                        onBookmark = { toggleBookmark() },
                        onBookmarks = { panel = Panel.BOOKMARKS },
                        onPages = { panel = Panel.PAGES },
                        onEditPages = { panel = Panel.EDIT_PAGES },
                        onExtractPages = { panel = Panel.EXTRACT_PAGES },
                    )
                }
            }
        }

        Column(Modifier.align(Alignment.BottomCenter).onSizeChanged { stackHeight = it.height }) {
            AnimatedVisibility(
                visible = brush.on && !search.open && !selecting,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                BrushBottomRibbon(state = brush, padBottom = !chrome, onUndo = { undoLast() }, onClose = { brush.on = false })
            }
            AnimatedVisibility(
                visible = chrome && !search.open && !selecting,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                Box(Modifier.onSizeChanged { if (it.height > bottomHeight) bottomHeight = it.height }) {
                    ViewerBottomBar(
                        prefs = prefs,
                        page = page,
                        pages = pages,
                        onScrub = { view?.goToPage(it) },
                        onContents = { panel = Panel.CONTENTS },
                        onOptions = { panel = Panel.OPTIONS },
                        extractOn = brush.on && brush.family == BrushFamily.EXTRACT,
                        onExtract = { openBrush(BrushFamily.EXTRACT) },
                        annotateOn = brush.on && brush.family == BrushFamily.ANNOTATE,
                        onAnnotate = { openBrush(BrushFamily.ANNOTATE) },
                    )
                }
            }
        }

        // The ribbon of the open brush's options sits on the right edge, centred above the bottom ribbon and bar.
        Box(
            Modifier.align(Alignment.TopEnd).fillMaxHeight()
                .padding(bottom = with(density) { stackHeight.toDp() }, end = 6.dp),
        ) {
            AnimatedVisibility(
                visible = brush.on && !brush.minimized && !search.open && !selecting,
                modifier = Modifier.align(Alignment.CenterEnd),
                enter = slideInHorizontally { it } + fadeIn(),
                exit = slideOutHorizontally { it } + fadeOut(),
            ) {
                BrushSideRibbon(
                    state = brush,
                    topics = notes.topics,
                    noteOpen = noteOpen,
                    onNoteView = { toggleNote() },
                    onNewTopic = { title ->
                        scope.launch {
                            notes.newTopic(title)
                                .onSuccess { id -> brush.target = id }
                                .onFailure { e -> Toast.makeText(context, "Could not create the topic: ${e.message}", Toast.LENGTH_LONG).show() }
                        }
                    },
                    onUndo = { undoLast() },
                )
            }
        }

        if (selecting && boxShown && extractSel == null) {
            SelectionPopup(
                box = selBox,
                topInset = topHeight,
                bottomInset = bottomHeight,
                canExtract = notes.enabled,
                onCopy = {
                    copySelection()
                    view?.clearSelection()
                },
                onExtract = { startExtract() },
                onParagraph = { view?.selectParagraph() },
                onPage = { view?.selectWholePage() },
                onMark = { markSelection(it) },
                dropHint = dropHint,
            )
        }

        AnimatedVisibility(
            visible = passages.isNotEmpty() && !selecting,
            modifier = Modifier.align(if (passageTop) Alignment.TopCenter else Alignment.BottomCenter).then(
                if (passageTop) {
                    if (topHeight > 0) Modifier.padding(top = with(density) { topHeight.toDp() }) else Modifier.statusBarsPadding()
                } else {
                    if (stackHeight > 0) Modifier.padding(bottom = with(density) { stackHeight.toDp() }) else Modifier.navigationBarsPadding()
                },
            ),
            enter = fadeIn() + slideInVertically { if (passageTop) -it / 3 else it / 3 },
            exit = fadeOut(),
        ) {
            PassageCard(
                passages = passages,
                notes = notes,
                index = passageAt.coerceIn(0, (passages.size - 1).coerceAtLeast(0)),
                onIndex = { passageAt = it },
                onEdit = { editingPassage = it },
                prefs = prefs,
                onStyle = { a, color, opacity, type ->
                    scope.launch {
                        notes.style(a.id, color, opacity, type).onFailure { e ->
                            Toast.makeText(context, "Could not change the mark: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                },
                onShowInNote = { a ->
                    if (prefs.vaultPath.isBlank() || !File(prefs.vaultPath).isDirectory) {
                        pickingVault = true
                    } else {
                        val block = Merge.blockOf(a, notes.extracts, notes.lists)
                        val list = notes.lists.firstOrNull { it.id == block }
                        val topic = list?.topic ?: a.topic
                        noteTarget = topic.takeIf { id -> notes.topics.any { it.id == id } } ?: ""
                        noteFocus = block
                        noteOpen = true
                        passageIds = emptyList()
                    }
                },
                onDelete = { a -> if (prefs.confirmDelete) deletingPassage = a else scope.launch { report(notes.delete(a.id)) } },
                onClose = { passageIds = emptyList() },
            )
        }

        // Page number while reading with the bars hidden.
        var pill by remember { mutableStateOf(false) }
        LaunchedEffect(page) {
            pill = true
            delay(1200)
            pill = false
        }
        AnimatedVisibility(
            visible = pill && !showBars && !brush.on,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Surface(shape = CircleShape, color = colors.inverseSurface.copy(alpha = 0.88f)) {
                Text(
                    "${page + 1} / $pages", color = colors.inverseOnSurface,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .then(if (noteOpen) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier),
        ) {
            screen()
        }
        if (noteOpen) {
            NotePanel(
                notes = notes,
                prefs = prefs,
                vaultReady = prefs.vaultPath.isNotBlank() && File(prefs.vaultPath).isDirectory,
                topics = notes.topics,
                target = noteTarget,
                onTarget = { noteTarget = it },
                tall = noteTall,
                onTall = { noteTall = !noteTall },
                focusId = noteFocus,
                onFocused = { noteFocus = "" },
                onShow = { id ->
                    val a = notes.extracts.firstOrNull { it.id == id }
                        ?: notes.lists.firstOrNull { it.id == id }?.items?.firstOrNull()?.let { first -> notes.extracts.firstOrNull { it.id == first.ref } }
                    a?.anchor?.let { view?.flash(it.spans) }
                },
                onJump = { a -> a.anchor?.let { view?.flash(it.spans) } },
                onDelete = { a -> scope.launch { report(notes.delete(a.id)) } },
                onClear = { scope.launch { report(notes.clear()) } },
                onEdit = { id, role, note, level -> scope.launch { report(notes.edit(id, role, note, level)) } },
                onRename = { id, title -> scope.launch { report(notes.rename(id, title)) } },
                onMove = { id, ref, delta -> scope.launch { report(notes.move(id, ref, delta)) } },
                onEnabled = { on ->
                    scope.launch {
                        notes.setEnabled(on).onFailure {
                            Toast.makeText(context, "Could not change this: ${it.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                },
                onOpenNote = { rel -> openNote(rel) },
                onMessage = { msg -> Toast.makeText(context, msg, Toast.LENGTH_LONG).show() },
                onClose = { noteOpen = false },
                modifier = Modifier.weight(if (noteTall) 1.5f else 0.75f),
            )
        }
    }

    when (panel) {
        Panel.NONE -> Unit
        Panel.CONTENTS, Panel.BOOKMARKS -> OutlineScreen(
            model = model, session = session, store = vm.bookmarks, page = page, pages = pages,
            startOnBookmarks = panel == Panel.BOOKMARKS,
            onGo = { p, y -> view?.goToPage(p, y) },
            onClose = { panel = Panel.NONE },
            onMessage = { msg -> Toast.makeText(context, msg, Toast.LENGTH_LONG).show() },
        )
        Panel.PAGES, Panel.EDIT_PAGES, Panel.EXTRACT_PAGES -> PagesScreen(
            vm = vm, model = model, session = session, notes = notes, page = page,
            start = when (panel) {
                Panel.EDIT_PAGES -> PagesMode.EDIT
                Panel.EXTRACT_PAGES -> PagesMode.EXTRACT
                else -> PagesMode.BROWSE
            },
            onGo = { p -> view?.goToPage(p) },
            onClose = { panel = Panel.NONE },
            onMessage = { msg -> Toast.makeText(context, msg, Toast.LENGTH_LONG).show() },
        )
        Panel.OPTIONS -> OptionsSheet(prefs) { panel = Panel.NONE }
        Panel.JUMP -> JumpDialog(pages, onDismiss = { panel = Panel.NONE }) {
            panel = Panel.NONE
            view?.goToPage(it)
        }
        Panel.DETAILS -> DetailsDialog(session, model.ref.name) { panel = Panel.NONE }
    }

    LaunchedEffect(passages.firstOrNull()?.id, passageAt, passages.size, view) {
        val a = passages.getOrNull(passageAt.coerceIn(0, (passages.size - 1).coerceAtLeast(0)))?.anchor
        view?.pick(a?.spans.orEmpty())
    }
    LaunchedEffect(selecting) { if (selecting) passageIds = emptyList() }
    // A mark or extract whose card is open shows handles at its ends: dragging them changes what it covers.
    val shown = passages.getOrNull(passageAt.coerceIn(0, (passages.size - 1).coerceAtLeast(0)))
    val shownAnchor = shown?.anchor
    val shownSpot = shownAnchor?.spans?.joinToString(";") { "${it.page}:${it.start}:${it.end}" }
    LaunchedEffect(shown?.id, shownSpot, selecting, view, resync) {
        val v = view ?: return@LaunchedEffect
        if (shown != null && shown.kind == "extract" && shownAnchor != null && !selecting) {
            v.editMark(shown.id, shownAnchor.spans, plain = shown.mark !in Marks.types)
        } else {
            v.endMarkEdit()
        }
    }
    deletingPassage?.let { a ->
        ConfirmDialog(
            "Delete this extract?", a.anchor?.quote?.exact.orEmpty(),
            onDismiss = { deletingPassage = null },
            onYes = {
                deletingPassage = null
                scope.launch { report(notes.delete(a.id)) }
            },
        )
    }
    editingPassage?.let { a ->
        EditDialog(
            a, notes.lists.firstOrNull { l -> l.items.any { it.ref == a.id } },
            onDismiss = { editingPassage = null },
            onSave = { role, note, level ->
                editingPassage = null
                scope.launch { report(notes.edit(a.id, role, note, level)) }
            },
        )
    }

    if (pickingVault) {
        VaultPicker(
            onPick = { f ->
                if (f.canWrite()) {
                    prefs.vaultPath = f.absolutePath
                    pickingVault = false
                } else {
                    Toast.makeText(context, "That folder is not writable", Toast.LENGTH_LONG).show()
                }
            },
            onDismiss = {
                pickingVault = false
                extractSel = null
            },
        )
    }
    val sel = extractSel
    if (sel != null && !pickingVault) {
        ExtractSheet(
            quote = sel.text,
            noteTitle = notes.noteTitle,
            topics = notes.topics,
            defaultTopic = notes.lastTopic,
            lists = notes.lists,
            onDismiss = { extractSel = null },
            onAdd = { role, note, list, target ->
                extractSel = null
                scope.launch {
                    notes.add(sel, role, note, list, target)
                        .onSuccess { name ->
                            Toast.makeText(context, "Added to $name", Toast.LENGTH_SHORT).show()
                            view?.clearSelection()
                        }
                        .onFailure { e -> Toast.makeText(context, "Could not save: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            },
        )
    }

    linkToOpen?.let { link ->
        AlertDialog(
            onDismissRequest = { linkToOpen = null },
            title = { Text("Open link?") },
            text = { Text(link, maxLines = 8) },
            confirmButton = {
                TextButton(onClick = {
                    linkToOpen = null
                    openLink(context, link)
                }) { Text("Open") }
            },
            dismissButton = { TextButton(onClick = { linkToOpen = null }) { Text("Cancel") } },
        )
    }
}

/** Links come from untrusted files: only everyday schemes are handed to other apps. */
private fun openLink(context: Context, link: String) {
    val uri = Uri.parse(link)
    val allowed = uri.scheme?.lowercase() in setOf("http", "https", "mailto", "tel")
    val opened = allowed && runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }.isSuccess
    if (!opened) Toast.makeText(context, "This link cannot be opened", Toast.LENGTH_SHORT).show()
}
