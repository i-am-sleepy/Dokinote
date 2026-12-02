package app.dokinote.office

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dokinote.office.compat.FontCatalog
import app.dokinote.office.compat.FontInstaller
import app.dokinote.office.viewer.ViewerActivity
import java.io.File

/**
 * Office track, P0 spike UI: import sample documents, run the LibreOfficeKit benchmark in the :lok process, show and
 * export a text report. See docs/tracks/OFFICE.md and status/office.md.
 */
class MainActivity : ComponentActivity() {
    private lateinit var controller: SpikeController

    private val logText = mutableStateOf("")
    private val busy = mutableStateOf(false)
    private val live = mutableStateOf("")
    private val inCount = mutableStateOf(0)
    private val report = mutableStateOf("")
    private val pngs = mutableStateOf<List<File>>(emptyList())

    private fun appendLog(s: String) {
        val lines = (logText.value + s + "\n").lines()
        logText.value = lines.takeLast(40).joinToString("\n")
    }

    private fun refreshReport() {
        val text = ReportBuilder.build(this, controller.outDir, controller.inDir)
        report.value = text
        try {
            controller.root.mkdirs()
            File(controller.root, "report.txt").writeText(text)
        } catch (e: Exception) {
            appendLog("could not write report.txt: $e")
        }
        val dir = File(controller.outDir, "png")
        pngs.value = dir.listFiles()?.filter { it.extension == "png" }?.sortedBy { it.name } ?: emptyList()
    }

    private fun importFolder(uri: Uri) {
        busy.value = true
        appendLog("importing documents...")
        Thread {
            val n = try {
                controller.importTree(uri) { }
            } catch (e: Exception) {
                runOnUiThread { appendLog("import failed: $e") }
                0
            }
            runOnUiThread {
                inCount.value = n
                busy.value = false
                appendLog("input folder now holds $n documents")
            }
        }.start()
    }

    private fun copyReport() {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("dokinote-spike-report", report.value))
        appendLog("report copied to clipboard (${report.value.length} chars)")
    }

    private fun shareReport() {
        val i = Intent(Intent.ACTION_SEND)
        i.type = "text/plain"
        i.putExtra(Intent.EXTRA_TEXT, report.value)
        startActivity(Intent.createChooser(i, "Share spike report"))
    }

    private fun fontDir(): File = File(applicationInfo.dataDir, "user/fonts")

    /** Copies font files the user picks into the engine's user font folder (LibreOffice scans it at start). */
    private fun addFonts(uris: List<Uri>) {
        busy.value = true
        Thread {
            var n = 0
            var failed = 0
            try {
                val dir = fontDir()
                dir.mkdirs()
                for (u in uris) {
                    val name = try {
                        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                            if (it.moveToFirst()) it.getString(0) else null
                        }
                    } catch (e: Exception) {
                        null
                    } ?: continue
                    val lower = name.lowercase()
                    if (!(lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".ttc"))) {
                        failed++
                        continue
                    }
                    val safe = "added_" + name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    contentResolver.openInputStream(u)?.use { input -> File(dir, safe).outputStream().use { input.copyTo(it) } }
                    n++
                }
            } catch (e: Exception) {
                runOnUiThread { appendLog("adding fonts failed: $e") }
            }
            runOnUiThread {
                busy.value = false
                appendLog("added $n font file(s)" + (if (failed > 0) ", skipped $failed that are not .ttf/.otf/.ttc" else "") + ". They apply the next time a document is opened.")
            }
        }.start()
    }

    private fun removeAddedFonts() {
        val files = FontInstaller.dir(this).listFiles()?.filter { it.name.startsWith("added_") }?.sortedBy { it.name } ?: emptyList()
        if (files.isEmpty()) {
            appendLog("no added fonts")
            return
        }
        val names = files.map { it.name.removePrefix("added_") }.toTypedArray()
        val checked = BooleanArray(files.size)
        android.app.AlertDialog.Builder(this)
            .setTitle("Remove which added fonts?")
            .setMultiChoiceItems(names, checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("Remove") { _, _ ->
                var n = 0
                for (i in files.indices) if (checked[i] && files[i].delete()) n++
                FontCatalog.invalidate()
                appendLog("removed $n font file(s)")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        controller = SpikeController(
            app = applicationContext,
            onLog = { appendLog(it) },
            onBusy = { busy.value = it },
            onFinished = { refreshReport() },
            onLive = { live.value = it },
        )
        inCount.value = controller.inputCount()
        refreshReport()
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    var sal by remember { mutableStateOf(false) }
                    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                        if (uri != null) importFolder(uri)
                    }
                    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                        if (uris.isNotEmpty()) addFonts(uris)
                    }
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Dokinote Office", style = MaterialTheme.typography.titleLarge)
                        Button(onClick = { startActivity(Intent(this@MainActivity, ViewerActivity::class.java)) }) {
                            Text("Open a document (viewer v0)")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { fontPicker.launch(arrayOf("*/*")) }, enabled = !busy.value) { Text("Add fonts (.ttf/.otf)") }
                            OutlinedButton(onClick = { removeAddedFonts() }, enabled = !busy.value) { Text("Remove added fonts") }
                        }
                        Text("Engine spike tools", style = MaterialTheme.typography.titleMedium)
                        Text("Documents imported: ${inCount.value}${if (busy.value) "   (busy...)" else ""}")
                        Button(onClick = { picker.launch(null) }, enabled = !busy.value) { Text("1. Pick the sample folder") }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Switch(checked = sal, onCheckedChange = { sal = it })
                            Text("Viewer-like LOK logging (SAL_LOG=+WARN+INFO), read when you press Run")
                        }
                        Button(
                            onClick = { controller.startBench(sal) },
                            enabled = !busy.value && inCount.value > 0,
                        ) { Text("2. Run benchmark") }
                        Button(
                            onClick = { controller.startCold(3, sal) },
                            enabled = !busy.value && inCount.value > 0,
                        ) { Text("3. Cold-start test (3 runs)") }
                        Button(
                            onClick = { controller.startTyping(sal) },
                            enabled = !busy.value && inCount.value > 0,
                        ) { Text("4. Typing test only (about 1 min)") }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { refreshReport() }) { Text("Refresh report") }
                            OutlinedButton(onClick = { copyReport() }) { Text("Copy") }
                            OutlinedButton(onClick = { shareReport() }) { Text("Share") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { controller.resetResults(); refreshReport() },
                                enabled = !busy.value,
                            ) { Text("Clear results") }
                            OutlinedButton(
                                onClick = { controller.clearInputs(); inCount.value = 0 },
                                enabled = !busy.value,
                            ) { Text("Clear documents") }
                        }
                        if (live.value.isNotEmpty()) Text(live.value, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        Text(logText.value, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        if (pngs.value.isNotEmpty()) {
                            Text("Rendered first screens (check fidelity by eye):")
                            LazyRow(Modifier.height(260.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(pngs.value) { f ->
                                    val bmp = remember(f.path) {
                                        val o = BitmapFactory.Options()
                                        o.inSampleSize = 2
                                        BitmapFactory.decodeFile(f.path, o)
                                    }
                                    Column {
                                        if (bmp != null) {
                                            Image(bitmap = bmp.asImageBitmap(), contentDescription = f.name, modifier = Modifier.height(240.dp))
                                        }
                                        Text(f.name, fontSize = 9.sp)
                                    }
                                }
                            }
                        }
                        SelectionContainer {
                            Text(report.value, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                        }
                    }
                }
            }
        }
    }
}
