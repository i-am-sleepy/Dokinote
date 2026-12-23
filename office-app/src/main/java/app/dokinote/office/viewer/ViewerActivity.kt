package app.dokinote.office.viewer

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.dokinote.office.ui.editor.EditorActions
import app.dokinote.office.ui.editor.EditorScreen
import app.dokinote.office.ui.editor.EditorState
import app.dokinote.office.home.data.Stores
import app.dokinote.office.home.ui.OfficeTheme
import app.dokinote.office.ui.kit.EditorPrefs
import androidx.activity.result.contract.ActivityResultContracts
import app.dokinote.office.compat.CompatAnalyzer
import app.dokinote.office.compat.CompatReport
import app.dokinote.office.compat.FontCatalog
import app.dokinote.office.compat.FontInstaller
import java.io.File

/**
 * Viewer v0 (Office track P1, first slice): picks or receives a document, hands it to the engine process, shows it in
 * [DocView]. While opening it shows elapsed time; after 90 s it gives up (a damaged file can block the engine). If the
 * engine process is killed (for example by Android under memory pressure) the document is reopened once.
 */
class ViewerActivity : ComponentActivity(), EngineClient.Listener, EditorActions {
    private lateinit var docView: DocView
    private lateinit var client: EngineClient
    private val main = Handler(Looper.getMainLooper())

