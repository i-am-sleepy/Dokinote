package app.dokinote.ui.viewer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.annot.Annotation
import app.dokinote.data.ExtractDefaults
import app.dokinote.data.ListChoice

private enum class Kind(val label: String) { PARAGRAPH("Paragraph"), HEADING("Heading"), QUOTE("Quote"), ITEM("List item") }

/**
 * Asks what the selected text should become in the companion note: paragraph, heading, quote or list item (with its list
 * and nesting level), plus an optional comment. [onAdd] gets the role ("paragraph", "heading:2", "quote", "item"),
 * the comment, and the list choice for items.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtractSheet(
    quote: String,
    noteTitle: String?,
    lists: List<Annotation>,
    onDismiss: () -> Unit,
    onAdd: (role: String, note: String, list: ListChoice?) -> Unit,
) {
    var kind by remember { mutableStateOf(Kind.values().firstOrNull { it.name.lowercase() == ExtractDefaults.kind } ?: Kind.PARAGRAPH) }
    var heading by remember { mutableIntStateOf(ExtractDefaults.headingLevel) }
    var listId by remember { mutableStateOf(ExtractDefaults.listId?.takeIf { id -> lists.any { it.id == id } } ?: lists.lastOrNull()?.id) }
    var newTitle by remember { mutableStateOf("List ${lists.size + 1}") }
    var ordered by remember { mutableStateOf(false) }
    var level by remember { mutableIntStateOf(ExtractDefaults.level) }
    var note by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Extract to notes", style = MaterialTheme.typography.titleLarge)
            Text(
                quote, maxLines = 4, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("As", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalChips(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Kind.values().forEach { k ->
                    FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.label, maxLines = 1) })
                }
            }
            if (kind == Kind.HEADING) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (1..3).forEach { h ->
                        FilterChip(selected = heading == h, onClick = { heading = h }, label = { Text("H$h") })
                    }
                }
            }
            if (kind == Kind.ITEM) {
                Text("List", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth().horizontalChips(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    lists.forEach { l ->
                        FilterChip(
                            selected = listId == l.id, onClick = { listId = l.id },
                            label = { Text(l.title.ifBlank { "Untitled list" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                    FilterChip(selected = listId == null, onClick = { listId = null }, label = { Text("New list") })
                }
                if (listId == null) {
                    OutlinedTextField(
                        newTitle, { newTitle = it }, label = { Text("List title") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FilterChip(selected = ordered, onClick = { ordered = !ordered }, label = { Text("Numbered") })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (level == 0) "Top level" else "Nested, level ${level + 1}",
                        Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                    )
                    TextButton(onClick = { level = (level - 1).coerceAtLeast(0) }, enabled = level > 0) { Text("Outdent") }
                    TextButton(onClick = { level = (level + 1).coerceAtMost(4) }, enabled = level < 4) { Text("Indent") }
                }
            }
            OutlinedTextField(
                note, { note = it }, label = { Text("Comment (optional)") }, minLines = 2, maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                if (noteTitle != null) "Goes into the note \"$noteTitle\" in your vault."
                else "A note for this PDF will be created in the \"PDF Notes\" folder of your vault.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Button(onClick = {
                    ExtractDefaults.kind = kind.name.lowercase()
                    ExtractDefaults.headingLevel = heading
                    ExtractDefaults.listId = listId
                    ExtractDefaults.level = level
                    when (kind) {
                        Kind.PARAGRAPH -> onAdd("paragraph", note, null)
                        Kind.HEADING -> onAdd("heading:$heading", note, null)
                        Kind.QUOTE -> onAdd("quote", note, null)
                        Kind.ITEM -> onAdd("item", note, ListChoice(listId, newTitle.ifBlank { "List" }, ordered, level))
                    }
                }) { Text("Add") }
            }
        }
    }
}

@Composable
private fun Modifier.horizontalChips(): Modifier = this.then(Modifier.horizontalScroll(rememberScrollState()))
