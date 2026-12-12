package app.dokinote.ui.viewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.annot.Annotation
import app.dokinote.annot.Marks
import app.dokinote.data.DocNotes
import app.dokinote.ui.Icons

/** One row of the panel: a plain extract, or a list / line / flow with its items. */
internal sealed class Entry(val page: Int, val offset: Int) {
    class Single(val a: Annotation) : Entry(a.anchor!!.page, a.anchor!!.start)
    class Group(val list: Annotation, val items: List<Annotation>, page: Int, offset: Int) : Entry(page, offset)
}

internal sealed class Confirm {
    class One(val a: Annotation) : Confirm()
    class Whole(val list: Annotation) : Confirm()
    /** A row of a note view, which may come from another PDF or have no record any more. */
    class Block(val id: String, val text: String, val other: String, val marks: Int, val topic: String) : Confirm()
    object All : Confirm()
}

internal fun roleLabel(a: Annotation) = when {
    a.mark.isNotEmpty() -> Marks.label(a.mark).ifEmpty { "Paragraph" }
    a.role == "quote" -> "Quote"
    a.role.startsWith("heading:") -> "Heading " + a.role.substringAfter(':')
    else -> "Paragraph"
}

/** " → Topic title" for an extract that goes into a topic note. */
internal fun topicSuffix(notes: DocNotes, a: Annotation): String =
    if (a.topic.isEmpty()) "" else " \u2192 " + (notes.topicTitle(a.topic) ?: "topic note")

internal fun groupLabel(l: Annotation) = when (l.style) {
    "line" -> "Line"
    "flow" -> "Flow →"
    "vflow" -> "Flow ↓"
    else -> if (l.ordered) "Numbered list" else "List"
}

internal fun entries(notes: DocNotes): List<Entry> {
    val byId = notes.extracts.associateBy { it.id }
    val out = ArrayList<Entry>()
    notes.extracts.filter { it.role != "item" }.forEach { out.add(Entry.Single(it)) }
    for (l in notes.lists) {
        val items = l.items.mapNotNull { byId[it.ref] }
        if (items.isEmpty()) continue
        val first = items.minWith(compareBy({ it.anchor!!.page }, { it.anchor!!.start })).anchor!!
        out.add(Entry.Group(l, items, first.page, first.start))
    }
    return out.sortedWith(compareBy({ it.page }, { it.offset }))
}

/** What the extract dialogs are about right now (one at a time): a delete confirmation, the edit form or the rename form. */
internal class ExtractDialogState {
    var confirm by mutableStateOf<Confirm?>(null)
    var editing by mutableStateOf<Annotation?>(null)
    var renaming by mutableStateOf<Annotation?>(null)
}

/**
 * Everything extracted from this PDF, in page order, as the "Everything from this PDF" view of the Note view: tap to jump
 * to the passage, the row menu edits, moves or deletes it. Lists show their items below them. Dialogs are in [ExtractDialogs].
 */
