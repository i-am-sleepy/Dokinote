package app.dokinote.office.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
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

/** The Font strip: font name, size, bold / italic / underline, effects, case, spacing, colours, clear formatting. */
@Composable
internal fun TextTools(ui: EditorState, prefs: EditorPrefs, a: EditorActions, hint: HintSide) {
    var fontDialog by remember { mutableStateOf(false) }
    RibbonButton(
        if (ui.fontName.isEmpty()) "Font" else "Font: ${ui.fontName}", onClick = { fontDialog = true }, hint = hint,
    ) { Text("Aa", style = MaterialTheme.typography.labelLarge) }
    WindowButton(
        label = "Font size", hint = hint,
        icon = { Text(if (ui.fontSize > 0f) sizeLabel(ui.fontSize) else "Pt", style = MaterialTheme.typography.labelLarge, maxLines = 1) },
    ) { close ->
        SizeWindow(ui.fontSize) { pt ->
            a.uno(".uno:FontHeight", fontHeightArg(pt))
            close()
        }
    }
    RibbonButton("Larger text", onClick = { a.uno(".uno:Grow") }, hint = hint) { Icon(Icons.TextIncrease, null) }
    RibbonButton("Smaller text", onClick = { a.uno(".uno:Shrink") }, hint = hint) { Icon(Icons.TextDecrease, null) }
    Box(Modifier.padding(vertical = 3.dp)) { RibbonDivider(24.dp, 1.dp) }
    RibbonButton("Bold", onClick = { a.uno(".uno:Bold") }, selected = ui.bold, hint = hint) { Icon(Icons.FormatBold, null) }
    RibbonButton("Italic", onClick = { a.uno(".uno:Italic") }, selected = ui.italic, hint = hint) { Icon(Icons.FormatItalic, null) }
    RibbonButton("Underline", onClick = { a.uno(".uno:Underline") }, selected = ui.underline, hint = hint) { Icon(Icons.FormatUnderlined, null) }
    WindowButton(label = "Effects and underline style", hint = hint, icon = { Icon(Icons.FormatStrikethrough, null) }) { _ -> EffectsWindow(ui, a) }
    WindowButton(label = "Change case", hint = hint, icon = { Text("aA", style = MaterialTheme.typography.labelLarge) }) { close ->
        ChoiceWindow(
            listOf(
                "UPPERCASE" to ".uno:ChangeCaseToUpper", "lowercase" to ".uno:ChangeCaseToLower", "Sentence case" to ".uno:ChangeCaseToSentenceCase",
                "Capitalize Each Word" to ".uno:ChangeCaseToTitleCase", "tOGGLE cASE" to ".uno:ChangeCaseToToggleCase",
            ),
        ) { cmd -> a.uno(cmd); close() }
    }
    WindowButton(label = "Character spacing", hint = hint, icon = { Text("A↔A", style = MaterialTheme.typography.labelSmall, maxLines = 1) }) { close ->
        Column(Modifier.width(210.dp).padding(vertical = 8.dp)) {
            listOf("Very tight (-1 pt)" to -35, "Tight (-0.5 pt)" to -18, "Normal" to 0, "Loose (+1 pt)" to 35, "Very loose (+3 pt)" to 106).forEach { (label, v) ->
                Text(
                    label, style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().clickable { a.uno(".uno:Spacing", spacingArg(v)); close() }.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
        }
    }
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
    RibbonButton("Clear formatting", onClick = { a.uno(".uno:ResetAttributes") }, hint = hint) { Icon(Icons.FormatClear, null) }
    if (fontDialog) FontPickerDialog(ui, prefs, a) { fontDialog = false }
}

@Composable
private fun ChoiceWindow(items: List<Pair<String, String>>, onPick: (String) -> Unit) {
    Column(Modifier.width(230.dp).padding(vertical = 8.dp)) {
        items.forEach { (label, cmd) ->
            Text(
                label, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.fillMaxWidth().clickable { onPick(cmd) }.padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun EffectRow(icon: ImageVector?, label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(22.dp)) else Box(Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Strikethrough, super / subscript, small capitals, shadow, outline, and the underline styles. */
@Composable
private fun EffectsWindow(ui: EditorState, a: EditorActions) {
    Column(Modifier.width(250.dp).padding(vertical = 8.dp)) {
        EffectRow(Icons.FormatStrikethrough, "Strikethrough", ui.strike) { a.uno(".uno:Strikeout") }
        EffectRow(Icons.Superscript, "Superscript", ui.superscript) { a.uno(".uno:SuperScript") }
        EffectRow(Icons.Subscript, "Subscript", ui.subscript) { a.uno(".uno:SubScript") }
        EffectRow(null, "Small capitals", ui.flags["SmallCaps"] == true) { a.uno(".uno:SmallCaps") }
        EffectRow(null, "Shadow", ui.flags["Shadowed"] == true) { a.uno(".uno:Shadowed") }
        EffectRow(null, "Outline", ui.flags["OutlineFont"] == true) { a.uno(".uno:OutlineFont") }
        Text(
            "Underline style", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        EffectRow(Icons.FormatUnderlined, "Single", false) { a.uno(".uno:Underline") }
        EffectRow(null, "Double", ui.flags["UnderlineDouble"] == true) { a.uno(".uno:UnderlineDouble") }
        EffectRow(null, "Dotted", ui.flags["UnderlineDotted"] == true) { a.uno(".uno:UnderlineDotted") }
    }
}

/** Alignment, indent and line spacing. */
@Composable
internal fun ParagraphTools(ui: EditorState, prefs: EditorPrefs, a: EditorActions, hint: HintSide) {
    RibbonButton("Align left", onClick = { a.uno(".uno:LeftPara") }, selected = ui.align == 0, hint = hint) { Icon(Icons.FormatAlignLeft, null) }
    RibbonButton("Center", onClick = { a.uno(".uno:CenterPara") }, selected = ui.align == 1, hint = hint) { Icon(Icons.FormatAlignCenter, null) }
    RibbonButton("Align right", onClick = { a.uno(".uno:RightPara") }, selected = ui.align == 2, hint = hint) { Icon(Icons.FormatAlignRight, null) }
    RibbonButton("Justify", onClick = { a.uno(".uno:JustifyPara") }, selected = ui.align == 3, hint = hint) { Icon(Icons.FormatAlignJustify, null) }
    Box(Modifier.padding(vertical = 3.dp)) { RibbonDivider(24.dp, 1.dp) }
    WindowButton(label = "Bullets, numbering and multilevel lists", hint = hint, icon = { Icon(Icons.FormatListBulleted, null) }) { close -> ListWindow(a, close) }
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
    WindowButton(label = "Space around the paragraph", hint = hint, icon = { Text("¶↕", style = MaterialTheme.typography.labelMedium) }) { _ ->
        Column(Modifier.width(250.dp).padding(vertical = 8.dp)) {
            listOf("More space before and after" to ".uno:ParaspaceIncrease", "Less space before and after" to ".uno:ParaspaceDecrease").forEach { (label, cmd) ->
                Text(
                    label, style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().clickable { a.uno(cmd) }.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
        }
    }
    WindowButton(
        label = "Paragraph shading", hint = hint,
        icon = {
            Icon(Icons.FormatColorFill, null)
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).size(18.dp, 4.dp).background(paint(ui.shadeColor)))
        },
    ) { close ->
        ColorChooser(
            prefs, ui.shadeColor, "No shading",
            onPick = { ui.shadeColor = it },
            onCommit = { prefs.addRecent(it); a.uno(".uno:BackgroundColor", colorArg("BackgroundColor", Hex.rgb(it))) },
            onNone = { a.uno(".uno:BackgroundColor", colorArg("BackgroundColor", -1)); close() },
        )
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


private fun presetArg(name: String, n: Int) = "{\"$name\":{\"type\":\"short\",\"value\":\"$n\"}}"

@Composable
private fun ListChip(label: String, wide: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.then(if (wide) Modifier.width(132.dp) else Modifier.width(52.dp)).height(44.dp)
            .clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = if (wide) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleMedium, maxLines = 1)
    }
}

@Composable
private fun ChipGrid(labels: List<String>, perRow: Int, wide: Boolean, onPick: (Int) -> Unit) {
    labels.chunked(perRow).forEachIndexed { r, row ->
        Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEachIndexed { c, label -> ListChip(label, wide) { onPick(r * perRow + c) } }
        }
    }
}

/**
 * LibreOffice's own list library: seven bullet styles, seven numbering styles and seven multilevel styles, applied to the
 * selected paragraphs (commands SetBullet / SetNumber / SetOutline, argument = the style number). The level of an item is
 * the indent buttons. Each choice is written into the file's numbering definitions when saving.
 */
@Composable
private fun ListWindow(a: EditorActions, close: () -> Unit) {
    fun title(t: String) = @Composable { Text(t, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp, bottom = 6.dp)) }
    Column(Modifier.width(300.dp).padding(14.dp)) {
        title("Bullets")()
        ChipGrid(listOf("•", "●", "◆", "■", "➔", "➢", "✗"), 5, false) { i -> a.uno(".uno:SetBullet", presetArg("SetBullet", i + 1)); close() }
        title("Numbering")()
        ChipGrid(listOf("1)", "1.", "(1)", "I.", "A)", "a)", "(a)"), 5, false) { i -> a.uno(".uno:SetNumber", presetArg("SetNumber", i + 1)); close() }
        title("Multilevel")()
        ChipGrid(
            listOf("I. A. 1. a.", "A. 1. a. 1.", "1. 1. 1. 1.", "1. 1.1. a) •", "A. I. a. i.", "1) a) 1) A)", "1  1.1  1.1.1"),
            2, true,
        ) { i -> a.uno(".uno:SetOutline", presetArg("SetOutline", i + 1)); close() }
        Text(
            "No list", style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { a.uno(".uno:RemoveBullets"); close() }.padding(vertical = 12.dp, horizontal = 8.dp),
        )
    }
}
