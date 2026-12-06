package app.dokinote.ui.viewer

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.annot.Annotation
import app.dokinote.annot.Marks
import app.dokinote.annot.TopicRecord
import app.dokinote.data.ExtractDefaults
import app.dokinote.data.ListChoice
import app.dokinote.data.SelectionData
import app.dokinote.ui.Icons

/**
 * What a brush makes of the text it paints. SCROLL is the hand: normal reading, nothing is painted. The last four are
 * marks ([markType]): painted on the page, written into the PDF and, in the note, shown as the matching Obsidian mark.
 */
enum class BrushKind(val label: String, val markType: String? = null) {
    SCROLL("Scroll"), PARAGRAPH("Paragraph"), HEADING("Heading"), QUOTE("Quote"), ITEM("List"), LINE("Line"), FLOW("Flow"),
    HIGHLIGHT("Highlight", Marks.HIGHLIGHT), UNDERLINE("Underline", Marks.UNDERLINE),
    STRIKE("Strike", Marks.STRIKE), SQUIGGLY("Squiggle", Marks.SQUIGGLY);

    /** True for the brushes whose texts gather in one list / line / flow record. */
    val grouped: Boolean get() = this == ITEM || this == LINE || this == FLOW

    /** Lists, lines and flows are all list records; the style tells them apart. */
    fun holds(a: Annotation): Boolean = when (this) {
        ITEM -> a.style.isEmpty()
        LINE -> a.style == "line"
        FLOW -> a.style == "flow" || a.style == "vflow"
        else -> false
    }
}

/** The brush ribbon's choices. Lives as long as the open document. */
@Stable
class BrushState {
    var on by mutableStateOf(false)
    var kind by mutableStateOf(
        BrushKind.entries.firstOrNull { it != BrushKind.SCROLL && it.name.lowercase() == ExtractDefaults.kind } ?: BrushKind.PARAGRAPH,
    )
    var heading by mutableIntStateOf(ExtractDefaults.headingLevel)
    var level by mutableIntStateOf(ExtractDefaults.level)
    var vertical by mutableStateOf(ExtractDefaults.vertical)
    var ordered by mutableStateOf(false)

    /** The next list / line / flow text starts a new group instead of joining the last one. */
    var fresh by mutableStateOf(true)

    /** Where texts go: "" is this PDF's own note, otherwise a topic id. */
    var target by mutableStateOf("")

    private val markColors = mutableStateMapOf<String, String>()

    /** The colour chosen for a mark type (its default until the user picks one). */
    fun colorFor(type: String): String = markColors[type] ?: Marks.defaultColor(type)

    fun setColor(type: String, hex: String) {
        markColors[type] = hex
    }

    /** Extracts made by brushes, newest last, for Undo. */
    val done = mutableStateListOf<String>()

    /** True while strokes paint (the hand brush leaves the page alone). */
    val painting: Boolean get() = on && kind != BrushKind.SCROLL
}

/** One painted stroke with the brush settings of that moment. Saved later, in order. */
class Splash(
    val sel: SelectionData, val kind: BrushKind, val heading: Int, val level: Int,
    val vertical: Boolean, val ordered: Boolean, val startsGroup: Boolean, val target: String,
    /** "" for the text brushes; the mark type (and its colour) for the mark brushes. */
    val mark: String = "", val color: String = "",
)

