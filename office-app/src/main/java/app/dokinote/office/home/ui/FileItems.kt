package app.dokinote.office.home.ui

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.office.home.HomeModel
import app.dokinote.office.home.data.DocActions
import app.dokinote.office.home.data.DocFile
import app.dokinote.office.home.data.DocRef
import app.dokinote.office.home.data.Kind
import app.dokinote.office.home.data.Recent
import app.dokinote.office.home.data.SortKey
import app.dokinote.office.home.data.Storage
import java.io.File

@Composable
private fun StarButton(vm: HomeModel, path: String) {
    val on = vm.stars.has(path)
    IconButton(onClick = { vm.stars.toggle(path) }) {
        Icon(
            if (on) HomeIcons.Star else HomeIcons.StarOutline,
            if (on) "Remove star" else "Add star",
            tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileRow(
    file: DocFile, vm: HomeModel, showFolder: Boolean,
    onClick: () -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onClick, onLongClick = onMore)
            .padding(start = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CoverThumb(vm.covers, file.path, file.modified, file.kind, Modifier.size(width = 48.dp, height = 64.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(file.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val meta = remember(file.path, file.size, file.modified, showFolder) {
                listOfNotNull(
                    if (showFolder) Storage.folderName(file.folder) else null,
                    formatSize(context, file.size),
                    formatDate(file.modified),
                ).joinToString(" · ")
            }
            Text(
                meta, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        StarButton(vm, file.path)
        IconButton(onClick = onMore) { Icon(Icons.MoreVert, "File actions") }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileCard(file: DocFile, vm: HomeModel, onClick: () -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).combinedClickable(onClick = onClick, onLongClick = onMore).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box {
            CoverThumb(vm.covers, file.path, file.modified, file.kind, Modifier.fillMaxWidth().aspectRatio(0.72f))
            if (vm.stars.has(file.path)) {
                Icon(
                    HomeIcons.Star, "Starred", Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Text(
            file.name, style = MaterialTheme.typography.labelLarge, minLines = 2, maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val size = remember(file.size) { formatSize(context, file.size) }
        Text(size, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecentCard(recent: Recent, vm: HomeModel, onClick: () -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
    val kind = recent.ref.kind ?: Kind.WORD
    Column(
        modifier.width(124.dp).clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onClick, onLongClick = onMore).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CoverThumb(vm.covers, recent.ref.path, 0, kind, Modifier.fillMaxWidth().aspectRatio(0.72f))
        Text(
            recent.ref.name, style = MaterialTheme.typography.labelLarge, minLines = 2, maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            formatDate(recent.openedAt), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** "Date v" sort menu plus list/grid toggle. */
@Composable
fun SortAndView(vm: HomeModel) {
    val prefs = vm.prefs
    var open by remember { mutableStateOf(false) }
    val labels = mapOf(SortKey.DATE to "Date", SortKey.NAME to "Name", SortKey.SIZE to "Size")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box {
            TextButton(onClick = { open = true }) {
                Icon(Icons.Sort, null, Modifier.size(18.dp))
                Text("  " + labels.getValue(prefs.sortKey))
                Icon(
                    if (prefs.sortReversed) Icons.ArrowUpward else Icons.ArrowDownward,
                    if (prefs.sortReversed) "Reversed order" else "Normal order",
                    Modifier.padding(start = 4.dp).size(16.dp),
                )
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                SortKey.entries.forEach { key ->
                    DropdownMenuItem(
                        text = { Text(labels.getValue(key)) },
                        trailingIcon = { if (key == prefs.sortKey) Icon(Icons.Check, "Selected") },
                        onClick = {
                            // Choosing the active key again flips the direction.
                            if (prefs.sortKey == key) prefs.sortReversed = !prefs.sortReversed
                            else {
                                prefs.sortKey = key
                                prefs.sortReversed = false
                            }
                            open = false
                        },
                    )
                }
            }
        }
        IconButton(onClick = { prefs.gridView = !prefs.gridView }) {
            Icon(
                if (prefs.gridView) Icons.ViewList else Icons.GridView,
                if (prefs.gridView) "Show as list" else "Show as grid",
            )
        }
    }
}

private enum class Sheet { MENU, DETAILS, RENAME, DELETE }

/** Long-press / overflow actions for one document. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileSheet(vm: HomeModel, ref: DocRef, onDismiss: () -> Unit, onFolder: ((String) -> Unit)?) {
    val context = LocalContext.current
    var mode by remember(ref) { mutableStateOf(Sheet.MENU) }
    val file = ref.path?.let { File(it) }

    when (mode) {
        Sheet.DETAILS -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
                title = { Text(ref.name) },
                text = {
                    Text(
                        if (file != null) "Location\n${file.parent}\n\nSize\n${formatSize(context, file.length())}" +
                            "\n\nModified\n${formatDate(file.lastModified())}"
                        else "Opened from another app."
                    )
                },
            )
            return
        }
        Sheet.RENAME -> {
            if (file != null) {
                var text by remember { mutableStateOf(file.nameWithoutExtension) }
                AlertDialog(
                    onDismissRequest = onDismiss,
                    title = { Text("Rename") },
                    text = {
                        OutlinedTextField(
                            value = text, onValueChange = { text = it }, singleLine = true, label = { Text("Name") },
                            suffix = { if (file.extension.isNotEmpty()) Text("." + file.extension) },
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            val error = vm.rename(file, text)
                            if (error != null) Toast.makeText(context, error, Toast.LENGTH_SHORT).show() else onDismiss()
                        }) { Text("Rename") }
                    },
                    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
                )
            }
            return
        }
        Sheet.DELETE -> {
            if (file != null) {
                AlertDialog(
                    onDismissRequest = onDismiss,
                    title = { Text("Delete this file?") },
                    text = { Text("${ref.name} will be removed from your phone. This cannot be undone.") },
                    confirmButton = {
                        TextButton(onClick = {
                            val ok = vm.delete(file)
                            if (!ok) Toast.makeText(context, "Could not delete this file", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }) { Text("Delete") }
                    },
                    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
                )
            }
            return
        }
        Sheet.MENU -> Unit
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Text(
                ref.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            HorizontalDivider()
            SheetAction(Icons.FileOpen, "Open") { onDismiss(); vm.open(context, ref) }
            if (file != null) {
                val starred = vm.stars.has(file.path)
                SheetAction(
                    if (starred) HomeIcons.StarOutline else HomeIcons.Star,
                    if (starred) "Remove star" else "Add star",
                ) { onDismiss(); vm.stars.toggle(file.path) }
                SheetAction(Icons.Share, "Share") { onDismiss(); DocActions.share(context, file) }
                SheetAction(HomeIcons.Edit, "Rename") { mode = Sheet.RENAME }
                SheetAction(HomeIcons.Copy, "Duplicate") {
                    onDismiss()
                    val error = vm.duplicate(file)
                    if (error != null) Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
                }
                SheetAction(Icons.OpenInNew, "Open with another app") { onDismiss(); DocActions.openWith(context, ref) }
                val parent = file.parent
                if (onFolder != null && parent != null && vm.hasAccess && parent.startsWith("/storage/")) {
                    SheetAction(Icons.FolderOpen, "Show in folder") { onDismiss(); onFolder(parent) }
                }
            }
            SheetAction(Icons.Info, "Details") { mode = Sheet.DETAILS }
            if (vm.recents.find(ref.key) != null) {
                SheetAction(Icons.History, "Remove from recents") { onDismiss(); vm.recents.remove(ref.key) }
            }
            if (file != null) SheetAction(Icons.Delete, "Delete") { mode = Sheet.DELETE }
        }
    }
}

@Composable
private fun SheetAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Asks for a name, then creates a blank Word document and opens it. */
@Composable
fun NewDocDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var text by remember { mutableStateOf("Document") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Word document") },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true, label = { Text("Name") },
                suffix = { Text(".docx") },
            )
        },
        confirmButton = { TextButton(onClick = { onCreate(text) }) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
