package app.dokinote.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.dokinote.data.ObsidianPlugin
import app.dokinote.data.Prefs
import app.dokinote.data.ThemeMode
import app.dokinote.ui.theme.toneColor
import app.dokinote.ui.viewer.VaultPicker
import kotlin.math.abs

private val ACCENTS = listOf(
    "Blue" to 285f, "Violet" to 315f, "Pink" to 355f, "Red" to 35f,
    "Orange" to 65f, "Gold" to 90f, "Green" to 145f, "Teal" to 200f,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(prefs: Prefs, onBack: () -> Unit) {
    val context = LocalContext.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            SectionTitle("Appearance", Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            Choice(
                "Theme",
                listOf(ThemeMode.SYSTEM to "System", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark"),
                prefs.themeMode,
            ) { prefs.themeMode = it }
            SwitchRow(
                "True black", "Pure black backgrounds in dark theme", prefs.trueBlack,
                enabled = prefs.themeMode != ThemeMode.LIGHT,
            ) { prefs.trueBlack = it }
            if (Build.VERSION.SDK_INT >= 31) {
                SwitchRow("Wallpaper colours", "Material You: follow the phone's colours", prefs.wallpaperColors) {
                    prefs.wallpaperColors = it
                }
            }
            Text(
                "Accent colour", style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ACCENTS.forEach { (name, hue) ->
                    val selected = !prefs.wallpaperColors && abs(prefs.accentHue - hue) < 0.5f
                    Box(
                        Modifier.size(44.dp).clip(CircleShape).background(toneColor(hue, 48.0, 55.0))
                            .border(
                                if (selected) 3.dp else 0.dp,
                                if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                CircleShape,
                            )
                            .clickable {
                                prefs.accentHue = hue
                                prefs.wallpaperColors = false
                            }
                            .semantics { contentDescription = name },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) Icon(Icons.Check, null, tint = Color.White)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            val spectrum = Brush.horizontalGradient((0..12).map { toneColor(it * 30f, 48.0, 55.0) })
            Column(Modifier.padding(horizontal = 20.dp)) {
                Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(spectrum))
                Slider(
                    value = prefs.accentHue,
                    onValueChange = {
                        prefs.accentHue = it
                        prefs.wallpaperColors = false
                    },
                    valueRange = 0f..360f,
                    modifier = Modifier.semantics { contentDescription = "Custom accent hue" },
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            SectionTitle("Reading", Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            ViewerOptions(prefs)
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            SectionTitle("Notes", Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            VaultRow(prefs)
            PluginRow(prefs)
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
            Text(
                "Dokinote PDF $version\nAGPL-3.0-or-later. PDF engine: MuPDF, © Artifex Software.\n" +
                    "Works offline: this app has no internet permission.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(20.dp),
            )
        }
    }
}

/** Installs or updates the Obsidian plugin in the chosen vault (it is switched on in Obsidian itself). */
@Composable
private fun PluginRow(prefs: Prefs) {
    val context = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    val vault = prefs.vaultPath
    val state = remember(vault, tick) {
        if (vault.isBlank()) null else ObsidianPlugin.state(context, java.io.File(vault))
    }
    val (detail, action) = when (state) {
        null -> "Choose the vault folder first." to null
        ObsidianPlugin.State.NOT_BUNDLED -> "This build does not contain the plugin." to null
        ObsidianPlugin.State.NOT_A_VAULT -> "That folder has no .obsidian folder. Open it once in Obsidian." to null
        ObsidianPlugin.State.NOT_INSTALLED ->
            "Live page view and extract tools inside Obsidian. After installing, switch it on in Obsidian: Settings > Community plugins." to "Install"
        ObsidianPlugin.State.OUTDATED -> "A newer version is ready. Restart Obsidian after updating." to "Update"
        ObsidianPlugin.State.UP_TO_DATE -> "Installed and up to date. Switch it on in Obsidian: Settings > Community plugins." to null
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("Obsidian plugin", style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null) {
            TextButton(onClick = {
                val err = ObsidianPlugin.install(context, java.io.File(vault))
                Toast.makeText(context, err ?: "Plugin copied into the vault", Toast.LENGTH_LONG).show()
                tick++
            }) { Text(action) }
        }
    }
}

/** Where extracted text is saved: an Obsidian vault folder on this phone. */
@Composable
private fun VaultRow(prefs: Prefs) {
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { picking = true }.padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("Obsidian vault", style = MaterialTheme.typography.bodyLarge)
            Text(
                prefs.vaultPath.ifBlank { "Not chosen yet. Extracted text becomes notes in this folder." },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (prefs.vaultPath.isNotBlank()) TextButton(onClick = { prefs.vaultPath = "" }) { Text("Clear") }
    }
    if (picking) {
        VaultPicker(
            onPick = { f ->
                if (f.canWrite()) {
                    prefs.vaultPath = f.absolutePath
                    picking = false
                } else {
                    Toast.makeText(context, "That folder is not writable", Toast.LENGTH_LONG).show()
                }
            },
            onDismiss = { picking = false },
        )
    }
}
