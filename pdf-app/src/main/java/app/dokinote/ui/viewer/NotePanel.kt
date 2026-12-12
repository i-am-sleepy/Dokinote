package app.dokinote.ui.viewer

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.dokinote.annot.Annotation
import app.dokinote.annot.TopicRecord
import app.dokinote.data.DocNotes
import app.dokinote.data.NoteBlock
import app.dokinote.data.NoteView
import app.dokinote.data.Prefs
import app.dokinote.ui.Icons
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Moves being written: [pending] while one is under way, [epoch] changes with every move so a read begun before it is thrown away. */
private class Sync {
    var pending = 0
    var epoch = 0
}

/**
 * Decides when the list scrolls under a held row. Being near an edge is not enough: the panel is short, so many rows are
 * picked up near its top or bottom, and the list must not start moving under them. An edge only counts once the finger has
 * travelled [arm] pixels towards it.
 */
internal class EdgeScroll(private val arm: Float) {
    private var lowest = 0f // furthest down and up the finger has been, as distances from where the drag began
    private var highest = 0f
    private var up = false
    private var down = false

    /**
     * How hard to scroll, -1 (up) to 1 (down), for a finger at [finger] that has [moved] this far, in a list shown from
     * [top] to [bottom] with edge zones [zone] tall.
     */
    fun depth(finger: Float, moved: Float, top: Float, bottom: Float, zone: Float): Float {
        lowest = maxOf(lowest, moved)
        highest = minOf(highest, moved)
        if (moved < lowest - arm) up = true
        if (moved > highest + arm) down = true
        return when {
            up && finger < top + zone -> -((top + zone - finger) / zone).coerceIn(0.3f, 1f)
            down && finger > bottom - zone -> ((finger - bottom + zone) / zone).coerceIn(0.3f, 1f)
            else -> 0f
        }
    }
}

/** The [NotePanel] target that lists everything extracted from this PDF instead of one note. */
const val ALL_EXTRACTS = "*"

