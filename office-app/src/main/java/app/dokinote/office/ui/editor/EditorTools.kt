package app.dokinote.office.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.dokinote.office.ui.kit.ColorWindow
import app.dokinote.office.ui.kit.HintSide
import app.dokinote.office.ui.kit.Hex
import app.dokinote.office.ui.kit.Icons
import app.dokinote.office.ui.kit.RibbonButton
import app.dokinote.office.ui.kit.RibbonDivider
import app.dokinote.office.ui.kit.EditorPrefs
import app.dokinote.office.ui.kit.WindowButton

private fun paint(hex: String) = Color(0xFF000000.toInt() or Hex.rgb(hex))

private fun sizeLabel(pt: Float): String = if (pt % 1f == 0f) pt.toInt().toString() else "%.1f".format(pt)

/** Character formatting: bold, italic, underline, strike, size, colours, super/subscript. */
@Composable
internal fun TextTools(ui: EditorState, prefs: EditorPrefs, a: EditorActions, hint: HintSide) {
    RibbonButton("Bold", onClick = { a.uno(".uno:Bold") }, selected = ui.bold, hint = hint) { Icon(Icons.FormatBold, null) }
    RibbonButton("Italic", onClick = { a.uno(".uno:Italic") }, selected = ui.italic, hint = hint) { Icon(Icons.FormatItalic, null) }
    RibbonButton("Underline", onClick = { a.uno(".uno:Underline") }, selected = ui.underline, hint = hint) { Icon(Icons.FormatUnderlined, null) }
    RibbonButton("Strikethrough", onClick = { a.uno(".uno:Strikeout") }, selected = ui.strike, hint = hint) { Icon(Icons.FormatStrikethrough, null) }
    Box(Modifier.padding(vertical = 3.dp)) { RibbonDivider(24.dp, 1.dp) }
    RibbonButton("Larger text", onClick = { a.uno(".uno:Grow") }, hint = hint) { Icon(Icons.TextIncrease, null) }
    WindowButton(
        label = "Font size", hint = hint,
        icon = { Text(if (ui.fontSize > 0f) sizeLabel(ui.fontSize) else "Aa", style = MaterialTheme.typography.labelLarge, maxLines = 1) },
    ) { close ->
        SizeWindow(ui.fontSize) { pt ->
            a.uno(".uno:FontHeight", fontHeightArg(pt))
            close()
        }
    }
    RibbonButton("Smaller text", onClick = { a.uno(".uno:Shrink") }, hint = hint) { Icon(Icons.TextDecrease, null) }
    Box(Modifier.padding(vertical = 3.dp)) { RibbonDivider(24.dp, 1.dp) }
    WindowButton(
        label = "Text color", hint = hint,
        icon = {
            Icon(Icons.FormatColorText, null)
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).size(18.dp, 4.dp).background(paint(ui.textColor)))
        },
    ) { close ->
        ColorChooser(
            prefs, ui.textColor, "Automatic color",
            onPick = { ui.textColor = it },
            onCommit = { prefs.addRecent(it); a.uno(".uno:Color", colorArg("Color", Hex.rgb(it))) },
            onNone = { a.uno(".uno:Color", colorArg("Color", -1)); close() },
        )
    }
    WindowButton(
        label = "Highlight", hint = hint,
        icon = {
            Icon(Icons.InkHighlighter, null)
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).size(18.dp, 4.dp).background(paint(ui.highlightColor)))
        },
    ) { close ->
        ColorChooser(
            prefs, ui.highlightColor, "No highlight",
            onPick = { ui.highlightColor = it },
            onCommit = { prefs.addRecent(it); a.uno(".uno:BackColor", colorArg("BackColor", Hex.rgb(it))) },
            onNone = { a.uno(".uno:BackColor", colorArg("BackColor", -1)); close() },
        )
    }
    Box(Modifier.padding(vertical = 3.dp)) { RibbonDivider(24.dp, 1.dp) }
    RibbonButton("Superscript", onClick = { a.uno(".uno:SuperScript") }, selected = ui.superscript, hint = hint) { Icon(Icons.Superscript, null) }
    RibbonButton("Subscript", onClick = { a.uno(".uno:SubScript") }, selected = ui.subscript, hint = hint) { Icon(Icons.Subscript, null) }
}

