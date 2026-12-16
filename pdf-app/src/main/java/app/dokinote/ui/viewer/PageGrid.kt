package app.dokinote.ui.viewer

import android.graphics.Bitmap
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.dokinote.annot.BlankPage
import app.dokinote.annot.PageSlot
import app.dokinote.annot.PageSource
import app.dokinote.annot.PageTemplate
import app.dokinote.engine.DocSession
import app.dokinote.ui.Icons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hold-and-drag reordering for a [androidx.compose.foundation.lazy.grid.LazyVerticalGrid] of equally sized cells with keys,
 * made the way [ListReorder] does it for a column: the held cell follows the finger through a translation; when its middle
 * passes into another cell the two trade places in the host's data (the other cells glide with `animateItem`); the grid scrolls
 * under a held cell near the top or bottom (only once the finger has moved towards that edge); on release the cell glides into
 * its place.
 *
 * The host supplies the model: [order] lists the keys of the cells in the order of its data, [move] puts the held cell where
 * another one is, [dropped] is called when the finger lets go.
 */
@Stable
class GridReorder(
    val grid: LazyGridState,
    private val scope: CoroutineScope,
    private val edge: Float,
    private val arm: Float,
    private val topSpeed: Float,
) {
    var order: () -> List<Long> = { emptyList() }
    var move: (held: Long, target: Long) -> Unit = { _, _ -> }
    var dropped: (Long) -> Unit = {}

    var dragKey by mutableStateOf<Long?>(null)
        private set
    private var finger by mutableStateOf(Offset.Zero) // finger inside the grid
    private var grab by mutableStateOf(Offset.Zero) // where in the cell the finger holds it
    private var startY = 0f
    private val shown = FloatArray(2) // last known layout offset of the held cell (plain: written while drawing)
    private var settleKey by mutableStateOf<Long?>(null)
    private var settle by mutableStateOf(Offset.Zero)
    private var settleJob: Job? = null

    fun floating(key: Long): Boolean = dragKey == key || settleKey == key

    fun translation(key: Long): Offset = if (dragKey == key) finger - grab - offsetOf(key) else settle

    private fun offsetOf(key: Long): Offset {
        val now = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
        if (now != null) {
            shown[0] = now.offset.x.toFloat()
            shown[1] = now.offset.y.toFloat()
        }
        return Offset(shown[0], shown[1])
    }

    /** [at] is where the finger touched inside the cell. */
    fun start(key: Long, at: Offset) {
        val me = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        settleJob?.cancel()
        settleKey = null
        shown[0] = me.offset.x.toFloat()
        shown[1] = me.offset.y.toFloat()
        grab = at
        finger = Offset(shown[0], shown[1]) + at
        startY = finger.y
        dragKey = key
    }

    fun drag(delta: Offset) {
        if (dragKey == null) return
        finger += delta
        swapIfNeeded()
    }

    fun end() {
        val key = dragKey ?: return
        val from = finger - grab - offsetOf(key)
        settle = from
        settleKey = key
        dragKey = null
        settleJob?.cancel()
        settleJob = scope.launch {
            animate(Offset.VectorConverter, from, Offset.Zero, animationSpec = tween(150)) { v, _ -> settle = v }
            if (settleKey == key) settleKey = null
        }
        dropped(key)
    }

    /** The layout shows the cells in the order of [order] (after a trade it takes a frame to catch up). */
    private fun inSync(): Boolean {
        val info = grid.layoutInfo.visibleItemsInfo
        if (info.isEmpty()) return false
        val keys = order()
        val first = keys.indexOf(info.first().key)
        if (first < 0) return false
        return info.withIndex().all { (k, cell) -> keys.getOrNull(first + k) == cell.key }
    }

    /** The held cell takes the place of the cell its middle is over. */
    private fun swapIfNeeded() {
        val key = dragKey ?: return
        if (!inSync()) return
        val info = grid.layoutInfo.visibleItemsInfo
        val me = info.firstOrNull { it.key == key } ?: return
        val mid = finger - grab + Offset(me.size.width / 2f, me.size.height / 2f)
        val target = info.firstOrNull {
            it.key != key &&
                mid.x >= it.offset.x && mid.x < it.offset.x + it.size.width &&
                mid.y >= it.offset.y && mid.y < it.offset.y + it.size.height
        } ?: return
        // A lazy grid holds on to its first visible cell by key, so when that cell trades places the whole grid would jump after
        // it; asking for the same position again stops that.
        grid.requestScrollToItem(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
        move(key, target.key as Long)
    }

    /** Run this while a cell is held (`LaunchedEffect(dragKey)`): scrolls under the finger near an edge and keeps trading. */
    suspend fun whileHeld() {
        val key = dragKey ?: return
        var held = 0f
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
            last = now
            offsetOf(key)
            val height = grid.layoutInfo.viewportSize.height.toFloat()
            val zone = min(edge, height / 5f).coerceAtLeast(1f)
            val y = finger.y
            val depth = when {
                y < zone && y <= startY - arm -> -(1f - y / zone)
                y > height - zone && y >= startY + arm -> 1f - (height - y) / zone
                else -> 0f
            }.coerceIn(-1f, 1f)
            if (depth == 0f) {
                held = 0f
            } else {
                held += dt
                val ramp = (0.3f + held / 1.5f).coerceAtMost(1f)
                grid.scrollBy(depth * ramp * topSpeed * dt)
            }
            swapIfNeeded()
        }
    }
}

