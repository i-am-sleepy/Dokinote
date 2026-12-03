package app.dokinote.ui.viewer

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.data.Storage
import app.dokinote.ui.Icons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Finds Obsidian vaults (folders with a `.obsidian` folder) on the phone, a few levels deep. */
object VaultScan {
    fun find(roots: List<String>, maxDepth: Int = 3, maxFolders: Int = 6000): List<File> {
        val found = ArrayList<File>()
        var visited = 0
        fun walk(dir: File, depth: Int) {
            if (visited++ > maxFolders) return
            if (File(dir, ".obsidian").isDirectory) {
                found.add(dir)
                return
            }
            if (depth >= maxDepth) return
            val children = dir.listFiles { f -> f.isDirectory && !f.name.startsWith(".") && f.name != "Android" } ?: return
            for (c in children.sortedBy { it.name.lowercase() }) walk(c, depth + 1)
        }
        for (r in roots) walk(File(r), 0)
        return found
    }
}

/** Picks the vault folder: detected vaults first, otherwise browse storage. Needs the All files access the app has. */
@Composable
fun VaultPicker(onPick: (File) -> Unit, onDismiss: () -> Unit) {
    val context: Context = LocalContext.current
    val roots = remember { Storage.roots(context) }
    var dir by remember { mutableStateOf<File?>(null) }
    val found by produceState<List<File>?>(null) { value = withContext(Dispatchers.IO) { VaultScan.find(roots) } }
    val here = dir
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Obsidian vault folder") },
        text = {
            Column(Modifier.heightIn(max = 380.dp)) {
                if (here == null) {
                    val vaults = found
                    when {
                        vaults == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        else -> LazyColumn {
                            if (vaults.isNotEmpty()) item {
                                Text("Found on this phone", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(vertical = 8.dp))
                            }
                            items(vaults) { v -> FolderRow(v.name, v.parent.orEmpty(), vault = true) { onPick(v) } }
                            item {
                                Text("Browse", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                            }
                            items(roots) { r -> FolderRow(Storage.folderName(r), r, vault = false) { dir = File(r) } }
                        }
                    }
                } else {
                    Text(here.absolutePath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val children = remember(here) {
                        here.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }?.sortedBy { it.name.lowercase() }.orEmpty()
                    }
                    LazyColumn {
                        item {
                            val parent = here.parentFile
                            FolderRow("..", "Up", vault = false) { dir = if (here.absolutePath in roots || parent == null) null else parent }
                        }
                        items(children) { c ->
                            FolderRow(c.name, "", vault = File(c, ".obsidian").isDirectory) { dir = c }
                        }
                    }
                }
            }
        },
        confirmButton = { if (here != null) TextButton(onClick = { onPick(here) }) { Text("Use this folder") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun FolderRow(name: String, detail: String, vault: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(if (vault) Icons.AutoStories else Icons.Folder, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = if (vault && detail.isEmpty()) "Obsidian vault" else detail
            if (sub.isNotEmpty()) Text(
                sub, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
