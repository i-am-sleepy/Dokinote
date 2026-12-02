package app.dokinote.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import app.dokinote.AppViewModel
import app.dokinote.data.DocActions
import app.dokinote.data.DocRef
import app.dokinote.data.PdfFile
import app.dokinote.data.Recent
import app.dokinote.data.SortKey
import app.dokinote.data.Storage
import app.dokinote.data.Thumbnails
import app.dokinote.ui.CoverThumb
import app.dokinote.ui.Icons
import app.dokinote.ui.formatDate
import app.dokinote.ui.formatSize
import java.io.File

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileRow(
    file: PdfFile, covers: Thumbnails, showFolder: Boolean,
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
        CoverThumb(covers, file.path, file.modified, Modifier.size(width = 48.dp, height = 64.dp))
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
        IconButton(onClick = onMore) { Icon(Icons.MoreVert, "File actions") }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileCard(file: PdfFile, covers: Thumbnails, onClick: () -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).combinedClickable(onClick = onClick, onLongClick = onMore).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CoverThumb(covers, file.path, file.modified, Modifier.fillMaxWidth().aspectRatio(0.72f))
        Text(
            file.name, style = MaterialTheme.typography.labelLarge, minLines = 2, maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val size = remember(file.size) { formatSize(context, file.size) }
        Text(
            size, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecentCard(recent: Recent, covers: Thumbnails, onClick: () -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.width(124.dp).clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onClick, onLongClick = onMore).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box {
            CoverThumb(covers, recent.ref.path, 0, Modifier.fillMaxWidth().aspectRatio(0.72f))
            val read = if (recent.pageCount > 0) (recent.page + 1f) / recent.pageCount else 0f
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp).height(4.dp)
                    .clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Box(
                    Modifier.fillMaxHeight().fillMaxWidth(read.coerceIn(0f, 1f))
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
        Text(
            recent.ref.name, style = MaterialTheme.typography.labelLarge, minLines = 2, maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "Page ${recent.page + 1} of ${recent.pageCount}", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** "Date v" sort menu plus list/grid toggle. */
@Composable
fun SortAndView(vm: AppViewModel) {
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

/** Long-press / overflow actions for one document. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileSheet(vm: AppViewModel, ref: DocRef, onDismiss: () -> Unit, onFolder: ((String) -> Unit)?) {
    val context = LocalContext.current
    var details by remember(ref) { mutableStateOf(false) }
    val file = ref.path?.let { File(it) }

    if (details) {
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

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Text(
                ref.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            HorizontalDivider()
            SheetAction(Icons.FileOpen, "Open") { onDismiss(); vm.open(ref) }
            if (file != null) {
                SheetAction(Icons.Share, "Share") { onDismiss(); DocActions.share(context, file, ref.name) }
                val parent = file.parent
                if (onFolder != null && parent != null && vm.hasAccess && parent.startsWith("/storage/")) {
                    SheetAction(Icons.FolderOpen, "Show in folder") { onDismiss(); onFolder(parent) }
                }
            }
            SheetAction(Icons.Info, "Details") { details = true }
            if (vm.recents.find(ref.key) != null) {
                SheetAction(Icons.Delete, "Remove from recents") { onDismiss(); vm.recents.remove(ref.key) }
            }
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