/** Alignment, indent and line spacing. */
@Composable
internal fun ParagraphTools(ui: EditorState, a: EditorActions, hint: HintSide) {
    RibbonButton("Align left", onClick = { a.uno(".uno:LeftPara") }, selected = ui.align == 0, hint = hint) { Icon(Icons.FormatAlignLeft, null) }
    RibbonButton("Center", onClick = { a.uno(".uno:CenterPara") }, selected = ui.align == 1, hint = hint) { Icon(Icons.FormatAlignCenter, null) }
    RibbonButton("Align right", onClick = { a.uno(".uno:RightPara") }, selected = ui.align == 2, hint = hint) { Icon(Icons.FormatAlignRight, null) }
    RibbonButton("Justify", onClick = { a.uno(".uno:JustifyPara") }, selected = ui.align == 3, hint = hint) { Icon(Icons.FormatAlignJustify, null) }
    Box(Modifier.padding(vertical = 3.dp)) { RibbonDivider(24.dp, 1.dp) }
    RibbonButton("Decrease indent", onClick = { a.uno(".uno:DecrementIndent") }, hint = hint) { Icon(Icons.FormatIndentDecrease, null) }
    RibbonButton("Increase indent", onClick = { a.uno(".uno:IncrementIndent") }, hint = hint) { Icon(Icons.FormatIndentIncrease, null) }
    WindowButton(label = "Line spacing", hint = hint, icon = { Icon(Icons.FormatLineSpacing, null) }) { close ->
        Column(Modifier.width(180.dp).padding(vertical = 8.dp)) {
            listOf("Single" to ".uno:SpacePara1", "1.5 lines" to ".uno:SpacePara15", "Double" to ".uno:SpacePara2").forEach { (label, cmd) ->
                Text(
                    label, style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().clickable { a.uno(cmd); close() }.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
        }
    }
}

/** Cut, copy, paste and select all. */
@Composable
internal fun EditTools(a: EditorActions, hint: HintSide) {
    RibbonButton("Cut", onClick = { a.copy(cut = true) }, hint = hint) { Icon(Icons.ContentCut, null) }
    RibbonButton("Copy", onClick = { a.copy(cut = false) }, hint = hint) { Icon(Icons.ContentCopy, null) }
    RibbonButton("Paste", onClick = { a.paste() }, hint = hint) { Icon(Icons.ContentPaste, null) }
    RibbonButton("Select all", onClick = { a.uno(".uno:SelectAll") }, hint = hint) { Icon(Icons.SelectAll, null) }
}

@Composable
private fun SizeWindow(current: Float, onPick: (Float) -> Unit) {
    val sizes = listOf(8f, 9f, 10f, 10.5f, 11f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 32f, 36f, 48f, 72f)
    Column(Modifier.width(140.dp).heightIn(max = 340.dp).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
        sizes.forEach { pt ->
            val sel = pt == current
            Text(
                sizeLabel(pt), style = MaterialTheme.typography.bodyLarge,
                color = if (sel) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth()
                    .background(if (sel) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                    .clickable { onPick(pt) }.padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun ColorChooser(
    prefs: EditorPrefs, current: String, noneLabel: String,
    onPick: (String) -> Unit, onCommit: (String) -> Unit, onNone: () -> Unit,
) {
    Column(Modifier.width(284.dp)) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).clickable { onNone() }
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.FormatClear, null, Modifier.size(20.dp))
            Text(noneLabel, style = MaterialTheme.typography.bodyLarge)
        }
        ColorWindow(
            current = current,
            recent = prefs.recentColors,
            favorites = prefs.favoriteColors,
            onPick = onPick,
            onCommit = onCommit,
            onFavorite = { prefs.toggleFavorite(it) },
        )
    }
}
