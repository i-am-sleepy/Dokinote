package app.dokinote.ui.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.annot.Annotation
import app.dokinote.data.DocNotes
import app.dokinote.ui.Icons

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
                    label + " · p. " + (a.anchor?.page ?: 0), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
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
            Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                TextButton(onClick = { onEdit(a) }) { Text("Edit") }
                TextButton(onClick = { onShowInNote(a) }) { Text("Show in note") }
                TextButton(onClick = { onDelete(a) }) { Text("Delete", color = colors.error) }
            }
        }
    }
}
