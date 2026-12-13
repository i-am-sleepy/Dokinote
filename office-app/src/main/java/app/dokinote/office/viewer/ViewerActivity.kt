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
import androidx.activity.ComponentActivity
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
class ViewerActivity : ComponentActivity(), EngineClient.Listener {
    private lateinit var docView: DocView
    private lateinit var status: TextView
    private lateinit var client: EngineClient
    private val main = Handler(Looper.getMainLooper())

    private var openedFile: File? = null
    private var openStartedAt = 0L
    private var opening = false
    private var reopened = false
    private var displayName = ""
    private var report: CompatReport? = null
    private var pendingFile: File? = null
    private lateinit var infoButton: TextView
    private lateinit var toolbar: LinearLayout
    private lateinit var toolbarBox: LinearLayout
    private lateinit var formatRowView: LinearLayout
    private lateinit var paraRowView: LinearLayout
    private var isTextDoc = false
    private lateinit var editBtn: TextView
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
            status.text = "Adding fonts ..."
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
            status.text = "Opening $displayName ... ${s}s"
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
        docView = DocView(this)
        status = TextView(this)
        status.setTextColor(0xFFFFFFFF.toInt())
        status.setBackgroundColor(0xAA000000.toInt())
        status.textSize = 14f
        status.setPadding(24, 20, 24, 20)
        status.setOnClickListener { status.visibility = TextView.GONE }
        val root = FrameLayout(this)
        root.addView(docView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        root.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        infoButton = TextView(this)
        infoButton.text = "i"
        infoButton.setTextColor(0xFFFFFFFF.toInt())
        infoButton.setBackgroundColor(0x88000000.toInt())
        infoButton.textSize = 18f
        infoButton.gravity = Gravity.CENTER
        infoButton.visibility = TextView.GONE
        infoButton.setOnClickListener { showReport() }
        val lp = FrameLayout.LayoutParams(96, 96, Gravity.BOTTOM or Gravity.END)
        lp.setMargins(0, 0, 24, 280)
        root.addView(infoButton, lp)
        toolbar = LinearLayout(this)
        toolbar.orientation = LinearLayout.HORIZONTAL
        toolbar.setBackgroundColor(0xEE202124.toInt())
        toolbar.visibility = View.GONE
        val formatRow = LinearLayout(this)
        formatRow.orientation = LinearLayout.HORIZONTAL
        fun bar(label: String, target: LinearLayout = toolbar, onClick: () -> Unit): TextView {
            val t = TextView(this)
            t.text = label
            t.setTextColor(0xFFFFFFFF.toInt())
            t.textSize = 14f
            t.gravity = Gravity.CENTER
            t.setPadding(10, 26, 10, 26)
            t.setOnClickListener { onClick() }
            target.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            return t
        }
        editBtn = bar("Edit") { toggleEdit() }
        bar("B") { docView.uno(".uno:Bold") }
        bar("I") { docView.uno(".uno:Italic") }
        bar("U") { docView.uno(".uno:Underline") }
        bar("Undo") { docView.uno(".uno:Undo") }
        bar("Redo") { docView.uno(".uno:Redo") }
        bar("Save") { saveCopy() }
        bar("Aa") { toggleRow(formatRowView) }
        bar("¶") { toggleRow(paraRowView) }
        // second row: text formatting. LibreOffice does the formatting; DocxMerge carries it into the original file.
        bar("A-", formatRow) { docView.uno(".uno:Shrink") }
        bar("A+", formatRow) { docView.uno(".uno:Grow") }
        bar("Color", formatRow) { pickColor("Text color", TEXT_COLORS) { rgb -> docView.uno(".uno:Color", colorArg("Color", rgb)) } }
        bar("Mark", formatRow) { pickColor("Highlight", HIGHLIGHT_COLORS) { rgb -> docView.uno(".uno:BackColor", colorArg("BackColor", rgb)) } }
        // third row: paragraph formatting (hidden until the paragraph button is tapped)
        val paraRow = LinearLayout(this)
        paraRow.orientation = LinearLayout.HORIZONTAL
        bar("Left", paraRow) { docView.uno(".uno:LeftPara") }
        bar("Center", paraRow) { docView.uno(".uno:CenterPara") }
        bar("Right", paraRow) { docView.uno(".uno:RightPara") }
        bar("Full", paraRow) { docView.uno(".uno:JustifyPara") }
        bar("Ind+", paraRow) { docView.uno(".uno:IncrementIndent") }
        bar("Ind-", paraRow) { docView.uno(".uno:DecrementIndent") }
        bar("Line", paraRow) {
            AlertDialog.Builder(this).setTitle("Line spacing")
                .setItems(arrayOf("1.0", "1.5", "2.0")) { _, which -> docView.uno(arrayOf(".uno:SpacePara1", ".uno:SpacePara15", ".uno:SpacePara2")[which]) }
                .setNegativeButton("Cancel", null).show()
        }
        paraRow.visibility = View.GONE
        formatRowView = formatRow
        paraRowView = paraRow
        toolbarBox = LinearLayout(this)
        toolbarBox.orientation = LinearLayout.VERTICAL
        toolbarBox.setBackgroundColor(0xEE202124.toInt())
        toolbarBox.visibility = View.GONE
        toolbarBox.addView(paraRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        toolbarBox.addView(formatRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        toolbarBox.addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        toolbar.visibility = View.VISIBLE
        root.addView(toolbarBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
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

    private fun toggleRow(row: LinearLayout) {
        row.visibility = if (row.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        updateInset()
    }

    /** Keeps the end of the page and the caret clear of the toolbar rows that are showing. */
    private fun updateInset() {
        val rows = 1 + (if (formatRowView.visibility == View.VISIBLE) 1 else 0) + (if (paraRowView.visibility == View.VISIBLE) 1 else 0)
        docView.bottomInset = if (isTextDoc) 50f + rows * 110f else 20f
    }

    /** JSON argument for a UNO command that takes one colour (RGB as a long; -1 = automatic / none). */
    private fun colorArg(param: String, rgb: Int) = "{\"$param\":{\"type\":\"long\",\"value\":\"$rgb\"}}"

    /** A grid of colour swatches; calls [onPick] with 0xRRGGBB, or -1 for the "automatic / none" entry. */
    private fun pickColor(title: String, entries: List<Pair<String, Int>>, onPick: (Int) -> Unit) {
        val dlg = AlertDialog.Builder(this).setTitle(title).setNegativeButton("Cancel", null).create()
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(24, 16, 24, 8)
        var row: LinearLayout? = null
        for ((i, e) in entries.withIndex()) {
            if (i % 4 == 0) { row = LinearLayout(this); row.orientation = LinearLayout.HORIZONTAL; col.addView(row) }
            val t = TextView(this)
            t.contentDescription = e.first
            t.gravity = Gravity.CENTER
            t.textSize = 13f
            t.setTextColor(0xFF000000.toInt())
            if (e.second == -1) { t.text = e.first; t.setBackgroundColor(0xFFDDDDDD.toInt()) } else t.setBackgroundColor(0xFF000000.toInt() or e.second)
            val lp = LinearLayout.LayoutParams(0, 120, 1f)
            lp.setMargins(6, 6, 6, 6)
            t.setOnClickListener { dlg.dismiss(); onPick(e.second) }
            row!!.addView(t, lp)
        }
        dlg.setView(col)
        dlg.show()
    }

    private val hideStatus = Runnable { status.visibility = TextView.GONE }

    private fun showStatus(text: String, sticky: Boolean, holdMs: Long = 2500) {
        status.text = text
        status.visibility = TextView.VISIBLE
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
        status.text = "Reading $displayName ..."
        status.visibility = TextView.VISIBLE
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
        infoButton.visibility = if (r != null) TextView.VISIBLE else TextView.GONE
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

    private fun showReport() {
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
        if (!app.dokinote.office.slides.SlideUi.show(this, client, info, openedFile, displayName, status, onReport = { showReport() })) docView.setDoc(info)
        val isText = info.type == 0
        isTextDoc = isText
        toolbarBox.visibility = if (isText) View.VISIBLE else View.GONE
        updateInset()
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
        showStatus("Could not open: $message", true)
    }

    private var baselineAsked = false

    private fun toggleEdit() {
        val on = !docView.editMode
        if (on && !baselineAsked && displayName.endsWith(".docx", ignoreCase = true)) {
            // Before the first edit the engine exports the document as loaded, so Save can merge only what changed
            // into the original file. Editing starts when it answers (onBaseline).
            baselineAsked = true
            showStatus("Preparing to edit ...", true)
            client.baseline()
            return
        }
        applyEditMode(on)
    }

    override fun onBaseline(ok: Boolean, ms: Double, error: String?) {
        applyEditMode(true)
        if (ok) showStatus("Editing is on (preparing took %.1f s). Tap the text to place the cursor.".format(ms / 1000), false)
        if (!ok) showStatus("Editing is on, but this file cannot be saved non-destructively (${error ?: "unknown"}). Saving will use LibreOffice's own export.", true)
    }

    private fun applyEditMode(on: Boolean) {
        docView.setEditMode(on)
        editBtn.text = if (on) "Done" else "Edit"
        editBtn.setBackgroundColor(if (on) 0xFF3367D6.toInt() else 0)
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

    private fun saveCopy() {
        val base = displayName.substringBeforeLast('.', displayName).replace(Regex("[^A-Za-z0-9._-]"), "_")
        val f = File(cacheDir, "saved/${base}_edited.docx")
        f.parentFile?.mkdirs()
        savedFile = f
        saving = true
        saveStartedAt = SystemClock.elapsedRealtime()
        main.post(saveTicker)
        client.save(f.absolutePath, "docx")
    }

    override fun onSaved(ok: Boolean, ms: Double, bytes: Long, error: String?, merged: Boolean, mergeNote: String?) {
        saving = false
        main.removeCallbacks(saveTicker)
        if (!ok) {
            showStatus("Save failed: ${error ?: "unknown error"}", true)
            return
        }
        val how = if (merged) "Your original file's data is preserved; only edited paragraphs changed."
        else "Saved with LibreOffice's export (${mergeNote ?: "no reason given"}): data this app does not edit may be dropped."
        showStatus("Wrote %d KB in %.0f ms (%s). %s Choose where to keep the copy.".format(bytes / 1024, ms, mergeNote ?: "no detail", how), !merged)
        val base = displayName.substringBeforeLast('.', displayName).replace(Regex("[^A-Za-z0-9._-]"), "_")
        createDoc.launch("${base}_edited.docx")
    }

    override fun onCallback(signal: Int, payload: String) = docView.onCallback(signal, payload)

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
        private val TEXT_COLORS = listOf(
            "Automatic" to -1, "Black" to 0x000000, "Dark red" to 0xC00000, "Red" to 0xFF0000, "Orange" to 0xFFC000, "Green" to 0x00B050,
            "Light blue" to 0x00B0F0, "Blue" to 0x0070C0, "Dark blue" to 0x002060, "Purple" to 0x7030A0, "Gray" to 0x7F7F7F, "White" to 0xFFFFFF,
        )

        /** The fifteen colours of Word's highlight palette, plus "none". */
        private val HIGHLIGHT_COLORS = listOf(
            "No highlight" to -1, "Yellow" to 0xFFFF00, "Bright green" to 0x00FF00, "Turquoise" to 0x00FFFF, "Pink" to 0xFF00FF, "Blue" to 0x0000FF,
            "Red" to 0xFF0000, "Dark blue" to 0x000080, "Teal" to 0x008080, "Green" to 0x008000, "Violet" to 0x800080, "Dark red" to 0x800000,
            "Dark yellow" to 0x808000, "Dark gray" to 0x808080, "Light gray" to 0xC0C0C0, "Black" to 0x000000,
        )

        const val OPEN_TIMEOUT_S = 90L
    }
}
