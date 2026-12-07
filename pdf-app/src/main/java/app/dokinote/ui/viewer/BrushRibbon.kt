package app.dokinote.ui.viewer

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.annot.Annotation
import app.dokinote.annot.Marks
import app.dokinote.annot.TopicRecord
import app.dokinote.data.ExtractDefaults
import app.dokinote.data.ListChoice
import app.dokinote.data.Prefs
import app.dokinote.data.SelectionData
import app.dokinote.ui.Icons

/** The two brushes of the bottom bar: Extract takes text into the note, Annotate marks it on the page. */
enum class BrushFamily { EXTRACT, ANNOTATE }

/**
 * What a brush makes of the text it paints. The extract kinds ([BrushFamily.EXTRACT]) turn it into note blocks; the four
 * mark kinds ([markType]) are painted on the page, written into the PDF and shown in the note as the matching Obsidian mark.
 */
enum class BrushKind(val label: String, val family: BrushFamily, val markType: String? = null) {
    PARAGRAPH("Paragraph", BrushFamily.EXTRACT), HEADING("Heading", BrushFamily.EXTRACT), QUOTE("Quote", BrushFamily.EXTRACT),
    ITEM("List", BrushFamily.EXTRACT), LINE("Line", BrushFamily.EXTRACT), FLOW("Flow", BrushFamily.EXTRACT),
    HIGHLIGHT("Highlight", BrushFamily.ANNOTATE, Marks.HIGHLIGHT), UNDERLINE("Underline", BrushFamily.ANNOTATE, Marks.UNDERLINE),
    SQUIGGLY("Squiggly", BrushFamily.ANNOTATE, Marks.SQUIGGLY), STRIKE("Strikethrough", BrushFamily.ANNOTATE, Marks.STRIKE);

    /** True for the brushes whose texts gather in one list / line / flow record. */
    val grouped: Boolean get() = this == ITEM || this == LINE || this == FLOW

    /** Lists, lines and flows are all list records; the style tells them apart. */
    fun holds(a: Annotation): Boolean = when (this) {
        ITEM -> a.style.isEmpty()
        LINE -> a.style == "line"
        FLOW -> a.style == "flow" || a.style == "vflow"
        else -> false
    }

    /** The ribbon icon; null where no picture says it clearly (the ribbon then shows [label] as text). */
    val icon: ImageVector?
        get() = when (this) {
            PARAGRAPH -> Icons.Subject
            HEADING -> Icons.Title
            QUOTE -> Icons.FormatQuote
            ITEM -> Icons.FormatListBulleted
            LINE, FLOW -> null
            HIGHLIGHT -> MarkIcons.Highlight
            UNDERLINE -> MarkIcons.Underline
            SQUIGGLY -> MarkIcons.Squiggly
            STRIKE -> MarkIcons.Strike
        }
}

/** The brush choices. Lives as long as the open document; colours and strengths are remembered in [prefs]. */
@Stable
class BrushState(val prefs: Prefs) {
    var on by mutableStateOf(false)
    var family by mutableStateOf(BrushFamily.ANNOTATE)
    private var extractKind by mutableStateOf(
        BrushKind.entries.firstOrNull { it.family == BrushFamily.EXTRACT && it.name.lowercase() == ExtractDefaults.kind } ?: BrushKind.PARAGRAPH,
    )
    private var markKind by mutableStateOf(BrushKind.HIGHLIGHT)

    /** The brush of the open ribbon. */
    val kind: BrushKind get() = if (family == BrushFamily.ANNOTATE) markKind else extractKind

    /** Scroll mode: the page moves like normal reading and nothing is painted, until the hand is tapped again. */
    var scroll by mutableStateOf(false)

    /** Only the hand and the maximise button are shown. */
    var minimized by mutableStateOf(false)

    var heading by mutableIntStateOf(ExtractDefaults.headingLevel)
    var level by mutableIntStateOf(ExtractDefaults.level)
    var vertical by mutableStateOf(ExtractDefaults.vertical)
    var ordered by mutableStateOf(false)

