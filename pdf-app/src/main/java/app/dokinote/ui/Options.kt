package app.dokinote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.dokinote.data.ExtractMark
import app.dokinote.data.PageTheme
import app.dokinote.data.Prefs
import app.dokinote.data.ScrollMode

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier = modifier,
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
    )
}

/** A labelled single-choice segmented control. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Choice(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, (value, text) ->
                SegmentedButton(
                    selected = value == selected,
                    onClick = { onSelect(value) },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                ) { Text(text, maxLines = 1) }
            }
        }
    }
}

/** A labelled single choice listed one per line, for options too long for [Choice]. */
@Composable
fun <T> ChoiceList(label: String, options: List<Triple<T, String, String>>, selected: T, onSelect: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(label, Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodyLarge)
        for ((value, title, detail) in options) {
            Row(
                Modifier.fillMaxWidth().clickable { onSelect(value) }.padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RadioButton(selected = value == selected, onClick = { onSelect(value) })
                Column {
                    Text(title, style = MaterialTheme.typography.bodyMedium)
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun SwitchRow(title: String, detail: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** Reading options, shared by Settings and the viewer's options sheet. */
@Composable
fun ViewerOptions(prefs: Prefs) {
    Choice(
        "Page movement",
        listOf(ScrollMode.CONTINUOUS to "Continuous", ScrollMode.PAGED to "Page by page"),
        prefs.scrollMode,
    ) { prefs.scrollMode = it }
    Choice(
        "Page colour",
        listOf(PageTheme.WHITE to "White", PageTheme.SEPIA to "Sepia", PageTheme.NIGHT to "Night"),
        prefs.pageTheme,
    ) { prefs.pageTheme = it }
    SwitchRow("Keep screen on", "While a document is open", prefs.keepScreenOn) { prefs.keepScreenOn = it }
    SwitchRow("Mark extracted text", "Shows which text on the page is already extracted to notes", prefs.showMarks) {
        prefs.showMarks = it
    }
    if (prefs.showMarks) {
        ChoiceList(
            "Extracted text looks like",
            listOf(
                Triple(ExtractMark.WASH, "Faint wash", "A pale tint behind the text"),
                Triple(ExtractMark.BAR, "Margin bar", "A thin line in the margin beside it"),
                Triple(ExtractMark.CORNERS, "Corner marks", "Small brackets where it starts and ends"),
                Triple(ExtractMark.BAR_CORNERS, "Bar and corners", "Both of those"),
                Triple(ExtractMark.DOTS, "Dotted line", "Dots under the text"),
            ),
            prefs.extractMark,
        ) { prefs.extractMark = it }
    }
    SwitchRow("Ask before deleting a text", "Off: deleting one extract or note row happens at once. Deleting a whole list or all extracts still asks", prefs.confirmDelete) {
        prefs.confirmDelete = it
    }
    SwitchRow("Split printed lists into items", "On: extracting a numbered or bulleted list as a list makes one item per printed item, nested as printed", prefs.splitLists) {
        prefs.splitLists = it
    }
    SwitchRow("Strikethroughs in notes", "Off: a strikethrough stays in the PDF only, not in the note", prefs.strikeInNotes) {
        prefs.strikeInNotes = it
    }
    SwitchRow("Import annotations from other apps", "On: highlights, underlines, strikethroughs and squiggly underlines made in other PDF apps become marks you can edit here. The PDF is changed only when you change or delete one", prefs.importExternal) {
        prefs.importExternal = it
    }
    SwitchRow("Add imported annotations to notes", "Off: imported marks stay in the PDF only, not in the note. Changes reach each PDF when you next open it", prefs.importToNotes) {
        prefs.importToNotes = it
    }
    SwitchRow("Live to Obsidian", "Shows the page, selection and extracted passages in the Obsidian plugin (needs the vault folder)", prefs.liveObsidian) {
        prefs.liveObsidian = it
    }
    SwitchRow("Sharper rendering", "Smoother edges, slower on scanned pages", prefs.sharpRendering) {
        prefs.sharpRendering = it
    }
}
