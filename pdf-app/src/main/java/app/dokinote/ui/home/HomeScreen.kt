package app.dokinote.ui.home

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.AppViewModel
import app.dokinote.data.DocActions
import app.dokinote.data.DocRef
import app.dokinote.data.PdfFile
import app.dokinote.data.Storage
import app.dokinote.ui.Icons
import app.dokinote.ui.Message
import app.dokinote.ui.SectionTitle
import app.dokinote.ui.sortFiles

private class FolderSummary(val path: String, val count: Int, val latest: Long)

/** One home page: search, continue reading, folders, then every PDF. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val prefs = vm.prefs
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var actionsFor by remember { mutableStateOf<DocRef?>(null) }
    var pulled by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            vm.open(DocActions.refFor(context, uri))
        }
    }
    val legacyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.onResume()
    }
    val pickFile = { picker.launch(arrayOf("application/pdf")) }
    val grant = {
        if (Build.VERSION.SDK_INT >= 30) Storage.requestAllFiles(context)
        else legacyPermission.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    val endSearch = {
        searching = false
        query = ""
        focus.clearFocus()
    }
    BackHandler(enabled = searching) { endSearch() }

    val all = vm.index.files
    val sorted = remember(all, prefs.sortKey, prefs.sortReversed) { sortFiles(all, prefs.sortKey, prefs.sortReversed) }
    val words = query.trim().split(' ').filter { it.isNotEmpty() }
    val shown = remember(sorted, query, searching) {
        if (!searching || words.isEmpty()) sorted
        else sorted.filter { f -> words.all { f.name.contains(it, ignoreCase = true) } }
    }
    val folders = remember(all) {
        all.groupBy { it.folder }
            .map { (path, list) -> FolderSummary(path, list.size, list.maxOf { it.modified }) }
            .sortedByDescending { it.latest }
    }
    val recents = vm.recents.items
    LaunchedEffect(vm.index.scanning) { if (!vm.index.scanning) pulled = false }

    val gridState = rememberLazyGridState()
    LaunchedEffect(prefs.sortKey, prefs.sortReversed) {
        // Keep the header in place instead of following the first item to its new position.
        if (gridState.firstVisibleItemIndex == 0) gridState.scrollToItem(0)
    }

    Column(Modifier.fillMaxSize()) {
        SearchBarRow(
            query = query,
            searching = searching,
            onQuery = { query = it },
            onFocus = { searching = true },
            onBack = endSearch,
            onDone = { focus.clearFocus() },
            onOpenFile = pickFile,
            onSettings = { vm.openSettings() },
        )
        PullToRefreshBox(
            isRefreshing = pulled,
            onRefresh = {
                if (vm.hasAccess) {
                    pulled = true
                    vm.refresh()
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth().imePadding(),
        ) {
            val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            LazyVerticalGrid(
                columns = if (prefs.gridView) GridCells.Adaptive(104.dp) else GridCells.Fixed(1),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = bottom + 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(if (prefs.gridView) 12.dp else 0.dp),
            ) {
                if (!searching) {
                    if (!vm.hasAccess) full("permission") { PermissionCard(grant, pickFile) }
                    if (recents.isNotEmpty()) {
                        full("recent-title") { SectionTitle("Continue reading", Modifier.padding(4.dp, 12.dp)) }
                        full("recent-row") {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(recents, key = { it.ref.key }) { r ->
                                    RecentCard(
                                        r, vm.covers,
                                        onClick = { vm.open(r.ref) },
                                        onMore = { actionsFor = r.ref },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    }
                    if (vm.hasAccess) {
                        full("folder-title") { SectionTitle("Folders", Modifier.padding(4.dp, 12.dp)) }
                        full("folder-row") {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item(key = "browse") {
                                    FolderChip("Browse", "All storage") { vm.openFolder("") }
                                }
                                items(folders.take(12), key = { it.path }) { f ->
                                    FolderChip(
                                        Storage.folderName(f.path),
                                        if (f.count == 1) "1 file" else "${f.count} files",
                                    ) { vm.openFolder(f.path) }
                                }
                            }
                        }
                        full("files-title") {
                            Row(Modifier.padding(start = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                SectionTitle("All PDFs" + if (all.isNotEmpty()) " (${all.size})" else "")
                                if (vm.index.scanning) {
                                    Spacer(Modifier.width(10.dp))
                                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                }
                                Spacer(Modifier.weight(1f))
                                SortAndView(vm)
                            }
                        }
                    }
                }
                if (vm.hasAccess) {
                    if (prefs.gridView) {
                        items(shown, key = { it.path }) { f ->
                            FileCard(
                                f, vm.covers, onClick = { vm.open(f.ref) }, onMore = { actionsFor = f.ref },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    } else {
                        items(shown, key = { it.path }, span = { GridItemSpan(maxLineSpan) }) { f: PdfFile ->
                            FileRow(
                                f, vm.covers, showFolder = true,
                                onClick = { vm.open(f.ref) }, onMore = { actionsFor = f.ref },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                    if (shown.isEmpty() && !vm.index.scanning) full("empty") {
                        Message(
                            if (searching) Icons.Search else Icons.Description,
                            if (searching) "No matching files" else "No PDFs found",
                            detail = if (searching) null else "PDF files saved on this phone appear here.",
                        )
                    }
                } else if (searching) {
                    full("no-access") { PermissionCard(grant, pickFile) }
                }
            }
        }
    }

    actionsFor?.let { ref ->
        FileSheet(vm, ref, onDismiss = { actionsFor = null }, onFolder = { vm.openFolder(it) })
    }
}

/** A grid item spanning the whole row. */
private fun LazyGridScope.full(key: String, content: @Composable () -> Unit) {
    item(key = "#$key", span = { GridItemSpan(maxLineSpan) }) { content() }
}

@Composable
private fun SearchBarRow(
    query: String, searching: Boolean,
    onQuery: (String) -> Unit, onFocus: () -> Unit, onBack: () -> Unit, onDone: () -> Unit,
    onOpenFile: () -> Unit, onSettings: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().height(56.dp),
    ) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (searching) IconButton(onClick = onBack) { Icon(Icons.ArrowBack, "Close search") }
            else Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Icon(Icons.Search, null) }
            val style = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = style,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onDone() }),
                modifier = Modifier.weight(1f).onFocusChanged { if (it.isFocused) onFocus() },
                decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text("Search PDFs", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        field()
                    }
                },
            )
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQuery("") }) { Icon(Icons.Close, "Clear search") }
            } else if (!searching) {
                IconButton(onClick = onOpenFile) { Icon(Icons.FileOpen, "Open a file") }
                IconButton(onClick = onSettings) { Icon(Icons.Settings, "Settings") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderChip(name: String, detail: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Folder, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.width(96.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    detail, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun PermissionCard(onGrant: () -> Unit, onPick: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.FolderOpen, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
            Text("Show all your PDFs", style = MaterialTheme.typography.titleMedium)
            Text(
                "Allow file access so Dokinote can find the PDFs on this phone. Nothing leaves your device: " +
                    "the app has no internet permission.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onGrant) { Text("Allow access") }
                TextButton(onClick = onPick) { Text("Open one file") }
            }
        }
    }
}