/** Keeps the held cell of [reorder] composed while it is scrolled out of view. Call it inside the cell's content. */
@Composable
fun PinWhileHeld(reorder: GridReorder, key: Long) {
    if (reorder.dragKey == key) {
        val pin = LocalPinnableContainer.current
        DisposableEffect(pin) {
            val held = pin?.pin()
            onDispose { held?.release() }
        }
    }
}

/** What the cell of a page shows besides the picture. */
class CellState(
    val number: Int,
    val selecting: Boolean,
    val selected: Boolean,
    val current: Boolean,
    val bookmarked: Boolean,
)

/**
 * One cell of the page grid: the page picture, its number, a check box while pages are being picked, a ring on the page the
 * reader is on, a bookmark mark, a "new" tag for pages that are not in the file yet. Taps and holds are the host's:
 * [onClick], and [reorder] when the cells may be dragged.
 */
@Composable
fun LazyGridItemScope.PageCell(
    session: DocSession,
    slot: PageSlot,
    state: CellState,
    thumbPx: Int,
    reorder: GridReorder?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val id = slot.id
    val floating = reorder?.floating(id) == true
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .then(if (floating) Modifier.zIndex(1f) else Modifier.animateItem())
            .graphicsLayer {
                if (floating && reorder != null) {
                    val t = reorder.translation(id)
                    translationX = t.x
                    translationY = t.y
                    shadowElevation = 12f
                    scaleX = 1.04f
                    scaleY = 1.04f
                }
            }
            .aspectRatio(CELL_ASPECT)
            .background(colors.surfaceContainerHigh, shape)
            .then(
                when {
                    state.selected -> Modifier.border(3.dp, colors.primary, shape)
                    state.current -> Modifier.border(2.dp, colors.tertiary, shape)
                    else -> Modifier
                },
            )
            .clickable(onClick = onClick)
            .then(
                if (reorder == null) Modifier else Modifier.pointerInput(id) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { at -> reorder.start(id, at) },
                        onDrag = { change, amount ->
                            change.consume()
                            reorder.drag(amount)
                        },
                        onDragEnd = { reorder.end() },
                        onDragCancel = { reorder.end() },
                    )
                },
            ),
    ) {
        if (reorder != null) PinWhileHeld(reorder, id)
        PageThumb(session, slot, thumbPx, Modifier.fillMaxSize().padding(6.dp))
        if (state.selected) Box(Modifier.fillMaxSize().background(colors.primary.copy(alpha = 0.14f), shape))
        if (state.selecting) {
            Box(
                Modifier.align(Alignment.TopStart).padding(4.dp).size(26.dp)
                    .background(Color.White.copy(alpha = 0.9f), RoundedCornerShape(5.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (state.selected) Icons.CheckBox else Icons.CheckBoxBlank,
                    if (state.selected) "Selected" else "Not selected",
                    tint = colors.primary, modifier = Modifier.size(24.dp),
                )
            }
        }
        if (state.bookmarked) {
            Icon(
                Icons.Bookmark, "Bookmarked", tint = colors.primary,
                modifier = Modifier.align(Alignment.TopEnd).size(26.dp).padding(end = 2.dp),
            )
        }
        if (slot.source !is PageSource.Original) {
            Text(
                if (slot.source is PageSource.Copy) "COPY" else "NEW", color = colors.onTertiary, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)
                    .background(colors.tertiary, RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
        Text(
            "${state.number}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp)
                .background(Color.Black.copy(alpha = 0.62f), RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 1.dp),
        )
    }
}

/** Width over height of a cell. */
const val CELL_ASPECT = 0.72f

/**
 * The picture of a page, turned by the plan's [PageSlot.turn] and fitted inside its box. Pages of the open file and of other
 * PDFs and pictures come from the session's thumbnail cache; new blank pages are drawn here.
 */
@Composable
fun PageThumb(session: DocSession, slot: PageSlot, widthPx: Int, modifier: Modifier = Modifier) {
    val src = slot.source
    val bmp: Bitmap? by produceState<Bitmap?>(null, src, widthPx, session) {
        value = when (src) {
            is PageSource.Original -> session.thumbs.page(session.file, src.index, widthPx)
            is PageSource.Copy -> session.thumbs.page(session.file, src.index, widthPx)
            is PageSource.FromPdf -> session.thumbs.page(File(src.file), src.index, widthPx)
            is PageSource.FromImage -> session.thumbs.picture(File(src.file), widthPx)
            is PageSource.Blank -> null
        }
    }
    val picture = bmp
    // The page's own size: what is known before the picture arrives keeps the cell from jumping.
    val ofFile = (src as? PageSource.Original)?.index ?: (src as? PageSource.Copy)?.index
    val natural: Pair<Float, Float> = when {
        src is PageSource.Blank -> src.spec.width to src.spec.height
        ofFile != null -> {
            val w = session.pageWidths.getOrElse(ofFile) { 0f }
            val h = session.pageHeights.getOrElse(ofFile) { 0f }
            if (w > 0f && h > 0f) w to h else picture?.let { it.width.toFloat() to it.height.toFloat() } ?: (0.707f to 1f)
        }
        else -> picture?.let { it.width.toFloat() to it.height.toFloat() } ?: (0.707f to 1f)
    }
    Canvas(modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val (pw, ph) = natural
        val sideways = (slot.turn / 90) % 2 == 1
        val ew = if (sideways) ph else pw
        val eh = if (sideways) pw else ph
        val k = min(size.width / ew, size.height / eh)
        val dw = pw * k
        val dh = ph * k
        val left = cx - dw / 2f
        val top = cy - dh / 2f
        withTransform({ rotate(slot.turn.toFloat(), pivot = Offset(cx, cy)) }) {
            when {
                src is PageSource.Blank -> drawBlank(src.spec, left, top, dw, dh, k)
                picture != null -> drawImage(
                    picture.asImageBitmap(),
                    dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                    dstSize = IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1)),
                    filterQuality = FilterQuality.Medium,
                )
                else -> drawRect(Color.White, Offset(left, top), androidx.compose.ui.geometry.Size(dw, dh))
            }
        }
    }
}

