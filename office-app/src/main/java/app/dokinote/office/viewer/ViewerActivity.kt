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
import android.widget.FrameLayout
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
                    startOpen(f)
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
        lp.setMargins(0, 0, 24, 90)
        root.addView(infoButton, lp)
        setContentView(root)
        client = EngineClient(applicationContext, this)
        docView.attach(client)
        val uri = intent?.data
        if (uri != null) importUri(uri) else picker.launch(arrayOf("*/*"))
    }

    override fun onDestroy() {
        opening = false
        main.removeCallbacksAndMessages(null)
        client.close()
        super.onDestroy()
    }

    private fun showStatus(text: String, sticky: Boolean) {
        status.text = text
        status.visibility = TextView.VISIBLE
        if (!sticky) main.postDelayed({ status.visibility = TextView.GONE }, 2500)
    }

    private fun queryName(uri: Uri): String? =
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }

    private fun importUri(uri: Uri) {
        displayName = queryName(uri) ?: uri.lastPathSegment ?: "document"
        status.text = "Reading $displayName ..."
        status.visibility = TextView.VISIBLE
        Thread {
            try {
                val safe = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val dir = File(cacheDir, "open")
                dir.deleteRecursively()
                dir.mkdirs()
                val f = File(dir, safe)
                contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
                val rep = try {
                    CompatAnalyzer.analyze(f, FontCatalog.installed(this))
                } catch (t: Throwable) {
                    null
                }
                runOnUiThread { afterImport(f, rep) }
            } catch (e: Exception) {
                runOnUiThread { showStatus("Could not read the file: $e", true) }
            }
        }.start()
    }

    /** Looks at what the document needs before the engine starts; asks for missing fonts, then opens. */
    private fun afterImport(f: File, r: CompatReport?) {
        report = r
        infoButton.visibility = if (r != null) TextView.VISIBLE else TextView.GONE
        val missing = r?.missingFonts() ?: emptyList()
        if (r == null || missing.isEmpty()) {
            startOpen(f)
            return
        }
        status.text = "Checking fonts ..."
        AlertDialog.Builder(this)
            .setTitle("Fonts are missing")
            .setMessage(r.fontsMessage())
            .setCancelable(false)
            .setPositiveButton("Add fonts...") { _, _ ->
                pendingFile = f
                fontPicker.launch(arrayOf("*/*"))
            }
            .setNegativeButton("Open anyway") { _, _ -> startOpen(f) }
            .show()
    }

    private fun showReport() {
        val r = report ?: return
        AlertDialog.Builder(this).setTitle("What this document needs").setMessage(r.text()).setPositiveButton("Close", null).show()
    }

    private fun startOpen(f: File) {
        openedFile = f
        opening = true
        openStartedAt = SystemClock.elapsedRealtime()
        docView.resetState()
        client.open(f.absolutePath)
        main.post(ticker)
    }

    // ---------------------------------------------------------------- EngineClient.Listener

    override fun onOpened(info: EngineClient.DocInfo) {
        opening = false
        val total = (SystemClock.elapsedRealtime() - openStartedAt) / 1000.0
        docView.setDoc(info)
        val probs = report?.problems()?.filter { it.level == app.dokinote.office.compat.Level.UNSUPPORTED }?.size ?: 0
        showStatus(
            "Opened in %.1f s (engine load %.0f ms)%s%s".format(
                total, info.loadMs, if (info.repaired) ", damaged zip repaired" else "",
                if (probs > 0) "\n$probs feature(s) not supported - tap i for details" else "",
            ),
            false,
        )
    }

    override fun onOpenFailed(message: String) {
        opening = false
        showStatus("Could not open: $message", true)
    }

    override fun onTile(id: Int, slot: Int, ok: Boolean, ms: Double) = docView.onTile(id, slot, ok, ms)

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
