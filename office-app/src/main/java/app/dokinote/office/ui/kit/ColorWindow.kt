package app.dokinote.office.ui.kit

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** "#rrggbb" <-> int helpers (no dependency on the PDF app's model). */
object Hex {
    fun rgb(hex: String): Int = hex.trim().removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16) ?: 0xffd600
    fun hex(rgb: Int): String = "#%06x".format(rgb and 0xFFFFFF)
}

private fun solid(hex: String) = Color(0xFF000000.toInt() or Hex.rgb(hex))

private fun toHsv(hex: String): FloatArray {
    val out = FloatArray(3)
    android.graphics.Color.colorToHSV(0xFF000000.toInt() or Hex.rgb(hex), out)
    return out
}

private fun fromHsv(hsv: FloatArray): String = Hex.hex(android.graphics.Color.HSVToColor(hsv) and 0xFFFFFF)

/** The colour grid: lighter, strong, darker, greys. The strong row holds the palette of the annotate ribbon. */
private val grid = listOf(
    listOf("#f4a7a3", "#ffcc80", "#fff59d", "#a5f3b0", "#a0f0f0", "#a9b8ff", "#f8bbd0"),
    listOf("#ff0000", "#ff6d00", "#ffd600", "#00ff00", "#00ffff", "#2979ff", "#ff4081"),
    listOf("#b71c1c", "#bf360c", "#c79100", "#00873e", "#00838f", "#1a3fa6", "#ad1457"),
    listOf("#ffffff", "#d0d0d0", "#9e9e9e", "#6b6b6b", "#424242", "#212121", "#000000"),
)

