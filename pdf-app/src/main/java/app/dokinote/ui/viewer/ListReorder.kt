package app.dokinote.ui.viewer

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LocalPinnableContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Hold-and-drag reordering for a [androidx.compose.foundation.lazy.LazyColumn] whose rows have keys, built the way the Notes
 * list does it (see `NotePanel`): the held row follows the finger through a translation; a neighbour trades places with it
 * when the held row's leading edge passes the neighbour's middle; the list scrolls under a held row near an edge (only once the
 * finger has moved towards that edge); on release the row glides into its place.
 *
 * The host supplies the model: [neighbour] names the row to trade with (below or above), [move] makes the trade in the host's
 * data, [order] lists the keys of the rows now shown (to tell when the layout has caught up with a trade), [dropped] is called
 * when the finger lets go. Rows use [floating] / [translation] while they are held or settling, [PinWhileHeld] keeps the held
 * row alive when it scrolls out of view.
 */
@Stable
class ListReorder<K : Any>(
    val list: LazyListState,
    private val scope: CoroutineScope,
    private val edge: Float,
    private val arm: Float,
    private val handle: Float,
    private val topSpeed: Float,
) {
    var neighbour: (K, Boolean) -> K? = { _, _ -> null }
    var move: (K, Boolean) -> Unit = { _, _ -> }
    var order: () -> List<K> = { emptyList() }
    var dropped: (K) -> Unit = {}

    var dragKey by mutableStateOf<K?>(null)
        private set
    private var dragStart by mutableFloatStateOf(0f) // layout offset of the held row when the drag began
    private var dragTotal by mutableFloatStateOf(0f) // finger movement since then
    private var grab by mutableFloatStateOf(0f) // how far below the row's top the finger holds it
    private val shown = FloatArray(1) // last known layout offset of the held row (plain: written while drawing)
    private var settleKey by mutableStateOf<K?>(null)
    private var settleY by mutableFloatStateOf(0f)
    private var settleJob: Job? = null

    fun floating(key: K): Boolean = dragKey == key || settleKey == key

    fun translation(key: K): Float = if (dragKey == key) dragStart + dragTotal - offsetOf(key) else settleY

    private fun offsetOf(key: K): Float {
        val now = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.offset?.toFloat()
        if (now != null) shown[0] = now
        return shown[0]
    }

    /** [at] is where the finger touched inside the handle (the handle is centred in its row, [handle] tall). */
    fun start(key: K, at: Offset) {
        val me = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
        settleJob?.cancel()
        settleKey = null
        dragStart = me?.offset?.toFloat() ?: 0f
        shown[0] = dragStart
        grab = ((me?.size ?: 0) - handle) / 2f + at.y
        dragTotal = 0f
        dragKey = key
    }

    fun drag(dy: Float) {
        dragTotal += dy
        swapIfNeeded()
    }

    fun end() {
        val key = dragKey ?: return
        // The row glides from where the finger left it into its place instead of jumping.
        val from = dragStart + dragTotal - offsetOf(key)
        settleY = from
        settleKey = key
        dragKey = null
        dragTotal = 0f
        settleJob?.cancel()
        settleJob = scope.launch {
            animate(from, 0f, animationSpec = tween(150)) { v, _ -> settleY = v }
            if (settleKey == key) settleKey = null
        }
        dropped(key)
    }

    /** The layout shows the rows in the order of [order] (after a trade it takes a frame to catch up). */
    private fun inSync(): Boolean {
        val info = list.layoutInfo.visibleItemsInfo
        if (info.isEmpty()) return false
        val keys = order()
        val first = keys.indexOf(info.first().key)
        if (first < 0) return false
        return info.withIndex().all { (k, row) -> keys.getOrNull(first + k) == row.key }
    }

    /**
     * Trades the held row with its neighbour when its leading edge passes the neighbour's middle. Comparing edge with middle
     * (not middle with the whole neighbour) means a short row and a tall one cannot trade places back and forth under the
     * finger.
     */
    private fun swapIfNeeded() {
        val key = dragKey ?: return
        if (!inSync()) return
        val info = list.layoutInfo.visibleItemsInfo
        val me = info.firstOrNull { it.key == key } ?: return
        val top = dragStart + dragTotal
        val bottom = top + me.size
        val below = neighbour(key, true)?.let { n -> info.firstOrNull { it.key == n } }
        val above = neighbour(key, false)?.let { n -> info.firstOrNull { it.key == n } }
        if (below != null && bottom >= below.offset + below.size / 2f) {
            holdPlace()
            move(key, true)
        } else if (above != null && top <= above.offset + above.size / 2f) {
            holdPlace()
            move(key, false)
        }
    }

    /**
     * A lazy list holds on to its first visible row by key, so when that row is one of those trading places the whole list
     * would jump after it; asking for the same position again stops that (the way the Reorderable library does it).
     */
    private fun holdPlace() {
        list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
    }

    /** Run this while a row is held (`LaunchedEffect(dragKey)`): scrolls under the finger near an edge and keeps trading. */
    suspend fun whileHeld() {
        val key = dragKey ?: return
        var held = 0f
        val edges = EdgeScroll(arm)
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
            last = now
            offsetOf(key)
            val info = list.layoutInfo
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
                list.scrollBy(depth * ramp * topSpeed * dt)
            }
            swapIfNeeded()
        }
    }
}

/** Keeps the held row of [reorder] composed while it is scrolled out of view. Call it inside the row's content. */
@Composable
fun <K : Any> PinWhileHeld(reorder: ListReorder<K>, key: K) {
    if (reorder.dragKey == key) {
        val pin = LocalPinnableContainer.current
        DisposableEffect(pin) {
            val held = pin?.pin()
            onDispose { held?.release() }
        }
    }
}