/** A new page as it will be made (see `PdfPages.makeBlank`): background colour and, for lined and grid pages, the ruling. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBlank(spec: BlankPage, left: Float, top: Float, dw: Float, dh: Float, k: Float) {
    val rgb = spec.rgb
    val r = ((rgb shr 16) and 255) / 255f
    val g = ((rgb shr 8) and 255) / 255f
    val b = (rgb and 255) / 255f
    val dark = 0.299f * r + 0.587f * g + 0.114f * b < 0.4f
    drawRect(Color(0xFF000000.toInt() or rgb), Offset(left, top), androidx.compose.ui.geometry.Size(dw, dh))
    val line = if (dark) Color(0xFF666B75) else Color(0xFF9EB3D1)
    val hair = (0.8f * k).coerceAtLeast(1f)
    when (spec.template) {
        PageTemplate.LINED -> {
            var y = 72f
            while (y < spec.height - 36f) {
                drawLine(line, Offset(left + 36f * k, top + y * k), Offset(left + dw - 36f * k, top + y * k), hair)
                y += 24f
            }
            drawLine(
                if (dark) Color(0xFFBF5959) else Color(0xFFE07373),
                Offset(left + 62f * k, top + 36f * k), Offset(left + 62f * k, top + dh - 36f * k), hair,
            )
        }
        PageTemplate.GRID -> {
            val step = 14.17f
            var x = 0f
            while (x <= spec.width) {
                drawLine(line, Offset(left + x * k, top), Offset(left + x * k, top + dh), hair * 0.6f)
                x += step
            }
            var y = 0f
            while (y <= spec.height) {
                drawLine(line, Offset(left, top + y * k), Offset(left + dw, top + y * k), hair * 0.6f)
                y += step
            }
        }
        PageTemplate.BLANK -> Unit
    }
}