    /** The next list / line / flow text starts a new group instead of joining the last one. */
    var fresh by mutableStateOf(true)

    /** Where texts go: "" is this PDF's own note, otherwise a topic id. */
    var target by mutableStateOf("")

    private val markColors = mutableStateMapOf<String, String>()
    private val markOpacities = mutableStateMapOf<String, Int>()

    /** The colour of a mark type: the last one chosen (kept between sessions), else its default. */
    fun colorFor(type: String): String = markColors[type] ?: prefs.markColor(type)

    /** How strongly a mark type paints, in percent. */
    fun opacityFor(type: String): Int = markOpacities[type] ?: prefs.markOpacity(type)

    fun setColor(type: String, hex: String) {
        markColors[type] = hex
        prefs.saveMark(type, hex, opacityFor(type))
    }

    fun setOpacity(type: String, percent: Int) {
        markOpacities[type] = percent
        prefs.saveMark(type, colorFor(type), percent)
    }

    /** Picks a brush of the open family and leaves scroll mode. */
    fun select(k: BrushKind) {
        if (k.family == BrushFamily.ANNOTATE) markKind = k else extractKind = k
        scroll = false
    }

    /** Opens the ribbons of [f] (the bar buttons), expanded and ready to paint. */
    fun open(f: BrushFamily) {
        family = f
        scroll = false
        minimized = false
        on = true
    }

    /** Extracts made by brushes, newest last, for Undo. */
    val done = mutableStateListOf<String>()

    /** True while strokes paint (scroll mode leaves the page alone). */
    val painting: Boolean get() = on && !scroll
}

/** One painted stroke with the brush settings of that moment. Saved later, in order. */
class Splash(
    val sel: SelectionData, val kind: BrushKind, val heading: Int, val level: Int,
    val vertical: Boolean, val ordered: Boolean, val startsGroup: Boolean, val target: String,
    /** "" for the extract brushes; the mark type, its colour and its strength in percent for the annotate brushes. */
    val mark: String = "", val color: String = "", val opacity: Int = 0,
)

/** Captures the stroke with the current settings; a list-like brush then continues its group until "New" is chosen. */
fun BrushState.splash(sel: SelectionData): Splash {
    val type = kind.markType
    val s = Splash(
        sel, kind, heading, level, vertical, ordered, fresh, target,
        type.orEmpty(), if (type != null) colorFor(type) else "", if (type != null) opacityFor(type) else 0,
    )
    if (kind.grouped) fresh = false
    return s
}

/**
 * The role and group choice for a stroke. [lists] are this PDF's lists / lines / flows; [target] is the note it goes to.
 * A list-like stroke joins the group changed last in that note unless it starts a new one.
 */
fun Splash.plan(lists: List<Annotation>, target: String): Pair<String, ListChoice?> = when {
    kind == BrushKind.HEADING -> "heading:$heading" to null
    kind == BrushKind.QUOTE -> "quote" to null
    kind.grouped -> {
        val mine = lists.filter { it.topic == target && kind.holds(it) }
        val join = if (startsGroup) null else mine.lastOrNull()
        val style = when (kind) {
            BrushKind.LINE -> "line"
            BrushKind.FLOW -> if (vertical) "vflow" else "flow"
            else -> ""
        }
        val list = kind == BrushKind.ITEM
        "item" to ListChoice(join?.id, if (list) "List ${mine.size + 1}" else "", list && ordered, if (list) level else 0, style)
    }
    else -> "paragraph" to null
}

private fun paint(hex: String) = Color(0xFF000000.toInt() or Marks.rgb(hex))

private fun isLight(hex: String): Boolean {
    val c = Marks.rgb(hex)
    return (0.299 * ((c shr 16) and 255) + 0.587 * ((c shr 8) and 255) + 0.114 * (c and 255)) / 255.0 > 0.6
}

private val ribbonShape = RoundedCornerShape(24.dp)