/**
 * The note under the PDF, live: every block of this PDF's own note or of a topic note (also the blocks of other PDFs),
 * in the order of the Markdown file. Drag a block by its handle, or use its menu, to move it; each move is written to the
 * note file at once and recorded in the vault. The list refreshes when the app saves an extract and when the file changes
 * (an edit made in Obsidian shows up within a second). The row menu edits or deletes an extract of this PDF; the target
 * [ALL_EXTRACTS] lists everything extracted from this PDF (with its lists), the header menu holds the switches.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun NotePanel(
    notes: DocNotes,
    prefs: Prefs,
    vaultReady: Boolean,
    topics: List<TopicRecord>,
    target: String,
    onTarget: (String) -> Unit,
    tall: Boolean,
    onTall: () -> Unit,
    onShow: (String) -> Unit,
    onJump: (Annotation) -> Unit,
    onDelete: (Annotation) -> Unit,
    onClear: () -> Unit,
    onEdit: (id: String, role: String?, note: String?, level: Int?) -> Unit,
    onRename: (listId: String, title: String) -> Unit,
    onMove: (listId: String, ref: String, delta: Int) -> Unit,
    onEnabled: (Boolean) -> Unit,
    /** Id of a block to scroll to and light up for a moment (asked from the PDF); [onFocused] is called once done. */
    focusId: String,
    onFocused: () -> Unit,
    onOpenNote: (String) -> Unit,
    onMessage: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val every = target == ALL_EXTRACTS
    val dialogs = remember { ExtractDialogState() }
    val all = remember(notes.extracts, notes.lists) { entries(notes) }
    val items = remember { mutableStateListOf<NoteBlock>() }
    var view by remember { mutableStateOf<NoteView?>(null) }
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragStart by remember { mutableFloatStateOf(0f) } // layout offset of the dragged row when the drag began
    var dragTotal by remember { mutableFloatStateOf(0f) } // finger movement since then
    var grab by remember { mutableFloatStateOf(0f) } // how far below the row's top the finger holds it
    val shown = remember { FloatArray(1) } // last known layout offset of the dragged row (a plain value: it is written while drawing)
    var settleId by remember { mutableStateOf<String?>(null) } // the row that was just dropped and glides into its place
    var settleY by remember { mutableFloatStateOf(0f) }
    val settleJob = remember { arrayOfNulls<Job>(1) }
    val sync = remember { Sync() }
    val listState = rememberLazyListState()
    var lit by remember { mutableStateOf<String?>(null) }
    val density = LocalDensity.current
    val gap = 6.dp
    val edge = with(density) { 56.dp.toPx() } // the finger this close to the top or bottom edge scrolls the list
    val arm = with(density) { 16.dp.toPx() }
    val handleSize = with(density) { 44.dp.toPx() }
    val topSpeed = with(density) { 420.dp.toPx() } // px per second at the very edge, once held there for a while

    suspend fun reload() {
        if (every) return
        val seen = sync.epoch
        val v = notes.readNoteView(target)
        // While a row is held or its move is still being written, what was read is the old order: the move decides.
        if (dragId != null || sync.pending > 0 || sync.epoch != seen) return
        view = v
        items.clear()
        items.addAll(v.blocks)
    }

    LaunchedEffect(target) {
        items.clear()
        view = null
    }
    // Refresh at once when the app saved something, and whenever the file changes (Obsidian too).
    LaunchedEffect(target, notes.extracts, notes.lists) { reload() }
    LaunchedEffect(target) {
        if (target == ALL_EXTRACTS) return@LaunchedEffect
        var last = notes.noteStamp(target)
        while (true) {
            delay(800)
            val now = notes.noteStamp(target)
            if (now != last) {
                last = now
                reload()
            }
        }
    }

    // Asked from the PDF (tap on a dotted passage): scroll to the block, light it up for a moment.
    LaunchedEffect(focusId, items.size, target) {
        if (focusId.isEmpty()) return@LaunchedEffect
        if (every) {
            onFocused()
            return@LaunchedEffect
        }
        val at = items.indexOfFirst { it.id == focusId }
        if (at < 0) return@LaunchedEffect // not loaded yet; runs again when the blocks arrive
        listState.animateScrollToItem(at)
        lit = focusId
        onFocused()
    }
    LaunchedEffect(lit) {
        if (lit == null) return@LaunchedEffect
        delay(1800)
        lit = null
    }

    /** The layout reflects the current order of [items] (after a swap it takes a frame to catch up). */
    fun layoutInSync(): Boolean {
        val info = listState.layoutInfo.visibleItemsInfo
        if (info.isEmpty()) return false
        val first = info.first().index
        return info.withIndex().all { (k, row) -> items.getOrNull(first + k)?.id == row.key }
    }

    fun rowOffset(id: String): Float {
        val now = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.offset?.toFloat()
        if (now != null) shown[0] = now
        return shown[0]
    }

    /**
     * Moves a row in [items] without moving the list. A lazy list holds on to its first visible row by key, so when that row
     * is one of the two trading places the whole list would jump after it; asking for the same position again stops that
     * (the way the Reorderable library does it).
     */
    fun reorder(from: Int, to: Int) {
        val first = listState.firstVisibleItemIndex
        if (from == first || to == first) listState.requestScrollToItem(first, listState.firstVisibleItemScrollOffset)
        items.add(to, items.removeAt(from))
    }

    /**
     * Moves the held row one place when its leading edge passes the middle of its neighbour. Comparing edge with middle (not
     * middle with the whole neighbour) means a short row and a tall one cannot trade places back and forth under the finger.
     */
    fun swapIfNeeded() {
        val id = dragId ?: return
        if (!layoutInSync()) return
        val info = listState.layoutInfo.visibleItemsInfo
        val k = info.indexOfFirst { it.key == id }
        if (k < 0) return
        val me = info[k]
        val top = dragStart + dragTotal
        val bottom = top + me.size
        val from = items.indexOfFirst { it.id == id }
        if (from < 0) return
        val below = info.getOrNull(k + 1)
        val above = info.getOrNull(k - 1)
        if (below != null && from + 1 < items.size && bottom >= below.offset + below.size / 2f) {
            reorder(from, from + 1)
        } else if (above != null && from > 0 && top <= above.offset + above.size / 2f) {
            reorder(from, from - 1)
        }
    }

    fun commit(ids: List<String>) {
        sync.pending++
        sync.epoch++
        scope.launch {
            try {
                notes.arrange(target, ids).onFailure { e -> onMessage("Could not move: ${e.message}") }
            } finally {
                sync.pending--
                sync.epoch++
            }
            reload()
        }
    }

    fun finishDrag() {
        val id = dragId ?: return
        val before = view?.blocks?.map { it.id }
        val ids = items.map { it.id }
        // The row glides from where the finger left it into its place instead of jumping.
        val from = dragStart + dragTotal - rowOffset(id)
        settleY = from
        settleId = id
        dragId = null
        dragTotal = 0f
        settleJob[0]?.cancel()
        settleJob[0] = scope.launch {
            animate(from, 0f, animationSpec = tween(150)) { v, _ -> settleY = v }
            if (settleId == id) settleId = null
        }
        if (before != null && before != ids) commit(ids) else scope.launch { reload() }
    }

    fun moveTo(id: String, to: Int) {
        val from = items.indexOfFirst { it.id == id }
        if (from < 0) return
        val target0 = to.coerceIn(0, items.size - 1)
        if (target0 == from) return
        reorder(from, target0)
        commit(items.map { it.id })
    }

    // While the finger, having moved that way, is near the top or bottom edge of the list (or beyond it) the list scrolls: gently
    // at first, faster the longer it stays there and the closer to the edge, by time so it feels the same on any refresh rate.
    LaunchedEffect(dragId) {
        val id = dragId ?: return@LaunchedEffect
        var held = 0f
        val edges = EdgeScroll(arm)
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
            last = now
            rowOffset(id)
            val info = listState.layoutInfo
            val height = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
            val depth = edges.depth(
                finger = dragStart + grab + dragTotal, moved = dragTotal,
                top = info.viewportStartOffset.toFloat(), bottom = info.viewportEndOffset.toFloat(),
                zone = minOf(edge, height / 5f).coerceAtLeast(1f),
            )
            if (depth == 0f) {
                held = 0f
            } else {
                held += dt
                val ramp = (0.3f + held / 1.5f).coerceAtMost(1f)
                listState.scrollBy(depth * ramp * topSpeed * dt)
            }
            swapIfNeeded()
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val n = if (every) all.size else items.size
                // The chip takes what the count and the buttons leave (its title is cut with "…"); the count stays on one line.
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    TargetChip(if (every) "All from this PDF" else view?.title ?: "Note", topics, target, onTarget, Modifier.weight(1f, fill = false))
                    Text(
                        if (n == 1) "1 item" else "$n items",
                        modifier = Modifier.padding(start = 10.dp, end = 2.dp),
                        maxLines = 1, softWrap = false,
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onTall) { Icon(if (tall) Icons.KeyboardArrowDown else Icons.KeyboardArrowUp, if (tall) "Smaller" else "Taller") }
                var more by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { more = true }) { Icon(Icons.MoreVert, "More") }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        val path = if (every) notes.notePath else view?.path
                        DropdownMenuItem(text = { Text("Open the note in Obsidian") }, enabled = path != null, onClick = {
                            more = false
                            path?.let(onOpenNote)
                        })
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Notes for this PDF") }, enabled = vaultReady,
                            trailingIcon = { Switch(checked = notes.enabled, onCheckedChange = null, enabled = vaultReady) },
                            onClick = {
                                more = false
                                onEnabled(!notes.enabled)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Dotted marks") },
                            trailingIcon = { Switch(checked = prefs.showMarks, onCheckedChange = null) },
                            onClick = {
                                more = false
                                prefs.showMarks = !prefs.showMarks
                            },
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Clear all extracts of this PDF", color = MaterialTheme.colorScheme.error) },
                            enabled = all.isNotEmpty(),
                            onClick = {
                                more = false
                                dialogs.confirm = Confirm.All
                            },
                        )
                    }
                }
                IconButton(onClick = onClose) { Icon(Icons.Close, "Close the note view") }
            }
            if (every) {
                ExtractsList(
                    notes = notes, all = all, dialogs = dialogs, onJump = onJump, onMove = onMove, onOpenNote = onOpenNote,
                    modifier = Modifier.weight(1f, fill = true),
                )
            } else {
                if (items.isEmpty()) {
                    Text(
                        if (view == null) "Loading…" else "Nothing in this note yet. Extract some text and it appears here.",
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f, fill = true),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    itemsIndexed(items, key = { _, b -> b.id }) { index, block ->
                        val dragging = dragId == block.id
                        if (dragging) {
                            val pin = LocalPinnableContainer.current
                            DisposableEffect(pin) {
                                val held = pin?.pin()
                                onDispose { held?.release() }
                            }
                        }
                        val rowModifier = if (dragging || settleId == block.id) {
                            Modifier.zIndex(1f).graphicsLayer {
                                translationY = if (dragging) dragStart + dragTotal - rowOffset(block.id) else settleY
                            }
                        } else {
                            Modifier.animateItem(fadeInSpec = null, placementSpec = tween(160), fadeOutSpec = null)
                        }
                        val list = if (block.mine) notes.lists.firstOrNull { it.id == block.id } else null
                        val one = if (block.mine && list == null) notes.extracts.firstOrNull { it.id == block.id } else null
                        val extra: List<Pair<String, () -> Unit>> = when {
                            list != null -> listOf("Rename" to { dialogs.renaming = list })
                            one != null -> listOf("Edit" to { dialogs.editing = one })
                            else -> emptyList()
                        }
                        // Every row can be deleted: this PDF's, another PDF's, edited ones and left-overs alike.
                        val del: () -> Unit = {
                            val marks = if (block.mine) notes.marksShownIn(block.id) else 0
                            dialogs.confirm = Confirm.Block(block.id, block.text, block.source, marks, target)
                        }
                        BlockRow(
                            block = block,
                            index = index,
                            count = items.size,
                            dragging = dragging,
                            lit = lit == block.id,
                            modifier = rowModifier,
                            handle = Modifier.pointerInput(block.id) {
                                detectDragGestures(
                                    onDragStart = { at ->
                                        val me = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == block.id }
                                        settleJob[0]?.cancel()
                                        settleId = null
                                        dragStart = me?.offset?.toFloat() ?: 0f
                                        shown[0] = dragStart
                                        // the handle is centred in the row, so the finger holds the row this far below its top
                                        grab = ((me?.size ?: 0) - handleSize) / 2f + at.y
                                        dragTotal = 0f
                                        dragId = block.id
                                    },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        dragTotal += amount.y
                                        swapIfNeeded()
                                    },
                                    onDragEnd = { finishDrag() },
                                    onDragCancel = { finishDrag() },
                                )
                            },
                            onMoveTo = { to -> moveTo(block.id, to) },
                            onShow = { onShow(block.id) },
                            extra = extra,
                            onDelete = del,
                        )
                    }
                }
            }
        }
    }
    ExtractDialogs(
        notes, dialogs, all.size, onDelete, onClear, onEdit, onRename,
        onDeleteBlock = { topic, id ->
            scope.launch {
                notes.deleteBlock(topic, id).onFailure { e -> onMessage("Could not delete: ${e.message}") }
                reload()
            }
        },
        askFirst = prefs.confirmDelete,
    )
}

