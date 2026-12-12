package app.dokinote.office.home.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.dokinote.office.home.HomeModel
import app.dokinote.office.home.data.DocActions
import app.dokinote.office.home.data.DocFile
import app.dokinote.office.home.data.DocRef
import app.dokinote.office.home.data.Kind
import app.dokinote.office.home.data.Storage
import kotlinx.coroutines.delay

/** The type chips under the search bar. */
enum class Filter(val label: String, val kind: Kind?) {
    ALL("All", null), WORD("Word", Kind.WORD), SLIDES("Slides", Kind.SLIDES), SHEETS("Sheets", Kind.SHEETS),
    PDF("PDF", Kind.PDF), STARRED("Starred", null)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: HomeModel) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val prefs = vm.prefs
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var actionsFor by remember { mutableStateOf<DocRef?>(null) }
    var creating by remember { mutableStateOf(false) }
    var pulled by remember { mutableStateOf(false) }

    // Documents from places the file scan cannot see (cloud providers, other apps): the system picker.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            vm.open(context, DocActions.refFor(context, uri))
        }
    }
    val legacyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.onResume()
    }

    BackHandler(enabled = searching) {
        searching = false
        query = ""
        focus.clearFocus()
    }

    val all = vm.index.files
    val stars = vm.stars.paths
    val sorted = remember(all, prefs.sortKey, prefs.sortReversed) { sortFiles(all, prefs.sortKey, prefs.sortReversed) }
    val words = remember(query) { query.trim().split(' ').filter { it.isNotEmpty() } }
    val shown = remember(sorted, words, searching, filter, stars) {
        sorted.filter { f ->
            val typeOk = when (filter) {
                Filter.ALL -> true
                Filter.STARRED -> f.path in stars
                else -> f.kind == filter.kind
            }
            typeOk && (!searching || words.all { f.name.contains(it, ignoreCase = true) })
        }
    }
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            SearchBar(
                searching = searching, query = query,
                onQuery = { query = it },
                onStart = { searching = true },
                onClose = { searching = false; query = ""; focus.clearFocus() },
                onOpenFile = { picker.launch(arrayOf("*/*")) },
                onSettings = { vm.openSettings() },
            )
            if (vm.hasAccess) FilterChips(filter) { filter = it }

            PullToRefreshBox(
                isRefreshing = pulled && vm.index.scanning,
                onRefresh = { pulled = true; vm.refresh() },
                modifier = Modifier.fillMaxSize(),
            ) {
                LazyVerticalGrid(
                    columns = if (prefs.gridView) GridCells.Adaptive(104.dp) else GridCells.Fixed(1),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = bottom + 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(if (prefs.gridView) 12.dp else 0.dp),
                ) {
                    if (!vm.hasAccess) {
                        item(key = "#access", span = { GridItemSpan(maxLineSpan) }) {
                            AccessCard(
                                onGrant = {
                                    if (Build.VERSION.SDK_INT >= 30) Storage.requestAllFiles(context)
                                    else legacyPermission.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                                },
                            )
                        }
                    }
                    val recents = vm.recents.items
                    if (!searching && recents.isNotEmpty()) {
                        item(key = "#recent-title", span = { GridItemSpan(maxLineSpan) }) {
                            SectionTitle("Continue", Modifier.padding(start = 4.dp, top = 16.dp, bottom = 4.dp))
                        }
                        item(key = "#recent-row", span = { GridItemSpan(maxLineSpan) }) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(recents.take(12), key = { it.ref.key }) { r ->
                                    RecentCard(
                                        r, vm, onClick = { vm.open(context, r.ref) }, onMore = { actionsFor = r.ref },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    }
                    if (vm.hasAccess && !searching) folderShortcuts(vm)
                    if (vm.hasAccess) {
                        item(key = "#header", span = { GridItemSpan(maxLineSpan) }) {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 4.dp, top = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val title = when {
                                    searching -> "Results"
                                    filter == Filter.ALL -> "All documents"
                                    else -> filter.label
                                }
                                SectionTitle("$title (${shown.size})", Modifier.weight(1f))
                                SortAndView(vm)
                            }
                        }
                    }
                    if (prefs.gridView) {
                        items(shown, key = { it.path }) { f ->
                            FileCard(
                                f, vm, onClick = { vm.open(context, f.ref) }, onMore = { actionsFor = f.ref },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    } else {
                        items(shown, key = { it.path }, span = { GridItemSpan(maxLineSpan) }) { f ->
                            FileRow(
                                f, vm, showFolder = true,
                                onClick = { vm.open(context, f.ref) }, onMore = { actionsFor = f.ref },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                    if (vm.hasAccess && shown.isEmpty() && !vm.index.scanning) {
                        item(key = "#empty", span = { GridItemSpan(maxLineSpan) }) {
                            Message(
                                Icons.Description,
                                if (searching) "Nothing found" else "No documents here",
                                detail = when {
                                    searching -> "Try a different word."
                                    filter == Filter.STARRED -> "Tap the star on a document to keep it here."
                                    else -> "Word, Slides, Sheets and PDF files on this phone appear here."
                                },
                            )
                        }
                    }
                }
            }
        }

        if (!searching) {
            ExtendedFloatingActionButton(
                onClick = { creating = true },
                icon = { Icon(HomeIcons.Plus, null) },
                text = { Text("New") },
                modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp),
            )
        }
    }

    LaunchedEffect(vm.index.scanning) { if (!vm.index.scanning) pulled = false }
    if (creating) {
        NewDocDialog(onDismiss = { creating = false }, onCreate = { name ->
            creating = false
            vm.createBlank(context, name)
        })
    }
    actionsFor?.let { ref -> FileSheet(vm, ref, onDismiss = { actionsFor = null }, onFolder = { vm.openFolder(it) }) }
}

/** Folder shortcuts: Browse (all storage) and the folders that hold the most documents. */
private fun LazyGridScope.folderShortcuts(vm: HomeModel) {
    item(key = "#folders-title", span = { GridItemSpan(maxLineSpan) }) {
        SectionTitle("Folders", Modifier.padding(start = 4.dp, top = 16.dp, bottom = 4.dp))
    }
    item(key = "#folders-row", span = { GridItemSpan(maxLineSpan) }) {
        val top = remember(vm.index.files) {
            vm.index.files.groupingBy { it.folder }.eachCount().entries.sortedByDescending { it.value }.take(4)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "browse") {
                FolderChip("Browse", "All storage") { vm.openFolder("") }
            }
            items(top, key = { it.key }) { (path, count) ->
                FolderChip(Storage.folderName(path), if (count == 1) "1 file" else "$count files") { vm.openFolder(path) }
            }
        }
    }
}

@Composable
private fun FolderChip(title: String, detail: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Folder, null, tint = MaterialTheme.colorScheme.primary)
            Column {
                Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                Text(
                    detail, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun FilterChips(selected: Filter, onSelect: (Filter) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(Filter.entries.toList(), key = { it.name }) { f ->
            val leading: (@Composable () -> Unit)? =
                if (f == Filter.STARRED) ({ Icon(HomeIcons.Star, null, Modifier.size(18.dp)) }) else null
            FilterChip(
                selected = f == selected, onClick = { onSelect(f) }, label = { Text(f.label) },
                leadingIcon = leading,
            )
        }
    }
}

@Composable
private fun SearchBar(
    searching: Boolean, query: String,
    onQuery: (String) -> Unit, onStart: () -> Unit, onClose: () -> Unit,
    onOpenFile: () -> Unit, onSettings: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    LaunchedEffect(searching) {
        if (searching) {
            delay(50)
            runCatching { requester.requestFocus() }
        }
    }
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(56.dp),
        shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            if (searching) {
                IconButton(onClick = onClose) { Icon(Icons.ArrowBack, "Close search") }
                TextField(
                    value = query, onValueChange = onQuery,
                    placeholder = { Text("Search documents") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.weight(1f).focusRequester(requester),
                )
                if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Close, "Clear") }
            } else {
                Row(
                    Modifier.weight(1f).fillMaxHeight().clickable(onClick = onStart),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Search, null, Modifier.padding(start = 16.dp, end = 12.dp))
                    Text(
                        "Search documents", style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onOpenFile) { Icon(Icons.FileOpen, "Open a file") }
                IconButton(onClick = onSettings) { Icon(Icons.Settings, "Settings") }
            }
        }
    }
}

@Composable
private fun AccessCard(onGrant: () -> Unit) {
    Message(
        Icons.FolderOpen, "Show all your documents",
        detail = "Allow file access so Dokinote can find the Word, Slides, Sheets and PDF files on this phone. " +
            "Nothing leaves your device: this app has no internet permission.",
        action = { Button(onClick = onGrant) { Text("Allow file access") } },
    )
}
