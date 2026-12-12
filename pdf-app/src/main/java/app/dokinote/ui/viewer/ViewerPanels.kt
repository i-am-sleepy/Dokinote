package app.dokinote.ui.viewer

import android.graphics.RectF
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.data.PageTheme
import app.dokinote.data.Prefs
import app.dokinote.data.ScrollMode
import app.dokinote.engine.DocInfo
import app.dokinote.engine.DocSession
import app.dokinote.engine.OutlineItem
import app.dokinote.ui.Icons
import app.dokinote.ui.Message
import app.dokinote.ui.ViewerOptions
import app.dokinote.ui.formatSize
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

// ---------------------------------------------------------------- bars

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ViewerTopBar(
    title: String, subtitle: String,
    onBack: () -> Unit, onSearch: () -> Unit, onJump: () -> Unit,
    onShare: () -> Unit, onPrint: () -> Unit, onDetails: () -> Unit,
    extractCount: Int = 0, onNoteView: () -> Unit = {},
    liveOn: Boolean = false, onLive: () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    TopAppBar(
        title = {
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    subtitle, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
        },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.ArrowBack, "Back") } },
        actions = {
            IconButton(onClick = onSearch) { Icon(Icons.Search, "Search in document") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    fun pick(action: () -> Unit) {
                        menu = false
                        action()
                    }
                    MenuItem(Icons.Pin, "Go to page") { pick(onJump) }
                    MenuItem(Icons.Notes, if (extractCount > 0) "Notes ($extractCount)" else "Notes") { pick(onNoteView) }
                    MenuItem(Icons.OpenInNew, if (liveOn) "Live to Obsidian: on" else "Live to Obsidian") { pick(onLive) }
                    MenuItem(Icons.Share, "Share") { pick(onShare) }
                    MenuItem(Icons.Print, "Print") { pick(onPrint) }
                    MenuItem(Icons.Info, "Details") { pick(onDetails) }
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        windowInsets = WindowInsets.systemBarsIgnoringVisibility
            .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
    )
}

@Composable
private fun MenuItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(icon, null) }, onClick = onClick)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ViewerBottomBar(
    prefs: Prefs, page: Int, pages: Int,
    onScrub: (Int) -> Unit, onContents: () -> Unit, onOptions: () -> Unit,
    extractOn: Boolean = false, onExtract: (() -> Unit)? = null,
    annotateOn: Boolean = false, onAnnotate: (() -> Unit)? = null,
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.systemBarsIgnoringVisibility
                        .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                )
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            if (pages > 1) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val shown = dragging?.roundToInt() ?: page
                    PageNumber("${shown + 1}")
                    Slider(
                        value = dragging ?: page.toFloat(),
                        onValueChange = {
                            dragging = it
                            onScrub(it.roundToInt())
                        },
                        onValueChangeFinished = { dragging = null },
                        valueRange = 0f..(pages - 1).toFloat(),
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    PageNumber("$pages")
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                BarAction(Icons.Toc, "Contents", onClick = onContents)
                val paged = prefs.scrollMode == ScrollMode.PAGED
                BarAction(if (paged) Icons.AutoStories else Icons.ViewDay, if (paged) "Paged" else "Scroll") {
                    prefs.scrollMode = if (paged) ScrollMode.CONTINUOUS else ScrollMode.PAGED
                }
                val (icon, label) = when (prefs.pageTheme) {
                    PageTheme.WHITE -> Icons.LightMode to "White"
                    PageTheme.SEPIA -> Icons.Contrast to "Sepia"
                    PageTheme.NIGHT -> Icons.DarkMode to "Night"
                }
                BarAction(icon, label) {
                    prefs.pageTheme = PageTheme.entries[(prefs.pageTheme.ordinal + 1) % PageTheme.entries.size]
                }
                if (onExtract != null) BarAction(Icons.EditNote, "Extract", active = extractOn, onClick = onExtract)
                if (onAnnotate != null) BarAction(Icons.InkHighlighter, "Annotate", active = annotateOn, onClick = onAnnotate)
                BarAction(Icons.Tune, "Options", onClick = onOptions)
            }
        }
    }
}