/**
 * The bottom ribbon of an open brush: its kinds as icons (or text where no icon is clear), then scroll mode, minimise and
 * close. Minimised, only Undo, the hand and the maximise button stay. [padBottom] adds the system bar inset when no bottom bar
 * sits below the ribbon.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrushBottomRibbon(state: BrushState, padBottom: Boolean, onUndo: () -> Unit, onClose: () -> Unit) {
    val inset = if (padBottom) {
        Modifier.windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Bottom))
    } else {
        Modifier
    }
    Row(
        Modifier.fillMaxWidth().then(inset).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = if (state.minimized) Arrangement.End else Arrangement.Center,
    ) {
        Surface(shape = ribbonShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp, shadowElevation = 6.dp) {
            Row(Modifier.animateContentSize().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!state.minimized) {
                    Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        BrushKind.entries.filter { it.family == state.family }.forEach { k ->
                            val icon = k.icon
                            RibbonButton(k.label, onClick = { state.select(k) }, selected = state.kind == k) {
                                if (icon != null) {
                                    Icon(icon, null)
                                } else {
                                    Text(k.label, Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                                }
                            }
                        }
                    }
                    Box(Modifier.padding(horizontal = 4.dp)) { RibbonDivider(1.dp, 24.dp) }
                }
                // Minimised, the side ribbon (and its Undo) is hidden, so Undo stays here next to the hand.
                if (state.minimized) UndoButton(state, onUndo, HintSide.ABOVE)
                RibbonButton("Scroll mode", onClick = { state.scroll = !state.scroll }, selected = state.scroll) {
                    Icon(Icons.BackHand, null)
                }
                if (state.minimized) {
                    RibbonButton("Show the ribbon", onClick = { state.minimized = false }) { Icon(Icons.KeyboardArrowUp, null) }
                } else {
                    RibbonButton("Minimize", onClick = { state.minimized = true }) { Icon(Icons.KeyboardArrowDown, null) }
                    RibbonButton("Close", onClick = onClose) { Icon(Icons.Close, null) }
                }
            }
        }
    }
}

/** Takes back the last thing the brushes made; the number is how many such steps are left. */
@Composable
private fun UndoButton(state: BrushState, onUndo: () -> Unit, hint: HintSide) {
    RibbonButton("Undo", onClick = onUndo, enabled = state.done.isNotEmpty(), hint = hint) {
        Icon(Icons.Undo, null)
        if (state.done.isNotEmpty()) {
            Box(Modifier.align(Alignment.TopEnd).padding(top = 3.dp, end = 3.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary)) {
                Text(
                    "${state.done.size}", Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
    }
}

/**
 * The vertical ribbon on the right edge: the options of the open brush, then the note it paints into, the live note and
 * Undo. It is only as long as its options need; windows for colours, strength and notes open to its left.
 */
@Composable
fun BrushSideRibbon(
    state: BrushState,
    topics: List<TopicRecord>,
    noteOpen: Boolean,
    onNoteView: () -> Unit,
    onNewTopic: (String) -> Unit,
    onUndo: () -> Unit,
) {
    Surface(shape = ribbonShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp, shadowElevation = 6.dp) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val k = state.kind
            if (k.family == BrushFamily.ANNOTATE) AnnotateOptions(state, k) else ExtractOptions(state, k)
            Box(Modifier.padding(vertical = 3.dp)) { RibbonDivider(24.dp, 1.dp) }
            NotePickerButton(state, topics, onNewTopic)
            RibbonButton("Live note", onClick = onNoteView, selected = noteOpen, hint = HintSide.LEFT) { Icon(Icons.Notes, null) }
            UndoButton(state, onUndo, HintSide.LEFT)
        }
    }
}

/** Colours, the colour window and the strength window of a mark brush. */
@Composable
private fun AnnotateOptions(state: BrushState, k: BrushKind) {
    val type = k.markType ?: return
    val prefs = state.prefs
    val current = state.colorFor(type)
    Marks.palette.forEach { hex ->
        val picked = hex.equals(current, ignoreCase = true)
        val ring = MaterialTheme.colorScheme.onSurface
        RibbonButton(Marks.colorName(hex), onClick = { state.setColor(type, hex) }, hint = HintSide.LEFT) {
            Box(
                Modifier.size(28.dp).clip(CircleShape).background(paint(hex))
                    .border(if (picked) 3.dp else 1.dp, if (picked) ring else ring.copy(alpha = 0.25f), CircleShape),
            )
        }
    }
    WindowButton(
        label = "Color picker",
        icon = {
            Box(
                Modifier.size(28.dp).clip(CircleShape).background(paint(current))
                    .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Palette, null, Modifier.size(16.dp), tint = if (isLight(current)) Color.Black.copy(alpha = 0.7f) else Color.White)
            }
        },
    ) {
        ColorWindow(
            current = current,
            recent = Marks.colorList(prefs.recentColors),
            favorites = Marks.colorList(prefs.favoriteColors),
            onPick = { state.setColor(type, it) },
            onCommit = { prefs.recentColors = Marks.addRecentColor(prefs.recentColors, it) },
            onFavorite = { prefs.favoriteColors = Marks.toggleColor(prefs.favoriteColors, it) },
        )
    }
    WindowButton(label = "Opacity", icon = { Icon(Icons.Opacity, null) }) {
        OpacityWindow(hex = current, percent = state.opacityFor(type), onChange = { state.setOpacity(type, it) })
    }
}

