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

private enum class Kind(val label: String) {
    PARAGRAPH("Paragraph"), HEADING("Heading"), QUOTE("Quote"), ITEM("List"), LINE("Line"), FLOW("Flow"),
}

/** Lists, lines and flows are all list records; the style tells them apart. */
private fun Kind.holds(a: Annotation): Boolean = when (this) {
    Kind.ITEM -> a.style.isEmpty()
    Kind.LINE -> a.style == "line"
    Kind.FLOW -> a.style == "flow" || a.style == "vflow"
    else -> false
}

/**
 * Asks what the selected text should become in the companion note: paragraph, heading, quote, list item (with its list
 * and nesting level), or a part of a line or flow (texts side by side, with a gap or with arrows), plus an optional
 * comment. [onAdd] gets the role ("paragraph", "heading:2", "quote", "item"), the comment, and the group choice.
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
    // The group changed last is the default, so the next extract joins it (the next text lands next to the last one).
    val groups = lists.filter { kind.holds(it) }
    var groupId by remember(kind) { mutableStateOf(groups.lastOrNull()?.id) }
    var newTitle by remember(kind) { mutableStateOf(if (kind == Kind.ITEM) "List ${groups.size + 1}" else "") }
    var ordered by remember { mutableStateOf(false) }
    var vertical by remember { mutableStateOf(ExtractDefaults.vertical) }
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
            if (kind == Kind.ITEM || kind == Kind.LINE || kind == Kind.FLOW) {
                val noun = kind.label
                Text(noun, style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth().horizontalChips(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    groups.forEachIndexed { i, l ->
                        FilterChip(
                            selected = groupId == l.id, onClick = { groupId = l.id },
                            label = { Text(l.title.ifBlank { "$noun ${i + 1}" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                    FilterChip(selected = groupId == null, onClick = { groupId = null }, label = { Text("New $noun") })
                }
                if (kind == Kind.LINE) {
                    Text(
                        "Texts sit side by side with a gap. Only the first one gets a page link.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (kind == Kind.FLOW) {
                    Text(
                        "Texts follow each other with arrows. Only the first one gets a page link.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (groupId == null) {
                    OutlinedTextField(
                        newTitle, { newTitle = it },
                        label = { Text(if (kind == Kind.ITEM) "List title" else "Title (optional)") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    if (kind == Kind.ITEM) {
                        FilterChip(selected = ordered, onClick = { ordered = !ordered }, label = { Text("Numbered") })
                    }
                    if (kind == Kind.FLOW) {
                        FilterChip(selected = vertical, onClick = { vertical = !vertical }, label = { Text("Top to bottom") })
                    }
                }
                if (kind == Kind.ITEM) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (level == 0) "Top level" else "Nested, level ${level + 1}",
                            Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                        )
                        TextButton(onClick = { level = (level - 1).coerceAtLeast(0) }, enabled = level > 0) { Text("Outdent") }
                        TextButton(onClick = { level = (level + 1).coerceAtMost(4) }, enabled = level < 4) { Text("Indent") }
                    }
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
                    ExtractDefaults.level = level
                    ExtractDefaults.vertical = vertical
                    when (kind) {
                        Kind.PARAGRAPH -> onAdd("paragraph", note, null)
                        Kind.HEADING -> onAdd("heading:$heading", note, null)
                        Kind.QUOTE -> onAdd("quote", note, null)
                        Kind.ITEM -> onAdd("item", note, ListChoice(groupId, newTitle.ifBlank { "List" }, ordered, level, ""))
                        Kind.LINE -> onAdd("item", note, ListChoice(groupId, newTitle.trim(), false, 0, "line"))
                        Kind.FLOW -> onAdd("item", note, ListChoice(groupId, newTitle.trim(), false, 0, if (vertical) "vflow" else "flow"))
                    }
                }) { Text("Add") }
            }
        }
    }
}

@Composable
private fun Modifier.horizontalChips(): Modifier = this.then(Modifier.horizontalScroll(rememberScrollState()))