@Composable
private fun PageNumber(text: String) {
    Text(
        text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
        modifier = Modifier.widthIn(min = 36.dp),
    )
}

@Composable
private fun BarAction(icon: ImageVector, label: String, active: Boolean = false, onClick: () -> Unit) {
    val tint = if (active) MaterialTheme.colorScheme.primary else LocalContentColor.current
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .widthIn(min = 52.dp).padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = tint)
        Text(label, style = MaterialTheme.typography.labelSmall, color = tint)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchBar(search: SearchState, onClose: () -> Unit, onStep: (Int) -> Unit) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { requester.requestFocus() }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.systemBarsIgnoringVisibility
                        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
                .height(64.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) { Icon(Icons.ArrowBack, "Close search") }
            BasicTextField(
                value = search.query,
                onValueChange = { search.query = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onStep(1) }),
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).focusRequester(requester),
                decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (search.query.isEmpty()) {
                            Text("Search in document", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        field()
                    }
                },
            )
            val count = search.hits.size
            if (count > 0) {
                val more = if (search.running) "+" else ""
                Text(
                    "${search.hits.indexOf(search.active) + 1}/$count$more",
                    style = MaterialTheme.typography.labelLarge,
                )
            } else if (search.running) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else if (search.finished) {
                Text("No results", style = MaterialTheme.typography.labelLarge)
            }
            IconButton(onClick = { onStep(-1) }, enabled = count > 0) {
                Icon(Icons.KeyboardArrowUp, "Previous match")
            }
            IconButton(onClick = { onStep(1) }, enabled = count > 0) {
                Icon(Icons.KeyboardArrowDown, "Next match")
            }
        }
    }
}

