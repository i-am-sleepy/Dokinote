package app.dokinote.office.home.ui

import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.dokinote.office.BuildInfoB
import app.dokinote.office.MainActivity
import app.dokinote.office.compat.FontInstaller
import app.dokinote.office.home.HomeModel
import app.dokinote.office.home.data.Storage
import app.dokinote.office.home.data.ThemeMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: HomeModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = vm.prefs
    val main = remember { Handler(Looper.getMainLooper()) }

    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            Thread {
                val r = FontInstaller.install(context, uris)
                main.post {
                    Toast.makeText(
                        context,
                        "Added ${r.first} font file(s)" + (if (r.second > 0) ", skipped ${r.second}" else "") +
                            ". Used by documents you open next.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }.start()
        }
    }
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
        ) {
            Group("Appearance")
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                Text("Theme", style = MaterialTheme.typography.bodyLarge)
                val options = listOf(ThemeMode.SYSTEM to "System", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    options.forEachIndexed { i, (value, text) ->
                        SegmentedButton(
                            selected = value == prefs.themeMode,
                            onClick = { prefs.themeMode = value },
                            shape = SegmentedButtonDefaults.itemShape(i, options.size),
                        ) { Text(text, maxLines = 1) }
                    }
                }
            }
            SwitchRow(
                "Wallpaper colours", "Use the colours of your wallpaper (Android 12 and later)",
                prefs.wallpaperColors, enabled = Build.VERSION.SDK_INT >= 31,
            ) { prefs.wallpaperColors = it }

            Group("Files")
            SettingRow(
                "All files access",
                if (vm.hasAccess) "Allowed: every document on this phone is listed" else "Not allowed: only recent and opened files",
                if (vm.hasAccess) null else "Allow",
            ) { Storage.requestAllFiles(context) }

            Group("Fonts")
            SettingRow("Add fonts", "Copy .ttf / .otf files so documents that use them look right", null) {
                fontPicker.launch(arrayOf("*/*"))
            }
            SettingRow("Remove added fonts", "Removes the fonts you added; built-in fonts stay", null) {
                val n = FontInstaller.removeAdded(context)
                Toast.makeText(context, if (n == 0) "No added fonts" else "Removed $n font file(s)", Toast.LENGTH_SHORT).show()
            }

            Group("Advanced")
            SettingRow("Developer tools", "Speed tests and engine tools (not needed for everyday use)", null) {
                context.startActivity(Intent(context, MainActivity::class.java))
            }

            Group("About")
            Text(
                "Dokinote Office $version\n${BuildInfoB.LABEL}",
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Group(title: String) {
    HorizontalDivider(Modifier.padding(top = 8.dp))
    SectionTitle(title, Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp))
}

/** A tappable line with a title, a detail and an optional button label. */
@Composable
private fun SettingRow(title: String, detail: String, button: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (button != null) Text(button, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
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