    private var openedFile: File? = null
    private var openStartedAt = 0L
    private var opening = false
    private var reopened = false
    private var displayName = ""
    private var report: CompatReport? = null
    private var pendingFile: File? = null
    private val ui = EditorState()
    private lateinit var prefs: EditorPrefs
    private var pendingCut = false
    private var savedFile: File? = null

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importUri(uri) else finish()
    }

    private val fontPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val f = pendingFile
        pendingFile = null
        if (f == null) {
            // nothing waiting
        } else if (uris.isEmpty()) {
            startOpen(f)
        } else {
            showStatus("Adding fonts ...", true)
            Thread {
                val r = FontInstaller.install(this, uris)
                runOnUiThread {
                    showStatus("Added ${r.first} font file(s)" + (if (r.second > 0) ", skipped ${r.second}" else ""), false)
                    // The engine is already running (started early) and reads fonts only at start.
                    if (r.first > 0) client.restartEngine()
                    startOpen(f)
                }
            }.start()
        }
    }

    private val createDoc = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    ) { uri ->
        val f = savedFile
        if (uri == null || f == null) {
            showStatus("Save cancelled", false)
        } else {
            Thread {
                try {
                    contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
                    runOnUiThread { showStatus("Saved a copy (${f.length() / 1024} KB)", false) }
                } catch (e: Exception) {
                    runOnUiThread { showStatus("Could not write the copy: $e", true) }
                }
            }.start()
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!opening) return
            val s = (SystemClock.elapsedRealtime() - openStartedAt) / 1000
            ui.status = "Opening $displayName ... ${s}s"
            if (s >= OPEN_TIMEOUT_S) {
                opening = false
                client.kill()
                showStatus("Opening took longer than ${OPEN_TIMEOUT_S}s and was cancelled.\nThe file may be damaged or too large for this device.", true)
                return
            }
            main.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        docView = DocView(this)
        prefs = EditorPrefs(this)
        val appPrefs = Stores.get(this).prefs
        setContent {
            OfficeTheme(appPrefs) {
                EditorScreen(ui, prefs, appPrefs, docView, this@ViewerActivity, onInset = { docView.bottomInset = it })
            }
        }
        client = EngineClient(applicationContext, this)
        docView.attach(client)
        // Start the engine and read the font list now: both run while the file is picked, copied and checked.
        client.prewarm()
        FontCatalog.warmUp(this)
        val uri = intent?.data
        if (uri != null) importUri(uri) else picker.launch(arrayOf("*/*"))
    }

    override fun onDestroy() {
        opening = false
        main.removeCallbacksAndMessages(null)
        client.close()
        super.onDestroy()
    }

    private val hideStatus = Runnable { ui.status = null }

    private fun showStatus(text: String, sticky: Boolean, holdMs: Long = 2500) {
        ui.status = text
        main.removeCallbacks(hideStatus) // an older message must not hide this one early
        if (!sticky) main.postDelayed(hideStatus, holdMs)
    }

    private fun queryName(uri: Uri): String? =
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }

    @Volatile private var copyMs = 0L
    @Volatile private var compatMs = 0L
    @Volatile private var fontListMs = 0L
    @Volatile private var fontListNote = ""
    @Volatile private var scanNote = ""
    @Volatile private var analysisDone = false
    private var openedInfo: EngineClient.DocInfo? = null
    private var openedTotal = 0.0
    private var openedFromChosen = 0.0
    @Volatile private var importStartedAt = 0L

    private fun importUri(uri: Uri) {
        displayName = queryName(uri) ?: uri.lastPathSegment ?: "document"
        ui.title = displayName
        ui.busy = true
        showStatus("Reading $displayName ...", true)
        importStartedAt = SystemClock.elapsedRealtime()
        analysisDone = false
        openedInfo = null
        copyMs = 0
        compatMs = 0
        fontListMs = 0
        fontListNote = ""
        scanNote = ""
        Thread {
            try {
                val safe = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val dir = File(cacheDir, "open")
                dir.deleteRecursively()
                dir.mkdirs()
                val f = File(dir, safe)
                val tCopy = SystemClock.elapsedRealtime()
                contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it, 256 * 1024) } }
                copyMs = SystemClock.elapsedRealtime() - tCopy
                // Loading starts now; the compatibility check below runs next to it instead of before it.
                runOnUiThread { if (!isFinishing && !isDestroyed) startOpen(f) }
                val tCompat = SystemClock.elapsedRealtime()
                var tFonts = tCompat
                val rep = try {
                    val fonts = FontCatalog.installed(this) // waits for the background scan if it is still running
                    tFonts = SystemClock.elapsedRealtime()
                    CompatAnalyzer.analyze(f, fonts)
                } catch (t: Throwable) {
                    null
                }
                fontListMs = tFonts - tCompat
                scanNote = rep?.timing ?: ""
                fontListNote = FontCatalog.lastScan
                compatMs = SystemClock.elapsedRealtime() - tCompat
                analysisDone = true
                runOnUiThread { if (!isFinishing && !isDestroyed) afterAnalysis(f, rep) }
            } catch (e: Exception) {
                runOnUiThread { showStatus("Could not read the file: $e", true) }
            }
        }.start()
    }

    /**
     * The compatibility check finished (it runs next to the load). Shows the info button, and asks about missing fonts;
     * the document is already loading or loaded with substitute fonts, and adding fonts restarts the engine.
     */
    private fun afterAnalysis(f: File, r: CompatReport?) {
        report = r
        ui.hasReport = r != null
        ui.docFonts = r?.fonts?.map { it.name } ?: emptyList()
        ui.problems = r?.problems()?.size ?: 0
        if (openedInfo != null) showOpenReport() // the document was faster than the check: update the timing text
        val missing = r?.missingFonts() ?: emptyList()
        if (r == null || missing.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Fonts are missing")
            .setMessage(r.fontsMessage())
            .setCancelable(false)
            .setPositiveButton("Add fonts...") { _, _ ->
                pendingFile = f
                fontPicker.launch(arrayOf("*/*"))
            }
            .setNegativeButton("Keep as is", null)
            .show()
    }

    override fun showReport() {
        val r = report ?: return
        AlertDialog.Builder(this).setTitle("What this document needs").setMessage(r.text()).setPositiveButton("Close", null).show()
    }

    private fun startOpen(f: File) {
        openedFile = f
        opening = true
        openedInfo = null
        openStartedAt = SystemClock.elapsedRealtime()
        docView.resetState()
        client.open(f.absolutePath)
        main.post(ticker)
    }

    // ---------------------------------------------------------------- EngineClient.Listener

    override fun onOpened(info: EngineClient.DocInfo) {
        opening = false
        baselineAsked = false
        val total = (SystemClock.elapsedRealtime() - openStartedAt) / 1000.0
        // office-b hook: presentations are shown by the slide viewer (slides/SlideUi), everything else by DocView
        if (!app.dokinote.office.slides.SlideUi.show(this, client, info, openedFile, displayName, status = { ui.status }, onReport = { showReport() })) docView.setDoc(info)
        val isText = info.type == 0
        ui.isText = isText
        ui.opened = true
        ui.busy = false
        ui.title = displayName
        ui.subtitle = when (info.type) {
            0 -> "Text document"
            1 -> "Spreadsheet (view only)"
            2 -> "Presentation, ${info.parts} slides (view only)"
            else -> "Drawing (view only)"
        }
        app.dokinote.office.home.CoverCapture.schedule(docView, intent?.getStringExtra(app.dokinote.office.home.CoverCapture.EXTRA_KEY)) // office-b hook: first page becomes the home-screen preview
        openedInfo = info
        openedTotal = total
        openedFromChosen = if (importStartedAt > 0) (SystemClock.elapsedRealtime() - importStartedAt) / 1000.0 else total
        showOpenReport()
    }

    /** The status text after opening: where the time went. Shown again when the compatibility check finishes later. */
    private fun showOpenReport() {
        val info = openedInfo ?: return
        val probs = report?.problems()?.filter { it.level == app.dokinote.office.compat.Level.UNSUPPORTED }?.size ?: 0
        val compat = if (analysisDone) {
            "compatibility check %d ms (ran next to the load; font list %d ms [%s], document scan %d ms: %s)".format(
                compatMs, fontListMs, fontListNote.ifEmpty { "from memory" }, compatMs - fontListMs, scanNote.ifEmpty { "no detail" },
            )
        } else {
            "compatibility check still running"
        }
        showStatus(
            ("Opened in %.1f s (%.1f s since the file was chosen)\n" +
                "copy %d ms, %s\n" +
                "%s\nLibreOffice load %.0f ms (%s)%s%s").format(
                openedTotal, openedFromChosen, copyMs, compat,
                info.timing, info.loadMs, info.loadSplit, if (info.repaired) ", damaged zip repaired" else "",
                if (probs > 0) "\n$probs feature(s) not supported - tap i for details" else "",
            ),
            false,
            20000,
        )
    }

    override fun onOpenFailed(message: String) {
        opening = false
        ui.busy = false
        showStatus("Could not open: $message", true)
    }

    private var baselineAsked = false

    override fun toggleEdit() {
        val on = !docView.editMode
        if (on && !baselineAsked && displayName.endsWith(".docx", ignoreCase = true)) {
            // Before the first edit the engine exports the document as loaded, so Save can merge only what changed
            // into the original file. Editing starts when it answers (onBaseline).
            baselineAsked = true
            ui.preparing = true
            showStatus("Preparing to edit ...", true)
            client.baseline()
            return
        }
        applyEditMode(on)
    }

    override fun onBaseline(ok: Boolean, ms: Double, error: String?) {
        ui.preparing = false
        applyEditMode(true)
        if (ok) showStatus("Editing is on (preparing took %.1f s). Tap the text to place the cursor.".format(ms / 1000), false)
        if (!ok) showStatus("Editing is on, but this file cannot be saved non-destructively (${error ?: "unknown"}). Saving will use LibreOffice's own export.", true)
    }

    private fun applyEditMode(on: Boolean) {
        docView.setEditMode(on)
        ui.editing = on
        ui.preparing = false
        ui.subtitle = if (on) "Editing" else "Text document"
        if (on) showStatus("Edit mode: tap the text to place the cursor, long-press to select a word.", false)
    }

    /** Writes the (edited) document with the engine, then lets the user choose where to keep the copy. The original file is never overwritten. */
    @Volatile private var saving = false
    private var saveStartedAt = 0L
    private val saveTicker = object : Runnable {
        override fun run() {
            if (!saving) return
            showStatus("Saving ... %.0f s".format((SystemClock.elapsedRealtime() - saveStartedAt) / 1000.0), true)
            main.postDelayed(this, 500)
        }
    }

    override fun save() = saveCopy()

    private fun saveCopy() {
        val base = displayName.substringBeforeLast('.', displayName).replace(Regex("[^A-Za-z0-9._-]"), "_")
        val f = File(cacheDir, "saved/${base}_edited.docx")
        f.parentFile?.mkdirs()
        savedFile = f
        saving = true
        ui.saving = true
        saveStartedAt = SystemClock.elapsedRealtime()
        main.post(saveTicker)
        client.save(f.absolutePath, "docx")
    }

    override fun onSaveDecision(note: String, ms: Double) {
        saving = false
        ui.saving = false
        main.removeCallbacks(saveTicker)
        dismissStatus()
        val f = savedFile ?: return
        AlertDialog.Builder(this)
            .setTitle("Can't keep your original file")
            .setMessage(
                "This edit can't be saved into your original file without losing something (reason: $note).\n\n" +
                    "Saving through LibreOffice's export keeps the text and the formatting it understands, but may drop what this app does not edit (for example WPS-specific data).",
            )
            .setCancelable(false)
            .setPositiveButton("Save with LibreOffice") { _, _ ->
                saving = true
                ui.saving = true
                saveStartedAt = SystemClock.elapsedRealtime()
                main.post(saveTicker)
                client.saveChoice(f.absolutePath, true, note)
            }
            .setNegativeButton("Don't save") { _, _ ->
                client.saveChoice(f.absolutePath, false, note)
                showStatus("Not saved. Your edits are still open.", false, 4000)
            }
            .show()
    }

    override fun onSaved(ok: Boolean, ms: Double, bytes: Long, error: String?, merged: Boolean, mergeNote: String?) {
        saving = false
        ui.saving = false
        main.removeCallbacks(saveTicker)
        if (!ok) {
            if (error == "cancelled") return
            showStatus("Save failed: ${error ?: "unknown error"}", true)
            return
        }
        val how = if (merged) "Your original file's data is preserved; only edited paragraphs changed."
        else "Saved with LibreOffice's export (${mergeNote ?: "no reason given"}): data this app does not edit may be dropped."
        showStatus("Wrote %d KB in %.0f ms (%s). %s Choose where to keep the copy.".format(bytes / 1024, ms, mergeNote ?: "no detail", how), !merged)
        val base = displayName.substringBeforeLast('.', displayName).replace(Regex("[^A-Za-z0-9._-]"), "_")
        createDoc.launch("${base}_edited.docx")
    }

    private var diagActive = false
    private val diagLog = ArrayList<String>()

    override fun onCallback(signal: Int, payload: String) {
        if (diagActive && signal !in setOf(0, 1, 2, 3, 4, 5, 8, 13)) diagLog.add("$signal: " + payload.take(90).replace('\n', ' '))
        if (signal == 8) onState(payload) else docView.onCallback(signal, payload)
    }

    /** Diagnostic for the list editor decision: does the engine send dialog descriptions (LibreOffice's own dialogs)? */
    override fun probeDialogs() {
        if (!ui.editing) {
            showStatus("Start editing first (Edit), then try again.", false, 4000)
            return
        }
        diagLog.clear()
        diagActive = true
        client.diag(true)
        docView.uno(".uno:OutlineBullet")
        showStatus("Asking LibreOffice for its Bullets and Numbering dialog ...", true)
        main.postDelayed({
            diagActive = false
            client.diag(false)
            showStatus(
                "Dialog probe (.uno:OutlineBullet): " + (if (diagLog.isEmpty()) "no callbacks at all" else "${diagLog.size} callback(s)") +
                    diagLog.take(8).joinToString("") { "\n$it" },
                true,
            )
        }, 5000)
    }

    /** STATE_CHANGED from the engine: ".uno:Bold=true", ".uno:FontHeight=12" ... drives the ribbon buttons' selected look. */
    private fun onState(p: String) {
        val i = p.indexOf('=')
        if (i < 0) return
        val cmd = p.substring(0, i).removePrefix(".uno:").removePrefix("uno:")
        val v = p.substring(i + 1)
        val on = v == "true"
        if (v == "true" || v == "false") ui.flags[cmd] = on
        when (cmd) {
            "Bold" -> ui.bold = on
            "Italic" -> ui.italic = on
            "Underline" -> ui.underline = on
            "Strikeout" -> ui.strike = on
            "SuperScript" -> ui.superscript = on
            "SubScript" -> ui.subscript = on
            "LeftPara" -> if (on) ui.align = 0
            "CenterPara" -> if (on) ui.align = 1
            "RightPara" -> if (on) ui.align = 2
            "JustifyPara" -> if (on) ui.align = 3
            "CharFontName" -> ui.fontName = v
            "FontHeight" -> Regex("[0-9]+(\\.[0-9]+)?").find(v)?.value?.toFloatOrNull()?.let { ui.fontSize = it }
        }
    }

    // ---------------------------------------------------------------- EditorActions (the Compose screen calls these)

    override fun back() { finish() }

    override fun uno(cmd: String, args: String) { docView.uno(cmd, args) }

    override fun fontFamilies(): List<Pair<String, String>> = app.dokinote.office.compat.FontCatalog.families().map { it.name to it.path }

    override fun dismissStatus() {
        main.removeCallbacks(hideStatus)
        ui.status = null
    }

    override fun copy(cut: Boolean) {
        pendingCut = cut
        client.copyText()
    }

    override fun onCopied(text: String) {
        if (text.isEmpty()) {
            showStatus("Select some text first", false)
            return
        }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Dokinote", text))
        if (pendingCut) docView.uno(".uno:Cut")
        showStatus(if (pendingCut) "Cut" else "Copied", false)
    }

    override fun paste() {
        val clip = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isEmpty()) showStatus("The clipboard has no text", false) else client.pasteText(text)
    }

    override fun onTile(id: Int, slot: Int, ok: Boolean, ms: Double) {
        if (app.dokinote.office.slides.SlideUi.onTile(this, id, ok)) return // office-b hook: a slide picture
        docView.onTile(id, slot, ok, ms)
    }

    override fun onEngineDied() {
        val f = openedFile ?: return
        if (reopened) {
            opening = false
            showStatus("The engine process stopped again (probably low memory). Close other apps and reopen the file.", true)
            return
        }
        reopened = true
        showStatus("The engine process was stopped (probably low memory), reopening ...", false)
        client.unbindForRestart()
        startOpen(f)
    }

    companion object {

        const val OPEN_TIMEOUT_S = 90L
    }
}