@Composable
internal fun ExtractsList(
    notes: DocNotes,
    all: List<Entry>,
    dialogs: ExtractDialogState,
    onJump: (Annotation) -> Unit,
    onMove: (listId: String, ref: String, delta: Int) -> Unit,
    onOpenNote: (relativePath: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier.fillMaxWidth()) {
        if (all.isEmpty()) {
            item {
                Text(
                    "Nothing extracted from this PDF yet. Select text, then tap Extract to notes.",
                    Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        for (e in all) {
            when (e) {
                is Entry.Single -> item(key = e.a.id) {
                    Row0(
                        page = e.a.anchor!!.page, title = e.a.anchor!!.quote.exact,
                        detail = roleLabel(e.a) + topicSuffix(notes, e.a) + (if (e.a.note.isNotBlank()) ": " + e.a.note.trim() else ""),
                        indent = 0,
                        onClick = { onJump(e.a) }, onDelete = { dialogs.confirm = Confirm.One(e.a) },
                        actions = listOfNotNull(
                            "Edit" to { dialogs.editing = e.a },
                            notes.notePathOf(e.a)?.let { p -> "Open note in Obsidian" to { onOpenNote(p) } },
                        ),
                    )
                }
                is Entry.Group -> {
                    item(key = e.list.id) {
                        Row0(
                            page = e.page,
                            title = (e.list.title.ifBlank { groupLabel(e.list) }),
                            detail = groupLabel(e.list) + topicSuffix(notes, e.list) + " · " + e.items.size + (if (e.items.size == 1) " text" else " texts"),
                            indent = 0, bold = true,
                            onClick = { onJump(e.items.first()) },
                            onDelete = { dialogs.confirm = Confirm.Whole(e.list) },
                            actions = listOfNotNull(
                                "Rename" to { dialogs.renaming = e.list },
                                notes.notePathOf(e.list)?.let { p -> "Open note in Obsidian" to { onOpenNote(p) } },
                            ),
                        )
                    }
                    items(e.items, key = { it.id }) { a ->
                        val it0 = e.list.items.firstOrNull { it.ref == a.id }
                        val at = e.list.items.indexOfFirst { it.ref == a.id }
                        Row0(
                            page = a.anchor!!.page, title = a.anchor!!.quote.exact,
                            detail = if (it0 != null && it0.note.isNotBlank()) it0.note.trim() else "",
                            indent = 20,
                            onClick = { onJump(a) }, onDelete = { dialogs.confirm = Confirm.One(a) },
                            actions = listOfNotNull(
                                "Edit" to { dialogs.editing = a },
                                if (at > 0) "Move up" to { onMove(e.list.id, a.id, -1) } else null,
                                if (at >= 0 && at < e.list.items.size - 1) "Move down" to { onMove(e.list.id, a.id, 1) } else null,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/** The dialogs of [dialogs]; [total] is the number of extracts shown in "Delete all". */
@Composable
internal fun ExtractDialogs(
    notes: DocNotes,
    dialogs: ExtractDialogState,
    total: Int,
    onDelete: (Annotation) -> Unit,
    onClear: () -> Unit,
    onEdit: (id: String, role: String?, note: String?, level: Int?) -> Unit,
    onRename: (listId: String, title: String) -> Unit,
    onDeleteBlock: (topicId: String, blockId: String) -> Unit,
    /** False when the user switched the question off (Settings): one text is then deleted at once. */
    askFirst: Boolean = true,
) {
    when (val c = dialogs.confirm) {
        null -> Unit
        is Confirm.One -> if (askFirst) ConfirmDialog(
            "Delete this extract?", c.a.anchor?.quote?.exact.orEmpty(),
            onDismiss = { dialogs.confirm = null }, onYes = { dialogs.confirm = null; onDelete(c.a) },
        ) else LaunchedEffect(c) {
            dialogs.confirm = null
            onDelete(c.a)
        }
        is Confirm.Whole -> ConfirmDialog(
            "Delete this ${groupLabel(c.list).lowercase()} and its ${c.list.items.size} texts?", c.list.title,
            onDismiss = { dialogs.confirm = null }, onYes = { dialogs.confirm = null; onDelete(c.list) },
        )
        is Confirm.Block -> if (askFirst) ConfirmDialog(
            when {
                c.other.isNotEmpty() -> "Delete this text from ${c.other}?"
                c.marks == 1 -> "Delete this and the mark on it?"
                c.marks > 1 -> "Delete this and the ${c.marks} marks on it?"
                else -> "Delete this from the note?"
            },
            c.text,
            onDismiss = { dialogs.confirm = null }, onYes = { dialogs.confirm = null; onDeleteBlock(c.topic, c.id) },
        ) else LaunchedEffect(c) {
            dialogs.confirm = null
            onDeleteBlock(c.topic, c.id)
        }
        Confirm.All -> ConfirmDialog(
            "Delete all $total extracts of this PDF?", "",
            onDismiss = { dialogs.confirm = null }, onYes = { dialogs.confirm = null; onClear() },
        )
    }
    dialogs.renaming?.let { l ->
        RenameDialog(l.title, onDismiss = { dialogs.renaming = null }, onSave = { t -> dialogs.renaming = null; onRename(l.id, t) })
    }
    dialogs.editing?.let { a ->
        EditDialog(
            a, notes.lists.firstOrNull { l -> l.items.any { it.ref == a.id } },
            onDismiss = { dialogs.editing = null },
            onSave = { role, note, level -> dialogs.editing = null; onEdit(a.id, role, note, level) },
        )
    }
}

@Composable
private fun Row0(
    page: Int, title: String, detail: String, indent: Int, bold: Boolean = false,
    onClick: () -> Unit, onDelete: () -> Unit, actions: List<Pair<String, () -> Unit>> = emptyList(),
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(start = (12 + indent).dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "p.$page", Modifier.widthIn(min = 36.dp),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
        )
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text(
                title.replace(Regex("\\s+"), " "), maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = if (bold) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
            )
            if (detail.isNotBlank()) {
                Text(
                    detail, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.MoreVert, "More") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for ((label, run) in actions) {
                    DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; run() })
                }
                DropdownMenuItem(
                    text = { Text("Delete") }, leadingIcon = { Icon(Icons.Delete, null) },
                    onClick = { menu = false; onDelete() },
                )
            }
        }
    }
}

@Composable
internal fun ConfirmDialog(title: String, detail: String, onDismiss: () -> Unit, onYes: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (detail.isNotBlank()) Text(detail, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Text(
                    "It is removed from the note too. If you edited that part of the note, your edit is kept in the vault history.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onYes) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun EditDialog(
    a: Annotation, list: Annotation?, onDismiss: () -> Unit,
    onSave: (role: String?, note: String?, level: Int?) -> Unit,
) {
    val item = list?.items?.firstOrNull { it.ref == a.id }
    var note by remember { mutableStateOf(item?.note ?: a.note) }
    var role by remember { mutableStateOf(a.role) }
    var level by remember { mutableIntStateOf(item?.level ?: 0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit extract") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    a.anchor?.quote?.exact.orEmpty().replace(Regex("\\s+"), " "), maxLines = 3, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (item == null && a.mark.isEmpty()) { // a mark stays a paragraph: it is a mark, not a kind of text
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("paragraph" to "Paragraph", "heading:1" to "H1", "heading:2" to "H2", "heading:3" to "H3", "quote" to "Quote")
                            .forEach { (r, label) ->
                                FilterChip(selected = role == r, onClick = { role = r }, label = { Text(label) })
                            }
                    }
                } else if (list != null && list.style.isEmpty()) {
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
                    note, { note = it }, label = { Text("Comment") }, minLines = 2, maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(if (item == null) role else null, note, if (item != null) level else null) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RenameDialog(title: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(title) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename") },
        text = { OutlinedTextField(text, { text = it }, label = { Text("Title (may be empty)") }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
