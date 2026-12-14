package app.dokinote.ui.viewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.annot.BlankPage
import app.dokinote.annot.PageSlot
import app.dokinote.annot.PageSource
import app.dokinote.annot.PageTemplate
import app.dokinote.engine.DocSession
import app.dokinote.ui.Icons

/**
 * "Add page" in the manner of Xodo: pick the paper (blank, lined or squared), its size, colour and orientation and how many
 * pages to add. [where] says in words where they will go; [current] is the size of the page the reader is on.
 */
@Composable
fun AddPageDialog(
    session: DocSession,
    current: Pair<Float, Float>,
    where: String,
    onDismiss: () -> Unit,
    onAdd: (List<PageSource>) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var template by remember { mutableStateOf(PageTemplate.BLANK) }
    var sizeAt by remember { mutableIntStateOf(0) }
    var tintAt by remember { mutableIntStateOf(0) }
    var landscape by remember { mutableStateOf(current.first > current.second) }
    var count by remember { mutableStateOf("1") }

    val sizes = remember(current) {
        listOf(
            "Same as this page" to current,
            "A4" to (BlankPage.A4_W to BlankPage.A4_H),
            "Letter" to (BlankPage.LETTER_W to BlankPage.LETTER_H),
            "A5" to (BlankPage.A5_W to BlankPage.A5_H),
        )
    }
    val tints = remember {
        listOf(
            "White" to 0xFFFFFF, "Cream" to 0xF8F1DC, "Light grey" to 0xEEEEEE,
            "Light blue" to 0xE3F2FD, "Light green" to 0xE8F5E9, "Dark" to 0x202124,
        )
    }
    val n = count.toIntOrNull()?.takeIf { it in 1..1000 }
    fun spec(t: PageTemplate): BlankPage {
        val (w, h) = sizes[sizeAt].second
        return BlankPage(w, h, t, tints[tintAt].second).oriented(landscape)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add pages") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "They go $where.", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    for ((t, label) in listOf(PageTemplate.BLANK to "Blank", PageTemplate.LINED to "Lined", PageTemplate.GRID to "Grid")) {
                        val on = template == t
                        Column(
                            Modifier.clickable { template = t }.padding(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier.width(64.dp).height(88.dp)
                                    .border(if (on) 3.dp else 1.dp, if (on) colors.primary else colors.outlineVariant, RoundedCornerShape(6.dp))
                                    .padding(4.dp),
                            ) {
                                PageThumb(session, PageSlot(0, PageSource.Blank(spec(t))), 0, Modifier.fillMaxWidth().height(80.dp))
                            }
                            Text(
                                label, style = MaterialTheme.typography.labelMedium,
                                color = if (on) colors.primary else colors.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
                Chooser("Page size", sizes[sizeAt].first, sizes.map { it.first }) { sizeAt = it }
                Chooser("Page colour", tints[tintAt].first, tints.map { it.first }) { tintAt = it }
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Orientation", Modifier.weight(0.45f), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    Row(Modifier.weight(0.55f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = !landscape, onClick = { landscape = false }, label = { Text("Portrait") })
                        FilterChip(selected = landscape, onClick = { landscape = true }, label = { Text("Landscape") })
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Pages", Modifier.weight(0.45f), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    OutlinedTextField(
                        value = count, onValueChange = { v -> count = v.filter { it.isDigit() }.take(4) },
                        singleLine = true, isError = n == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        supportingText = { Text("1 to 1000") },
                        modifier = Modifier.weight(0.55f),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = n != null, onClick = { n?.let { onAdd(List(it) { PageSource.Blank(spec(template)) }) } }) { Text("ADD") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("CANCEL") } },
    )
}

@Composable
private fun Chooser(label: String, value: String, options: List<String>, onPick: (Int) -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(0.45f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.weight(0.55f)) {
            OutlinedButton(
                onClick = { menuOpen = true }, modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Text(value, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.size(4.dp))
                Icon(Icons.KeyboardArrowDown, null)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                options.forEachIndexed { i, o ->
                    DropdownMenuItem(text = { Text(o) }, onClick = {
                        menuOpen = false
                        onPick(i)
                    })
                }
            }
        }
    }
}
