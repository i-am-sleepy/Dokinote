package app.dokinote.office.ui.editor

import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.dokinote.office.ui.kit.EditorPrefs
import app.dokinote.office.ui.kit.Icons

private class FontItem(val key: String, val name: String, val path: String?)

/**
 * The font name picker: a search field and a list where every name is drawn in its own font. The document's fonts come
 * first (also the ones this phone does not have, marked), then the recently picked ones, then all installed fonts.
 */
@Composable
fun FontPickerDialog(ui: EditorState, prefs: EditorPrefs, actions: EditorActions, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val families = remember { actions.fontFamilies() }
    val paths = remember(families) { families.associate { it.first.lowercase() to it.second } }
    val q = query.trim().lowercase()
    fun matches(n: String) = q.isEmpty() || n.lowercase().contains(q)

    val docItems = ui.docFonts.filter { matches(it) }.map { FontItem("d:$it", it, paths[it.lowercase()]) }
    val recentItems = prefs.recentFonts.filter { matches(it) }.map { FontItem("r:$it", it, paths[it.lowercase()]) }
    val allItems = families.filter { matches(it.first) }.map { FontItem("a:${it.first}", it.first, it.second) }

    fun pick(name: String) {
        actions.uno(".uno:CharFontName", fontNameArg(name))
        prefs.addRecentFont(name)
        onDismiss()
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp).heightIn(max = 560.dp),
        ) {
            Column {
                TextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text("Search fonts") }, leadingIcon = { Icon(Icons.Search, null) },
                    shape = RoundedCornerShape(20.dp),
                    colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                )
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    if (docItems.isNotEmpty()) {
                        item(key = "h-doc") { Header("In this document") }
                        items(docItems, key = { it.key }) { FontRow(it, ui.fontName) { pick(it.name) } }
                    }
                    if (recentItems.isNotEmpty()) {
                        item(key = "h-recent") { Header("Recent") }
                        items(recentItems, key = { it.key }) { FontRow(it, ui.fontName) { pick(it.name) } }
                    }
                    item(key = "h-all") { Header(if (families.isEmpty()) "Loading the font list ..." else "All fonts (${allItems.size})") }
                    items(allItems, key = { it.key }) { FontRow(it, ui.fontName) { pick(it.name) } }
                }
            }
        }
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

@Composable
private fun FontRow(item: FontItem, current: String, onClick: () -> Unit) {
    val family = remember(item.path) { item.path?.let { p -> runCatching { FontFamily(Typeface.createFromFile(p)) }.getOrNull() } }
    val on = item.name.equals(current, ignoreCase = true)
    Row(
        Modifier.fillMaxWidth().background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            item.name, Modifier.weight(1f), fontFamily = family, style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (item.path == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
        if (item.path == null) Text("not installed", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (on) Icon(Icons.Check, null)
    }
}