@Composable
private fun TargetChip(title: String, topics: List<TopicRecord>, target: String, onTarget: (String) -> Unit, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        AssistChip(
            onClick = { menu = true },
            label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = { Icon(Icons.KeyboardArrowDown, null, Modifier.size(18.dp)) },
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("This PDF's note") }, onClick = {
                menu = false
                onTarget("")
            })
            DropdownMenuItem(text = { Text("All from this PDF") }, onClick = {
                menu = false
                onTarget(ALL_EXTRACTS)
            })
            topics.forEach { t ->
                DropdownMenuItem(text = { Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, onClick = {
                    menu = false
                    onTarget(t.id)
                })
            }
        }
    }
}

@Composable
private fun BlockRow(
    block: NoteBlock,
    index: Int,
    count: Int,
    dragging: Boolean,
    lit: Boolean,
    modifier: Modifier,
    handle: Modifier,
    onMoveTo: (Int) -> Unit,
    onShow: () -> Unit,
    extra: List<Pair<String, () -> Unit>>,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (dragging) colors.surfaceContainerHighest else if (lit) colors.tertiaryContainer else colors.surfaceContainer,
        tonalElevation = if (dragging) 6.dp else 0.dp,
        shadowElevation = if (dragging) 8.dp else 0.dp,
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = block.mine && !dragging, onClick = onShow).padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(handle.size(44.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.DragHandle, "Hold and drag to move", tint = colors.onSurfaceVariant)
            }
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                if (!block.mine) {
                    Text(
                        "From ${block.source}", maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall, color = colors.tertiary,
                    )
                }
                Text(
                    block.text.ifBlank { "(empty)" }, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (block.mine) colors.onSurface else colors.onSurfaceVariant,
                )
                if (block.edited) {
                    Text("edited in Obsidian", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Move to top") }, enabled = index > 0, onClick = {
                        menu = false
                        onMoveTo(0)
                    })
                    DropdownMenuItem(text = { Text("Move up") }, enabled = index > 0, onClick = {
                        menu = false
                        onMoveTo(index - 1)
                    })
                    DropdownMenuItem(text = { Text("Move down") }, enabled = index < count - 1, onClick = {
                        menu = false
                        onMoveTo(index + 1)
                    })
                    DropdownMenuItem(text = { Text("Move to bottom") }, enabled = index < count - 1, onClick = {
                        menu = false
                        onMoveTo(count - 1)
                    })
                    if (block.mine) {
                        DropdownMenuItem(text = { Text("Show in the PDF") }, onClick = {
                            menu = false
                            onShow()
                        })
                    }
                    for ((label, run) in extra) {
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            menu = false
                            run()
                        })
                    }
                    DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Delete, null) }, onClick = {
                        menu = false
                        onDelete()
                    })
                }
            }
        }
    }
}