/** The options of the extract brushes: heading level, list level and numbering, new group, direction of a flow. */
@Composable
private fun ExtractOptions(state: BrushState, k: BrushKind) {
    when (k) {
        BrushKind.HEADING -> (1..3).forEach { h ->
            RibbonButton("Heading $h", onClick = { state.heading = h }, selected = state.heading == h, hint = HintSide.LEFT) {
                Text("H$h", style = MaterialTheme.typography.labelLarge)
            }
        }
        BrushKind.ITEM -> {
            RibbonButton("Outdent", onClick = { state.level = (state.level - 1).coerceAtLeast(0) }, enabled = state.level > 0, hint = HintSide.LEFT) {
                Icon(Icons.FormatIndentDecrease, null)
            }
            Text(
                if (state.level == 0) "Top" else "L${state.level + 1}",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            RibbonButton("Indent", onClick = { state.level = (state.level + 1).coerceAtMost(4) }, enabled = state.level < 4, hint = HintSide.LEFT) {
                Icon(Icons.FormatIndentIncrease, null)
            }
            RibbonButton("Numbered", onClick = { state.ordered = !state.ordered }, selected = state.ordered, hint = HintSide.LEFT) {
                Icon(Icons.FormatListNumbered, null)
            }
        }
        BrushKind.FLOW -> RibbonButton("Top to bottom", onClick = { state.vertical = !state.vertical }, selected = state.vertical, hint = HintSide.LEFT) {
            Icon(Icons.ArrowDownward, null)
        }
        else -> Unit
    }
    if (k.grouped) {
        RibbonButton("New ${k.label.lowercase()}", onClick = { state.fresh = !state.fresh }, selected = state.fresh, hint = HintSide.LEFT) {
            Icon(Icons.Add, null)
        }
    }
}

/** Opens a window to pick the note the brush paints into (this PDF's own note or a topic note), or to start a new topic. */
@Composable
private fun NotePickerButton(state: BrushState, topics: List<TopicRecord>, onNewTopic: (String) -> Unit) {
    var asking by remember { mutableStateOf(false) }
    val title = topics.firstOrNull { it.id == state.target }?.title ?: "This PDF"
    WindowButton(label = "Note: " + title.take(28), icon = { Icon(Icons.StickyNote2, null) }) { close ->
        Column(Modifier.width(240.dp).heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
            Text(
                "Save into", Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            NoteRow("This PDF", state.target.isEmpty()) {
                state.target = ""
                close()
            }
            topics.forEach { t ->
                NoteRow(t.title, state.target == t.id) {
                    state.target = t.id
                    close()
                }
            }
            NoteRow("New topic…", false) {
                close()
                asking = true
            }
        }
    }
    if (asking) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("New topic note") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Title") }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    asking = false
                    onNewTopic(name.trim())
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun NoteRow(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text,
        Modifier.fillMaxWidth().clickable(onClick = onClick).defaultMinSize(minHeight = 44.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