/** Captures the stroke with the current settings; a list-like brush then continues its group until "New" is chosen. */
fun BrushState.splash(sel: SelectionData): Splash {
    val type = kind.markType
    val s = Splash(sel, kind, heading, level, vertical, ordered, fresh, target, type.orEmpty(), if (type != null) colorFor(type) else "")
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

/**
 * Floating ribbon above the bottom bar: pick a brush, its options and the note, then drag over text in the page.
 * [padBottom] adds the system bar inset when no bottom bar sits below the ribbon.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrushRibbon(
    state: BrushState,
    topics: List<TopicRecord>,
    padBottom: Boolean,
    noteOpen: Boolean,
    onNoteView: () -> Unit,
    onNewTopic: (String) -> Unit,
    onUndo: () -> Unit,
    onClose: () -> Unit,
) {
    val inset = if (padBottom) {
        Modifier.windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Bottom))
    } else {
        Modifier
    }
    Surface(
        modifier = Modifier.fillMaxWidth().then(inset).padding(horizontal = 8.dp, vertical = 6.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    BrushKind.entries.forEach { k ->
                        FilterChip(selected = state.kind == k, onClick = { state.kind = k }, label = { Text(k.label, maxLines = 1) })
                    }
                }
                TextButton(onClick = onUndo, enabled = state.done.isNotEmpty()) {
                    Text(if (state.done.isEmpty()) "Undo" else "Undo (${state.done.size})")
                }
                IconButton(onClick = onClose) { Icon(Icons.Close, "Close brushes") }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NoteChip(state, topics, onNewTopic)
                FilterChip(selected = noteOpen, onClick = onNoteView, label = { Text("Live note") })
                val k = state.kind
                if (k == BrushKind.SCROLL) {
                    Text(
                        "Pick a brush, then drag over text",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (k == BrushKind.HEADING) {
                    (1..3).forEach { h ->
                        FilterChip(selected = state.heading == h, onClick = { state.heading = h }, label = { Text("H$h") })
                    }
                }
                if (k == BrushKind.ITEM) {
                    AssistChip(onClick = { state.level = (state.level - 1).coerceAtLeast(0) }, enabled = state.level > 0, label = { Text("Outdent") })
                    Text(
                        if (state.level == 0) "Top level" else "Level ${state.level + 1}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    AssistChip(onClick = { state.level = (state.level + 1).coerceAtMost(4) }, enabled = state.level < 4, label = { Text("Indent") })
                    FilterChip(selected = state.ordered, onClick = { state.ordered = !state.ordered }, label = { Text("Numbered") })
                }
                k.markType?.let { type ->
                    Marks.palette.forEach { hex ->
                        ColorDot(hex, selected = state.colorFor(type).equals(hex, ignoreCase = true), onClick = { state.setColor(type, hex) })
                    }
                }
                if (k.grouped) {
                    FilterChip(
                        selected = state.fresh, onClick = { state.fresh = !state.fresh },
                        label = { Text("New ${k.label.lowercase()}") },
                    )
                }
                if (k == BrushKind.FLOW) {
                    FilterChip(selected = state.vertical, onClick = { state.vertical = !state.vertical }, label = { Text("Top to bottom") })
                }
            }
        }
    }
}

/** A round colour chip for the mark brushes. */
@Composable
private fun ColorDot(hex: String, selected: Boolean, onClick: () -> Unit) {
    val ring = MaterialTheme.colorScheme.onSurface
    Box(
        Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(Color(0xFF000000.toInt() or Marks.rgb(hex)))
            .border(if (selected) 3.dp else 1.dp, if (selected) ring else ring.copy(alpha = 0.25f), CircleShape)
            .clickable(onClick = onClick),
    )
}

@Composable
private fun NoteChip(state: BrushState, topics: List<TopicRecord>, onNewTopic: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    val title = topics.firstOrNull { it.id == state.target }?.title ?: "This PDF"
    Box {
        AssistChip(
            onClick = { menu = true },
            label = { Text("Note: $title", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 170.dp)) },
            trailingIcon = { Icon(Icons.KeyboardArrowDown, null, Modifier.size(18.dp)) },
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("This PDF") }, onClick = {
                state.target = ""
                menu = false
            })
            topics.forEach { t ->
                DropdownMenuItem(text = { Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, onClick = {
                    state.target = t.id
                    menu = false
                })
            }
            DropdownMenuItem(text = { Text("New topic…") }, onClick = {
                menu = false
                asking = true
            })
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
