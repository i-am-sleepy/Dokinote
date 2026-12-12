package app.dokinote.office.home.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.office.home.HomeModel
import app.dokinote.office.home.data.DocFile
import app.dokinote.office.home.data.DocRef
import app.dokinote.office.home.data.Kind
import app.dokinote.office.home.data.Storage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private class SubFolder(val path: String, val name: String, val docs: Int)
private class Listing(val folders: List<SubFolder>, val files: List<DocFile>)

/** Live listing of one directory. [path] "" lists the storage volumes. */
private fun list(path: String, roots: List<String>, index: List<DocFile>): Listing {
    fun count(dir: String) = index.count { it.path.startsWith("$dir/") }
    if (path.isEmpty()) return Listing(roots.map { SubFolder(it, Storage.folderName(it), count(it)) }, emptyList())
    val children = File(path).listFiles() ?: emptyArray()
    val folders = ArrayList<SubFolder>()
    val files = ArrayList<DocFile>()
    for (c in children) {
        if (c.name.startsWith(".")) continue
        if (c.isDirectory) folders.add(SubFolder(c.path, c.name, count(c.path)))
        else if (Kind.ofName(c.name) != null && !c.name.startsWith("~$")) {
            files.add(DocFile(c.path, c.name, c.length(), c.lastModified()))
        }
    }
    folders.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    return Listing(folders, files)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun FolderScreen(vm: HomeModel, path: String) {
    val context = LocalContext.current
    val prefs = vm.prefs
    var actionsFor by remember { mutableStateOf<DocRef?>(null) }
    val index = vm.index.files
    val listing by produceState<Listing?>(null, path, index, vm.hasAccess) {
        value = withContext(Dispatchers.IO) { list(path, Storage.roots(context), index) }
    }
    val files = remember(listing, prefs.sortKey, prefs.sortReversed) {
        sortFiles(listing?.files ?: emptyList(), prefs.sortKey, prefs.sortReversed)
    }
    val title = if (path.isEmpty()) "Storage" else Storage.folderName(path)

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.ArrowBack, "Back") } },
                    actions = { SortAndView(vm) },
                )
                Breadcrumbs(path, Storage.roots(context)) { vm.replaceFolder(it) }
            }
        },
    ) { padding ->
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        LazyVerticalGrid(
            columns = if (prefs.gridView) GridCells.Adaptive(104.dp) else GridCells.Fixed(1),
            modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = bottom + 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(if (prefs.gridView) 12.dp else 0.dp),
        ) {
            items(listing?.folders ?: emptyList(), key = { it.path }, span = { GridItemSpan(maxLineSpan) }) { f ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { vm.openFolder(f.path) }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(22.dp),
                ) {
                    Icon(Icons.Folder, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(
                        f.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (f.docs > 0) Text(
                        "${f.docs}", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Icon(Icons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (prefs.gridView) {
                items(files, key = { it.path }) { f ->
                    FileCard(f, vm, onClick = { vm.open(context, f.ref) }, onMore = { actionsFor = f.ref })
                }
            } else {
                items(files, key = { it.path }, span = { GridItemSpan(maxLineSpan) }) { f ->
                    FileRow(
                        f, vm, showFolder = false,
                        onClick = { vm.open(context, f.ref) }, onMore = { actionsFor = f.ref },
                    )
                }
            }
            val l = listing
            if (l != null && l.folders.isEmpty() && l.files.isEmpty()) {
                item(key = "#empty", span = { GridItemSpan(maxLineSpan) }) {
                    Message(Icons.FolderOpen, "No folders or documents here")
                }
            }
        }
    }

    actionsFor?.let { ref -> FileSheet(vm, ref, onDismiss = { actionsFor = null }, onFolder = null) }
}

/** Storage > Download > Books. Tapping a crumb jumps there. */
@Composable
private fun Breadcrumbs(path: String, roots: List<String>, onGo: (String) -> Unit) {
    val crumbs = remember(path, roots) {
        val out = mutableListOf("" to "Storage")
        val root = roots.firstOrNull { path == it || path.startsWith("$it/") }
        if (root != null) {
            out.add(root to Storage.folderName(root))
            var current: String = root
            for (part in path.removePrefix(root).split('/').filter { it.isNotEmpty() }) {
                current = "$current/$part"
                out.add(current to part)
            }
        }
        out
    }
    val scroll = rememberScrollState()
    LaunchedEffect(path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        crumbs.forEachIndexed { i, (target, label) ->
            if (i > 0) Icon(
                Icons.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val last = i == crumbs.lastIndex
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = if (last) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = !last) { onGo(target) }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            )
        }
    }
}
