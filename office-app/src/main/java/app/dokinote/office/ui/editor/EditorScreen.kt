package app.dokinote.office.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.dokinote.office.home.data.Prefs
import app.dokinote.office.ui.kit.HintSide
import app.dokinote.office.ui.kit.Icons
import app.dokinote.office.ui.kit.RibbonButton
import app.dokinote.office.ui.kit.RibbonDivider
import app.dokinote.office.ui.kit.RibbonSide
import app.dokinote.office.ui.kit.EditorPrefs
import app.dokinote.office.viewer.DocView

private val ribbonShape = RoundedCornerShape(24.dp)

private val EditTab.icon: ImageVector
    get() = when (this) {
        EditTab.TEXT -> Icons.TextFields
        EditTab.PARAGRAPH -> Icons.FormatParagraph
        EditTab.EDIT -> Icons.ContentPaste
    }

/**
 * The editor / viewer screen, built like the Dokinote PDF reader: a top bar, the page in the middle, a bottom bar for
 * reading and, while editing, a floating horizontal ribbon of tabs at the bottom with the tools of the open tab on a
 * vertical ribbon at the side. Long-press any ribbon button for its name; windows open next to the button.
 *
 * [extras] is the slot for other features (search bar, page strip ...): it is drawn over the page area.
 */
@Composable
fun EditorScreen(
    ui: EditorState,
    prefs: EditorPrefs,
    appPrefs: Prefs,
    docView: DocView,
    actions: EditorActions,
    onInset: (Float) -> Unit,
    extras: @Composable BoxScope.() -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    var ribbonHeight by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().background(colors.surfaceContainer).windowInsetsPadding(WindowInsets.safeDrawing)) {
        TopBar(ui, prefs, appPrefs, actions)
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            AndroidView(factory = { docView }, modifier = Modifier.fillMaxSize().clipToBounds())
            if (ui.working) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))

            StatusCard(ui, actions)

            val left = prefs.ribbonSide == RibbonSide.LEFT
            androidx.compose.animation.AnimatedVisibility(
                visible = ui.editing && !ui.minimized,
                modifier = Modifier.align(if (left) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(bottom = with(density) { ribbonHeight.toDp() }, start = 6.dp, end = 6.dp),
                enter = slideInHorizontally { if (left) -it else it } + fadeIn(),
                exit = slideOutHorizontally { if (left) -it else it } + fadeOut(),
            ) {
                SideRibbon(ui, prefs, actions)
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = ui.editing,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                Box(
                    Modifier.padding(horizontal = 8.dp, vertical = 6.dp).onSizeChanged {
                        ribbonHeight = it.height
                        onInset(it.height.toFloat() + 24f * density.density)
                    },
                ) { EditRibbon(ui, prefs, actions) }
            }
            extras()
        }
        AnimatedVisibility(visible = !ui.editing, enter = fadeIn(), exit = fadeOut()) { ReadingBar(ui, prefs, appPrefs, actions) }
    }
    LaunchedEffect(prefs.showStats) {
        docView.showStats = prefs.showStats
        docView.invalidate()
    }
    LaunchedEffect(ui.editing) {
        if (!ui.editing) {
            ribbonHeight = 0
            onInset(0f)
        }
    }
}

