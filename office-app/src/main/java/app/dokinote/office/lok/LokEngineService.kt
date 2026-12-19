package app.dokinote.office.lok

import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SharedMemory
import org.libreoffice.kit.Document
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/**
 * Viewer engine in the `:lok` process. One worker thread makes every LibreOfficeKit call. Tiles are painted straight
 * into shared memory slots owned by the UI process (no copy through Binder); a reply only says which slot is ready.
 */
class LokEngineService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { m -> onMsg(m); true })

    private var doc: Document? = null
    private var loadedPath: String? = null // the file the user opened (never modified)
    private var baseline: File? = null // LibreOffice export of the unedited document, for DocxMerge
    private var slots: Array<ByteBuffer>? = null
    private var big: ByteBuffer? = null
    private var currentPart = -1
    @Volatile private var uiReply: Messenger? = null
    @Volatile private var forwardAll = false // diagnostic: forward every callback (EngProto.DIAG)
    private val forwarded = setOf(0, 1, 2, 3, 4, 5, 8, 13, 16) // 8 = state changes (bold, alignment ...)
    private val docCb = Document.MessageCallback { signal, payload ->
        if (signal in forwarded || forwardAll) {
            val b = Bundle()
            b.putInt("signal", signal)
            b.putString("payload", payload ?: "")
            send(uiReply, EngProto.CB, b)
        }
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun onMsg(m: Message) {
        when (m.what) {
            EngProto.OPEN -> {
                val d = Bundle(m.data)
                val reply = m.replyTo
                uiReply = reply
                worker.execute { open(d, reply) }
            }
            EngProto.PREWARM -> worker.execute {
                // Errors are not reported here: open() calls ensure() again and reports them with the document.
                try { LokInit.ensure(this) } catch (t: Throwable) { /* reported by open() */ }
            }
            EngProto.TEXT -> {
                val t = m.data.getString("text") ?: ""
                worker.execute { typeText(t) }
            }
            EngProto.KEY -> {
                val code = m.data.getInt("key")
                val mod = m.data.getInt("mod")
                worker.execute { specialKey(code, mod) }
            }
            EngProto.DIAG -> forwardAll = Bundle(m.data).getBoolean("on")
            EngProto.SAVECHOICE -> {
                val d = Bundle(m.data)
                val reply = m.replyTo
                worker.execute { saveChoice(d, reply) }
            }
            EngProto.COPYTEXT -> {
                val reply = m.replyTo
                worker.execute {
                    val b = Bundle()
                    b.putString("text", try { doc?.getTextSelection("text/plain;charset=utf-8") ?: "" } catch (t: Throwable) { "" })
                    send(reply, EngProto.COPIED, b)
                }
            }
            EngProto.PASTE -> {
                val d = Bundle(m.data)
                worker.execute { try { doc?.paste("text/plain;charset=utf-8", d.getString("text") ?: "") } catch (t: Throwable) { /* ignore */ } }
            }
            EngProto.SELHANDLE -> {
                val d = Bundle(m.data)
                worker.execute {
                    try { doc?.setTextSelection(d.getInt("type"), d.getInt("x"), d.getInt("y")) } catch (t: Throwable) { /* ignore */ }
                }
            }
            EngProto.MOUSE -> {
                val d = Bundle(m.data)
                worker.execute { mouse(d) }
            }
            EngProto.UNO -> {
                val cmd = m.data.getString("cmd") ?: ""
                val args = m.data.getString("args") ?: ""
                worker.execute { try { doc?.postUnoCommand(cmd, args, true) } catch (t: Throwable) { /* ignore */ } }
            }
            EngProto.ZOOM -> {
                val tw = m.data.getInt("tw")
                worker.execute { try { doc?.setClientZoom(256, 256, tw, tw) } catch (t: Throwable) { /* ignore */ } }
            }
            EngProto.SAVE -> {
                val d = Bundle(m.data)
                val reply = m.replyTo
                worker.execute { save(d, reply) }
            }
            EngProto.BASELINE -> {
                val reply = m.replyTo
                worker.execute { exportBaseline(reply) }
            }
            EngProto.RENDER -> {
                val d = Bundle(m.data)
                val reply = m.replyTo
                worker.execute { render(d, reply) }
            }
            EngProto.CLOSE -> worker.execute { closeDoc() }
            in 40..69 -> { // office-b hook: slide-show messages (lok/EngineB.kt)
                val what = m.what
                val d = Bundle(m.data)
                val reply = m.replyTo
                worker.execute { EngineB.handle(what, d, doc, big) { w, b -> send(reply, w, b) } }
            }
            LokProtocol.MSG_KILL -> main.postDelayed({ Process.killProcess(Process.myPid()) }, 100)
        }
    }

    @Suppress("DEPRECATION")
    private fun shmFrom(b: Bundle, key: String): SharedMemory? =
        if (Build.VERSION.SDK_INT >= 33) b.getParcelable(key, SharedMemory::class.java) else b.getParcelable(key)

    private fun send(to: Messenger?, what: Int, b: Bundle) {
        if (to == null) return
        try {
            val m = Message.obtain(null, what)
            m.data = b
            to.send(m)
        } catch (e: Exception) {
            // UI gone
        }
    }

    private fun closeDoc() {
        try {
            doc?.destroy()
        } catch (t: Throwable) {
            // ignore
        }
        doc = null
        currentPart = -1
        baseline?.delete()
        baseline = null
    }

    private fun open(d: Bundle, reply: Messenger?) {
        val out = Bundle()
        try {
            closeDoc()
            val path = d.getString("path") ?: throw IllegalArgumentException("no path")
            loadedPath = path
            val shmA = shmFrom(d, "shm") ?: throw IllegalArgumentException("no tile memory")
            val shmB = shmFrom(d, "big") ?: throw IllegalArgumentException("no slide memory")
            val slotBytes = d.getInt("slotBytes")
            val nSlots = d.getInt("slots")
            val mapA = shmA.mapReadWrite()
            slots = Array(nSlots) { i ->
                val dup = mapA.duplicate()
                dup.position(i * slotBytes)
                dup.limit((i + 1) * slotBytes)
                dup.slice()
            }
            big = shmB.mapReadWrite()
            val tA = System.nanoTime()
            val off = LokInit.ensure(this)
            val tB = System.nanoTime()
            val pf = ZipPreflight.prepare(File(path), File(cacheDir, "repaired"))
            val tC = System.nanoTime()
            val fx = DocxFixups.prepare(pf.file, File(cacheDir, "repaired"))
            val t0 = System.nanoTime()
            val pre = "engine start %.0f ms (open waited %.0f ms), zip check %.0f ms, fixups %.0f ms%s%s".format(
                LokInit.lastInitMs, (tB - tA) / 1e6, (tC - tB) / 1e6, (t0 - tC) / 1e6,
                if (fx.detail.isNotEmpty()) " [${fx.detail}]" else "",
                if (fx.changed) " (${fx.note})" else "",
            )
            out.putString("timing", pre)
            val loaded = off.documentLoad(fx.file.absolutePath)
            val tL1 = System.nanoTime()
            if (loaded == null) {
                out.putBoolean("ok", false)
                out.putString("error", "LibreOffice could not load this file: " + off.getError())
            } else {
                loaded.setMessageCallback(docCb)
                loaded.initializeForRendering()
                val tL2 = System.nanoTime()
                loaded.setPart(0)
                currentPart = 0
                doc = loaded
                out.putBoolean("ok", true)
                out.putInt("type", loaded.getDocumentType())
                out.putInt("parts", loaded.getParts())
                out.putLong("w", loaded.getDocumentWidth())
                out.putLong("h", loaded.getDocumentHeight())
                val tL3 = System.nanoTime()
                out.putDouble("loadMs", (tL3 - t0) / 1_000_000.0)
                out.putString("loadSplit", "documentLoad %.0f ms, render init %.0f ms, page setup %.0f ms".format((tL1 - t0) / 1e6, (tL2 - tL1) / 1e6, (tL3 - tL2) / 1e6))
                out.putBoolean("repaired", pf.repaired)
                out.putBoolean("trailingBreakRemoved", fx.changed)
            }
            File(cacheDir, "repaired").deleteRecursively()
        } catch (t: Throwable) {
            out.putBoolean("ok", false)
            out.putString("error", t.toString())
        }
        send(reply, EngProto.OPENED, out)
    }

    private fun typeText(s: String) {
        val d = doc ?: return
        try {
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                i += Character.charCount(cp)
                if (cp == '\n'.code) {
                    specialKey(EngProto.KEY_RETURN, 0)
                    continue
                }
                d.postKeyEvent(Document.KEY_EVENT_PRESS, cp, 0)
                d.postKeyEvent(Document.KEY_EVENT_RELEASE, cp, 0)
            }
        } catch (t: Throwable) {
            // ignore
        }
    }

    private fun specialKey(code: Int, mod: Int) {
        val d = doc ?: return
        try {
            d.postKeyEvent(Document.KEY_EVENT_PRESS, 0, code or mod)
            d.postKeyEvent(Document.KEY_EVENT_RELEASE, 0, code or mod)
        } catch (t: Throwable) {
            // ignore
        }
    }

    private fun mouse(d: Bundle) {
        val dc = doc ?: return
        try {
            dc.postMouseEvent(d.getInt("type"), d.getInt("x"), d.getInt("y"), d.getInt("count"), Document.MOUSE_BUTTON_LEFT, Document.KEYBOARD_MODIFIER_NONE)
        } catch (t: Throwable) {
            // ignore
        }
    }

    /**
     * Exports the document as it was loaded (before any edit) with the same exporter that Save uses. The UI waits for
     * the reply before it allows editing, and this runs on the same single worker as Save.
     */
    private fun exportBaseline(reply: Messenger?) {
        val out = Bundle()
        val t0 = System.nanoTime()
        try {
            val dc = doc ?: throw IllegalStateException("no document")
            val src = loadedPath?.let { File(it) } ?: throw IllegalStateException("no source file")
            if (dc.getDocumentType() != Document.DOCTYPE_TEXT) throw IllegalStateException("not a text document")
            val isDocx = try { java.util.zip.ZipFile(src).use { it.getEntry("word/document.xml") != null } } catch (t: Throwable) { false }
            if (!isDocx) throw IllegalStateException("not a .docx file")
            val f = File(cacheDir, "baseline/b0.docx")
            f.parentFile?.mkdirs()
            f.delete()
            dc.saveAs("file://" + f.absolutePath, "docx", "")
            if (!f.exists() || f.length() == 0L) throw IllegalStateException("the baseline export is empty")
            baseline = f
            out.putBoolean("ok", true)
        } catch (t: Throwable) {
            baseline = null
            out.putBoolean("ok", false)
            out.putString("error", t.message ?: t.toString())
        }
        out.putDouble("ms", (System.nanoTime() - t0) / 1_000_000.0)
        send(reply, EngProto.BASELINED, out)
    }

    /**
     * Writes the document (including edits) to a file in the given format; the UI then lets the user pick where to keep it.
     * For .docx the user's own edits are merged into the original package (DocxMerge) so that everything the editor does not
     * model survives; when that is not possible the plain LibreOffice export is written and the reason is reported.
     */
    private fun save(d: Bundle, reply: Messenger?) {
        val out = Bundle()
        val t0 = System.nanoTime()
        var decision = false
        try {
            val dc = doc ?: throw IllegalStateException("no document")
            val path = d.getString("path") ?: throw IllegalArgumentException("no path")
            val fmt = d.getString("fmt") ?: "docx"
            val f = File(path)
            f.parentFile?.mkdirs()
            f.delete()
            val b0 = baseline
            val orig = loadedPath?.let { File(it) }
            if (fmt == "docx" && b0 != null && b0.exists() && orig != null && orig.exists()) {
                val b1 = File(cacheDir, "saved/b1.docx")
                b1.parentFile?.mkdirs()
                b1.delete()
                val tE0 = System.nanoTime()
                dc.saveAs("file://" + b1.absolutePath, fmt, "")
                val tE1 = System.nanoTime()
                val r = DocxMerge.merge(orig, b0, b1, f)
                val tE2 = System.nanoTime()
                val split = "export %.0f ms, merge %.0f ms".format((tE1 - tE0) / 1e6, (tE2 - tE1) / 1e6)
                if (!r.ok || !f.exists() || f.length() == 0L) {
                    // Policy: the user decides each time. Keep LibreOffice's export aside until they answer (SAVECHOICE).
                    f.delete()
                    val pend = File(cacheDir, "saved/pending.docx")
                    pend.delete()
                    b1.copyTo(pend, overwrite = true)
                    decision = true
                    out.putString("mergeNote", (if (r.ok) "merged file was empty" else r.note) + " | " + split)
                } else {
                    out.putBoolean("merged", true)
                    out.putString("mergeNote", r.note + " | " + split)
                }
                b1.delete()
            } else {
                dc.saveAs("file://" + path, fmt, "")
                out.putBoolean("merged", false)
                out.putString("mergeNote", if (fmt != "docx") "not a .docx save" else "no baseline of the original")
            }
            out.putBoolean("ok", f.exists() && f.length() > 0)
            out.putLong("bytes", f.length())
            val err = LokInit.ensure(this).getError()
            if (!err.isNullOrEmpty()) out.putString("error", err)
        } catch (t: Throwable) {
            out.putBoolean("ok", false)
            out.putString("error", t.toString())
        }
        out.putDouble("ms", (System.nanoTime() - t0) / 1_000_000.0)
        send(reply, if (decision) EngProto.SAVEDECISION else EngProto.SAVED, out)
    }

    /** The user answered the question after a merge that was not possible: write LibreOffice's export, or drop it. */
    private fun saveChoice(d: Bundle, reply: Messenger?) {
        val out = Bundle()
        val t0 = System.nanoTime()
        val pend = File(cacheDir, "saved/pending.docx")
        try {
            val path = d.getString("path") ?: throw IllegalArgumentException("no path")
            if (!d.getBoolean("accept") || !pend.exists()) throw IllegalStateException("not saved")
            val f = File(path)
            f.parentFile?.mkdirs()
            pend.copyTo(f, overwrite = true)
            out.putBoolean("ok", f.exists() && f.length() > 0)
            out.putLong("bytes", f.length())
            out.putBoolean("merged", false)
            out.putString("mergeNote", d.getString("note") ?: "saved through LibreOffice's export")
        } catch (t: Throwable) {
            out.putBoolean("ok", false)
            out.putString("error", if (d.getBoolean("accept")) t.toString() else "cancelled")
        }
        pend.delete()
        out.putDouble("ms", (System.nanoTime() - t0) / 1_000_000.0)
        send(reply, EngProto.SAVED, out)
    }

    private fun render(d: Bundle, reply: Messenger?) {
        val out = Bundle()
        val slot = d.getInt("slot")
        out.putInt("id", d.getInt("id"))
        out.putInt("slot", slot)
        val t0 = System.nanoTime()
        try {
            val dc = doc ?: throw IllegalStateException("no document")
            val part = d.getInt("part")
            if (part != currentPart) {
                dc.setPart(part)
                currentPart = part
            }
            val buf = if (slot < 0) big else slots?.getOrNull(slot)
            if (buf == null) throw IllegalStateException("bad slot $slot")
            // LibreOfficeKit paints into the buffer without erasing it (desktop/source/lib/init.cxx: background is only
            // set to transparent), so pixels the page does not cover (margins, gaps between pages) keep whatever an
            // earlier tile left in this shared slot -> "ghost pages". Zero the part we are about to paint.
            val pxW = d.getInt("pxW")
            val pxH = d.getInt("pxH")
            buf.clear()
            var left = pxW.toLong() * pxH * 4
            while (left > 0) {
                val n = minOf(left, ZERO.size.toLong()).toInt()
                buf.put(ZERO, 0, n)
                left -= n
            }
            buf.clear()
            dc.paintTile(buf, pxW, pxH, d.getInt("x"), d.getInt("y"), d.getInt("twW"), d.getInt("twH"))
            out.putBoolean("ok", true)
        } catch (t: Throwable) {
            out.putBoolean("ok", false)
            out.putString("error", t.toString())
        }
        out.putLong("ms10", (System.nanoTime() - t0) / 100_000L)
        send(reply, EngProto.TILE, out)
    }

    companion object {
        private val ZERO = ByteArray(256 * 1024)
    }
}