// ---------------------------------------------------------------- sheets and dialogs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContentsSheet(session: DocSession, page: Int, onDismiss: () -> Unit, onPick: (OutlineItem) -> Unit) {
    val outline by produceState<List<OutlineItem>?>(null, session) {
        value = try {
            session.outline()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Text(
                "Contents", style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            val items = outline
            if (items == null) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (items.isEmpty()) {
                Message(Icons.Toc, "No table of contents", detail = "This document does not include one.")
            } else {
                val current = items.indexOfLast { it.page in 0..page }
                val list = rememberLazyListState(initialFirstVisibleItemIndex = (current - 3).coerceAtLeast(0))
                LazyColumn(state = list) {
                    itemsIndexed(items) { i, item ->
                        val here = i == current
                        Row(
                            Modifier.fillMaxWidth()
                                .background(
                                    if (here) MaterialTheme.colorScheme.secondaryContainer
                                    else androidx.compose.ui.graphics.Color.Transparent
                                )
                                .clickable(enabled = item.page >= 0) { onPick(item) }
                                .padding(start = (24 + item.level * 16).dp, end = 24.dp, top = 12.dp, bottom = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Text(item.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (item.page >= 0) Text(
                                "${item.page + 1}", color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OptionsSheet(prefs: Prefs, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            ViewerOptions(prefs)
        }
    }
}

@Composable
fun JumpDialog(pages: Int, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    val target = text.toIntOrNull()?.takeIf { it in 1..pages }
    val go = { if (target != null) onGo(target - 1) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Go to page") },
        text = {
            val requester = remember { FocusRequester() }
            LaunchedEffect(Unit) { requester.requestFocus() }
            OutlinedTextField(
                value = text,
                onValueChange = { new -> text = new.filter { it.isDigit() }.take(7) },
                label = { Text("1 – $pages") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() }),
                modifier = Modifier.focusRequester(requester),
            )
        },
        confirmButton = { TextButton(onClick = { go() }, enabled = target != null) { Text("Go") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun DetailsDialog(session: DocSession, name: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val info by produceState<DocInfo?>(null, session) {
        value = try {
            session.info()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
    val lines = listOfNotNull(
        info?.title?.let { "Title" to it },
        info?.author?.let { "Author" to it },
        "Pages" to "${session.pageCount}",
        "Size" to formatSize(context, session.file.length()),
        info?.format?.let { "Format" to it },
        "Location" to (session.file.parent ?: ""),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text(name, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                for ((label, value) in lines) {
                    Column {
                        Text(
                            label, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(value, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
    )
}

// ---------------------------------------------------------------- states before the document is ready

@Composable
private fun Pane(onBack: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        IconButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).padding(4.dp)) {
            Icon(Icons.ArrowBack, "Back")
        }
        Box(Modifier.align(Alignment.Center)) { content() }
    }
}

@Composable
fun LoadingPane(name: String, onBack: () -> Unit) = Pane(onBack) {
    Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Text(
            name, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 20.dp),
        )
    }
}

@Composable
fun PasswordPane(name: String, wrong: Boolean, onSubmit: (String) -> Unit, onBack: () -> Unit) = Pane(onBack) {
    var password by remember { mutableStateOf("") }
    val submit = { if (password.isNotEmpty()) onSubmit(password) }
    Message(Icons.Lock, "Password needed", detail = name) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Password") },
                singleLine = true,
                isError = wrong,
                supportingText = { if (wrong) Text("Wrong password") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            Button(onClick = { submit() }, enabled = password.isNotEmpty()) { Text("Open") }
        }
    }
}

@Composable
fun FailedPane(name: String, message: String, onBack: () -> Unit) = Pane(onBack) {
    Message(Icons.Error, "Cannot open this file", detail = "$name\n\n$message") {
        Button(onClick = onBack) { Text("Back") }
    }
}

/**
 * The menu beside a text selection: copy, extract, widen to the paragraph or the page, and the four marks (made at once, with
 * the colour and strength of the Annotate ribbon). It floats above the selection, below it when there is no room above, and
 * follows it while the page scrolls; [box] is the selection's rectangle on screen (null while a handle is dragged).
 */
@Composable
fun SelectionPopup(
    box: State<RectF?>, topInset: Int, bottomInset: Int, canExtract: Boolean,
    onCopy: () -> Unit, onExtract: () -> Unit, onParagraph: () -> Unit, onPage: () -> Unit, onMark: (BrushKind) -> Unit,
    dropHint: State<Boolean> = mutableStateOf(false),
) {
    val density = LocalDensity.current
    val gap = with(density) { 10.dp.roundToPx() }
    val hang = with(density) { 34.dp.roundToPx() } // the handles hang below the last line
    val margin = with(density) { 8.dp.roundToPx() }
    Layout(
        content = {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
                shadowElevation = 8.dp,
            ) {
                Column(Modifier.padding(4.dp)) {
                    Row {
                        RibbonButton("Copy", onCopy) { Icon(Icons.ContentCopy, null) }
                        RibbonButton("Extract to notes", onExtract, enabled = canExtract) { Icon(Icons.EditNote, null) }
                        RibbonButton("Select paragraph", onParagraph) { Icon(Icons.Subject, null) }
                        RibbonButton("Select whole page", onPage) { Icon(Icons.Description, null) }
                    }
                    Row {
                        for (k in listOf(BrushKind.HIGHLIGHT, BrushKind.UNDERLINE, BrushKind.SQUIGGLY, BrushKind.STRIKE)) {
                            val icon = k.icon ?: continue
                            RibbonButton(k.label, { onMark(k) }, enabled = canExtract) { Icon(icon, null) }
                        }
                    }
                    if (dropHint.value) {
                        Text(
                            "Tap a paragraph to leave it out, or back in",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val panel = measurables.first().measure(constraints.copy(minWidth = 0, minHeight = 0))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val b = box.value
            if (b != null) {
                val x = (((b.left + b.right) / 2f).roundToInt() - panel.width / 2)
                    .coerceIn(margin, (constraints.maxWidth - panel.width - margin).coerceAtLeast(margin))
                val top = topInset + margin
                val above = b.top.roundToInt() - panel.height - gap
                val below = b.bottom.roundToInt() + hang
                val y = when {
                    above >= top -> above
                    below + panel.height <= constraints.maxHeight - bottomInset - margin -> below
                    else -> top // a selection that fills the screen: the menu sits at the top
                }
                panel.place(x, y)
            }
        }
    }
}