@Composable
private fun StatusCard(ui: EditorState, actions: EditorActions) {
    Box(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(visible = ui.status != null, enter = fadeIn() + slideInVertically { -it / 2 }, exit = fadeOut()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shadowElevation = 6.dp,
                modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable { actions.dismissStatus() },
            ) {
                Text(
                    ui.status ?: "", Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodySmall, maxLines = 12, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun TopBar(ui: EditorState, prefs: EditorPrefs, appPrefs: Prefs, actions: EditorActions) {
    var menu by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { actions.back() }) { Icon(Icons.ArrowBack, "Back") }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(ui.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    ui.subtitle, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (ui.editing) {
                if (ui.saving) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
                } else {
                    IconButton(onClick = { actions.save() }) { Icon(Icons.Save, "Save a copy") }
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (ui.hasReport) {
                        DropdownMenuItem(
                            text = { Text(if (ui.problems > 0) "Compatibility report (${ui.problems})" else "Compatibility report") },
                            leadingIcon = { Icon(Icons.Info, null) },
                            onClick = { menu = false; actions.showReport() },
                        )
                    }
                    if (ui.opened && ui.isText) {
                        DropdownMenuItem(
                            text = { Text("Save a copy") },
                            leadingIcon = { Icon(Icons.Download, null) },
                            enabled = ui.editing && !ui.saving,
                            onClick = { menu = false; actions.save() },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Options") },
                        leadingIcon = { Icon(Icons.Tune, null) },
                        onClick = { menu = false; options = true },
                    )
                }
            }
        }
    }
    if (options) OptionsWindow(prefs, appPrefs, onProbe = { actions.probeDialogs() }) { options = false }
}

@Composable
private fun BarAction(icon: ImageVector, label: String, active: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val base = if (enabled) LocalContentColor.current else LocalContentColor.current.copy(alpha = 0.38f)
    val tint = if (active) MaterialTheme.colorScheme.primary else base
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick)
            .widthIn(min = 64.dp).padding(vertical = 6.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = tint)
        Text(label, style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1)
    }
}

/** The bottom bar while reading: Edit, the compatibility report and Options. */
@Composable
private fun ReadingBar(ui: EditorState, prefs: EditorPrefs, appPrefs: Prefs, actions: EditorActions) {
    var options by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            val canEdit = ui.opened && ui.isText && !ui.preparing
            BarAction(Icons.Edit, if (ui.preparing) "Preparing" else "Edit", enabled = canEdit) { actions.toggleEdit() }
            if (ui.hasReport) {
                BarAction(Icons.Info, if (ui.problems > 0) "Report (${ui.problems})" else "Report") { actions.showReport() }
            }
            BarAction(Icons.Tune, "Options") { options = true }
        }
    }
    if (options) OptionsWindow(prefs, appPrefs, onProbe = { actions.probeDialogs() }) { options = false }
}

/** The floating horizontal ribbon: the tabs, then minimize and done. */
@Composable
private fun EditRibbon(ui: EditorState, prefs: EditorPrefs, actions: EditorActions) {
    Surface(shape = ribbonShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp, shadowElevation = 6.dp) {
        Row(Modifier.animateContentSize().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!ui.minimized) {
                Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    EditTab.entries.forEach { t ->
                        RibbonButton(t.label, onClick = { ui.tab = t }, selected = ui.tab == t) { Icon(t.icon, null) }
                    }
                }
                Box(Modifier.padding(horizontal = 4.dp)) { RibbonDivider(1.dp, 24.dp) }
            }
            if (ui.minimized) {
                RibbonButton("Undo", onClick = { actions.uno(".uno:Undo") }) { Icon(Icons.Undo, null) }
                RibbonButton("Show the ribbon", onClick = { ui.minimized = false }) { Icon(Icons.KeyboardArrowUp, null) }
            } else {
                RibbonButton("Minimize", onClick = { ui.minimized = true }) { Icon(Icons.KeyboardArrowDown, null) }
            }
            RibbonButton("Done editing", onClick = { actions.toggleEdit() }) { Icon(Icons.Check, null) }
        }
    }
}

@Composable
private fun SideRibbon(ui: EditorState, prefs: EditorPrefs, actions: EditorActions) {
    val hint = if (prefs.ribbonSide == RibbonSide.LEFT) HintSide.RIGHT else HintSide.LEFT
    Surface(shape = ribbonShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp, shadowElevation = 6.dp) {
        Column(
            Modifier.padding(4.dp).animateContentSize().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            when (ui.tab) {
                EditTab.TEXT -> TextTools(ui, prefs, actions, hint)
                EditTab.PARAGRAPH -> ParagraphTools(ui, prefs, actions, hint)
                EditTab.EDIT -> EditTools(actions, hint)
            }
            Box(Modifier.padding(vertical = 3.dp)) { RibbonDivider(24.dp, 1.dp) }
            RibbonButton("Undo", onClick = { actions.uno(".uno:Undo") }, hint = hint) { Icon(Icons.Undo, null) }
            RibbonButton("Redo", onClick = { actions.uno(".uno:Redo") }, hint = hint) { Icon(Icons.Redo, null) }
        }
    }
}