/**
 * The colour window of the annotate ribbon, in three pages like Xodo's: recent and favourite colours, a grid of
 * colours, and a custom colour (hex code, hue wheel and a square for saturation and brightness).
 * [onPick] applies a colour at once (also while dragging); [onCommit] says the choice is final, so it joins Recent.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorWindow(
    current: String,
    recent: List<String>,
    favorites: List<String>,
    onPick: (String) -> Unit,
    onCommit: (String) -> Unit,
    onFavorite: (String) -> Unit,
) {
    val pager = rememberPagerState(initialPage = if (recent.isEmpty() && favorites.isEmpty()) 1 else 0, pageCount = { 3 })
    Column(Modifier.width(284.dp).padding(14.dp)) {
        HorizontalPager(pager, Modifier.fillMaxWidth().height(262.dp), verticalAlignment = Alignment.Top) { page ->
            when (page) {
                0 -> SavedPage(current, recent, favorites, onPick, onCommit, onFavorite)
                1 -> GridPage(current, onPick, onCommit)
                else -> CustomPage(current, onPick, onCommit)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.Center) {
            repeat(3) { i ->
                Box(
                    Modifier.padding(4.dp).size(8.dp).clip(CircleShape).background(
                        if (pager.currentPage == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
                    ),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Swatch(hex: String, selected: Boolean, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, size: Dp = 32.dp) {
    val ring = MaterialTheme.colorScheme.onSurface
    Box(
        Modifier.size(size).clip(CircleShape).background(solid(hex))
            .border(if (selected) 3.dp else 1.dp, if (selected) ring else ring.copy(alpha = 0.25f), CircleShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SavedPage(
    current: String, recent: List<String>, favorites: List<String>,
    onPick: (String) -> Unit, onCommit: (String) -> Unit, onFavorite: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text("Favorites", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            favorites.forEach { hex ->
                Swatch(hex, selected = hex.equals(current, ignoreCase = true), onClick = {
                    onPick(hex)
                    onCommit(hex)
                }, onLongClick = { onFavorite(hex) })
            }
            val kept = favorites.any { it.equals(current, ignoreCase = true) }
            Box(
                Modifier.size(32.dp).clip(CircleShape)
                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                    .clickable(enabled = !kept) { onFavorite(current) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Add, "Add the current colour to the favorites", Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (favorites.isEmpty()) "Tap + to keep the current colour" else "Long-press a favorite to remove it",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        Text("Recent", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            recent.forEach { hex ->
                Swatch(hex, selected = hex.equals(current, ignoreCase = true), onClick = {
                    onPick(hex)
                    onCommit(hex)
                })
            }
        }
        if (recent.isEmpty()) {
            Text(
                "Colours you choose show up here",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun GridPage(current: String, onPick: (String) -> Unit, onCommit: (String) -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        grid.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                row.forEach { hex ->
                    Swatch(hex, selected = hex.equals(current, ignoreCase = true), onClick = {
                        onPick(hex)
                        onCommit(hex)
                    })
                }
            }
        }
    }
}

@Composable
private fun CustomPage(current: String, onPick: (String) -> Unit, onCommit: (String) -> Unit) {
    var hsv by remember { mutableStateOf(toHsv(current)) }
    var text by remember { mutableStateOf(current.removePrefix("#").uppercase()) }
    var emitted by remember { mutableStateOf(current.lowercase()) }
    // A colour chosen on another page shows here too; the colours this page made itself must not reset the wheel.
    LaunchedEffect(current) {
        if (!current.equals(emitted, ignoreCase = true)) {
            hsv = toHsv(current)
            text = current.removePrefix("#").uppercase()
            emitted = current.lowercase()
        }
    }
    val pick by rememberUpdatedState(onPick)
    val commit by rememberUpdatedState(onCommit)
    fun emit(next: FloatArray, last: Boolean) {
        hsv = next
        val hex = fromHsv(next)
        emitted = hex
        text = hex.removePrefix("#").uppercase()
        pick(hex)
        if (last) commit(hex)
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = text,
                onValueChange = { t ->
                    val clean = t.uppercase().filter { it in "0123456789ABCDEF" }.take(6)
                    text = clean
                    if (clean.length == 6) emit(toHsv("#$clean"), true)
                },
                prefix = { Text("#") },
                singleLine = true,
                label = { Text("Hex colour") },
                modifier = Modifier.weight(1f),
            )
            Box(Modifier.width(56.dp).height(40.dp).clip(RoundedCornerShape(8.dp)).background(solid(fromHsv(hsv))))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            HueWheel(
                hue = hsv[0], modifier = Modifier.size(132.dp),
                onChange = { h -> emit(floatArrayOf(h, hsv[1], hsv[2]), false) },
                onEnd = { commit(fromHsv(hsv)) },
            )
            SaturationSquare(
                hsv = hsv, modifier = Modifier.size(104.dp),
                onChange = { s, v -> emit(floatArrayOf(hsv[0], s, v), false) },
                onEnd = { commit(fromHsv(hsv)) },
            )
        }
    }
}

private fun wheelAngle(p: Offset, size: IntSize): Float {
    val deg = Math.toDegrees(atan2((p.y - size.height / 2f).toDouble(), (p.x - size.width / 2f).toDouble())).toFloat()
    return (deg + 360f) % 360f
}

@Composable
private fun HueWheel(hue: Float, modifier: Modifier, onChange: (Float) -> Unit, onEnd: () -> Unit) {
    val change by rememberUpdatedState(onChange)
    val end by rememberUpdatedState(onEnd)
    val ringColors = remember { (0..6).map { Color.hsv((it * 60f) % 360f, 1f, 1f) } }
    Canvas(
        modifier
            .pointerInput(Unit) {
                detectTapGestures(onTap = {
                    change(wheelAngle(it, size))
                    end()
                })
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { change(wheelAngle(it, size)) },
                    onDragEnd = { end() },
                    onDragCancel = { end() },
                    onDrag = { c, _ ->
                        change(wheelAngle(c.position, size))
                        c.consume()
                    },
                )
            },
    ) {
        val ring = 22.dp.toPx()
        val r = min(size.width, size.height) / 2f - ring / 2f
        drawCircle(brush = Brush.sweepGradient(ringColors, center), radius = r, style = Stroke(width = ring))
        val a = Math.toRadians(hue.toDouble())
        val knob = Offset(center.x + (cos(a) * r).toFloat(), center.y + (sin(a) * r).toFloat())
        drawCircle(Color.hsv(hue, 1f, 1f), radius = ring / 2f, center = knob)
        drawCircle(Color.White, radius = ring / 2f, center = knob, style = Stroke(width = 3.dp.toPx()))
    }
}

@Composable
private fun SaturationSquare(hsv: FloatArray, modifier: Modifier, onChange: (Float, Float) -> Unit, onEnd: () -> Unit) {
    val change by rememberUpdatedState(onChange)
    val end by rememberUpdatedState(onEnd)
    val hueColor = Color.hsv(hsv[0], 1f, 1f)
    Canvas(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .pointerInput(Unit) {
                detectTapGestures(onTap = {
                    change((it.x / size.width).coerceIn(0f, 1f), 1f - (it.y / size.height).coerceIn(0f, 1f))
                    end()
                })
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { change((it.x / size.width).coerceIn(0f, 1f), 1f - (it.y / size.height).coerceIn(0f, 1f)) },
                    onDragEnd = { end() },
                    onDragCancel = { end() },
                    onDrag = { c, _ ->
                        change((c.position.x / size.width).coerceIn(0f, 1f), 1f - (c.position.y / size.height).coerceIn(0f, 1f))
                        c.consume()
                    },
                )
            },
    ) {
        drawRect(Brush.horizontalGradient(listOf(Color.White, hueColor)))
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
        val p = Offset(hsv[1] * size.width, (1f - hsv[2]) * size.height)
        drawCircle(Color.Black.copy(alpha = 0.4f), radius = 10.dp.toPx(), center = p, style = Stroke(width = 1.dp.toPx()))
        drawCircle(Color.White, radius = 8.dp.toPx(), center = p, style = Stroke(width = 2.5f.dp.toPx()))
    }
}

/** How strong the mark paints: a slider and a sample of the colour over white with black text, like a marker. */
@Composable
fun OpacityWindow(hex: String, percent: Int, onChange: (Int) -> Unit) {
    Column(Modifier.width(250.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Opacity", style = MaterialTheme.typography.titleSmall)
            Text("$percent %", style = MaterialTheme.typography.titleSmall)
        }
        Slider(value = percent.toFloat(), onValueChange = { onChange(it.roundToInt()) }, valueRange = 5f..100f)
        Box(
            Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(8.dp)).background(Color.White),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(Modifier.padding(start = 12.dp).background(solid(hex).copy(alpha = percent / 100f))) {
                Text("Sample text", color = Color.Black, modifier = Modifier.padding(horizontal = 4.dp))
            }
        }
    }
}
