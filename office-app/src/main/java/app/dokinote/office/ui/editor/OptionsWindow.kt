package app.dokinote.office.ui.editor

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.dokinote.office.home.data.Prefs
import app.dokinote.office.home.data.ThemeMode
import app.dokinote.office.home.ui.isDark
import app.dokinote.office.ui.kit.EditorPrefs
import app.dokinote.office.ui.kit.RibbonSide

@Composable
private fun <T> Segmented(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            options.forEach { (value, text) ->
                val on = value == selected
                Box(
                    Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                        .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                        .clickable { onSelect(value) }.padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                        color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = value, onCheckedChange = onChange)
    }
}

/** Look and feel: theme, colours and which edge the vertical ribbon sits on. */
@Composable
fun OptionsWindow(prefs: EditorPrefs, appPrefs: Prefs, onProbe: () -> Unit = {}, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Options", style = MaterialTheme.typography.titleLarge)
                Text("Appearance", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Segmented(
                    "Theme", listOf(ThemeMode.SYSTEM to "System", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark"),
                    appPrefs.themeMode,
                ) { appPrefs.themeMode = it }
                if (Build.VERSION.SDK_INT >= 31) SwitchRow("Wallpaper colors", appPrefs.wallpaperColors) { appPrefs.wallpaperColors = it }
                if (Build.VERSION.SDK_INT < 31 || !appPrefs.wallpaperColors) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Accent color", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            Box(Modifier.size(24.dp).clip(CircleShape).background(Color.hsv(appPrefs.accentHue, 0.55f, 0.85f)))
                        }
                        Slider(value = appPrefs.accentHue, onValueChange = { appPrefs.accentHue = it }, valueRange = 0f..360f)
                    }
                }
                Text("Ribbons", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Segmented(
                    "Vertical ribbon side", listOf(RibbonSide.RIGHT to "Right", RibbonSide.LEFT to "Left"),
                    prefs.ribbonSide,
                ) { prefs.ribbonSide = it }
                SwitchRow("Show render statistics", prefs.showStats) { prefs.showStats = it }
                Text(
                    "Probe LibreOffice dialogs (diagnostic)", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onProbe(); onDismiss() }.padding(vertical = 10.dp),
                )
                Text(
                    "Long-press a ribbon button to see its name.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
