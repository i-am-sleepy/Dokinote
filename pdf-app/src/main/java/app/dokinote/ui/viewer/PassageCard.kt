package app.dokinote.ui.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.annot.Annotation
import app.dokinote.annot.Marks
import app.dokinote.data.DocNotes
import app.dokinote.data.Prefs
import app.dokinote.ui.Icons
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * What a tap on a dotted passage shows: a small card over the page (the passage stays lit and visible) with the quote,
 * what it became in the note, and the actions. [passages] is more than one only where marks overlap; the chip steps
 * through them. The card holds no state of its own beyond which passage it shows, so a delete or edit elsewhere is
 * reflected at once.
 */
@Composable
fun PassageCard(
    passages: List<Annotation>,
    notes: DocNotes,
    index: Int,
    onIndex: (Int) -> Unit,
    onEdit: (Annotation) -> Unit,
    onShowInNote: (Annotation) -> Unit,
    onDelete: (Annotation) -> Unit,
    onClose: () -> Unit,
    prefs: Prefs,
    /** Changes a mark's colour, strength (percent) and / or type: null keeps that one. */
    onStyle: (Annotation, String?, Int?, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val a = passages.getOrNull(index) ?: return
    val list = notes.lists.firstOrNull { l -> l.items.any { it.ref == a.id } }
    val comment = (list?.items?.firstOrNull { it.ref == a.id }?.note ?: a.note).trim()
    val label = if (list != null) groupLabel(list) + " text" + topicSuffix(notes, list) else roleLabel(a) + topicSuffix(notes, a)
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label + " · p. " + (a.anchor?.pages ?: "0"), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge, color = colors.primary,
                )
                if (passages.size > 1) {
                    TextButton(onClick = { onIndex((index + 1) % passages.size) }) { Text("${index + 1} / ${passages.size}  Next") }
                }
                IconButton(onClick = onClose) { Icon(Icons.Close, "Close") }
            }
            Text(
                a.anchor?.quote?.exact.orEmpty().replace(Regex("\\s+"), " "),
                Modifier.padding(end = 12.dp), maxLines = 4, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (comment.isNotEmpty()) {
                Text(
                    comment, Modifier.padding(top = 4.dp, end = 12.dp), maxLines = 3, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, color = colors.onSurfaceVariant,
                )
            }
            if (list == null && a.mark in Marks.types) MarkStyleRow(a, prefs, onStyle)
            Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                TextButton(onClick = { onEdit(a) }) { Text("Edit") }
                TextButton(onClick = { onShowInNote(a) }) { Text("Show in note") }
                TextButton(onClick = { onDelete(a) }) { Text("Delete", color = colors.error) }
            }
        }
    }
}

/**
 * The colour and strength of a mark, changed with the windows of the annotate ribbon. A colour is saved when it is chosen
 * (the swatch follows the wheel meanwhile); a strength a moment after the slider stops, so dragging writes once.
 */
@Composable
private fun MarkStyleRow(a: Annotation, prefs: Prefs, onStyle: (Annotation, String?, Int?, String?) -> Unit) {
    val recorded = (Marks.opacityOf(a) * 100f).roundToInt()
    var color by remember(a.id, a.color) { mutableStateOf(a.color) }
    var percent by remember(a.id, recorded) { mutableIntStateOf(recorded) }
    LaunchedEffect(percent) {
        if (percent != recorded) {
            delay(450)
            onStyle(a, null, percent, null)
        }
    }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        for (k in listOf(BrushKind.HIGHLIGHT, BrushKind.UNDERLINE, BrushKind.SQUIGGLY, BrushKind.STRIKE)) {
            val icon = k.icon ?: continue
            RibbonButton(k.label, onClick = { onStyle(a, null, null, k.markType) }, selected = a.mark == k.markType, hint = HintSide.ABOVE) {
                Icon(icon, null)
            }
        }
        Box(Modifier.padding(horizontal = 4.dp)) { RibbonDivider(1.dp, 24.dp) }
        WindowButton(
            label = "Color picker",
            hint = HintSide.ABOVE,
            icon = {
                Box(
                    Modifier.size(28.dp).clip(CircleShape).background(Color(0xFF000000.toInt() or Marks.rgb(color)))
                        .border(1.dp, colors.onSurface.copy(alpha = 0.4f), CircleShape),
                )
            },
        ) {
            ColorWindow(
                current = color,
                recent = Marks.colorList(prefs.recentColors),
                favorites = Marks.colorList(prefs.favoriteColors),
                onPick = { color = it },
                onCommit = { hex ->
                    prefs.recentColors = Marks.addRecentColor(prefs.recentColors, hex)
                    onStyle(a, hex, null, null)
                },
                onFavorite = { prefs.favoriteColors = Marks.toggleColor(prefs.favoriteColors, it) },
            )
        }
        WindowButton(label = "Opacity", hint = HintSide.ABOVE, icon = { Icon(Icons.Opacity, null) }) {
            OpacityWindow(hex = color, percent = percent, onChange = { percent = it })
        }
        Text("$percent %", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    }
}
