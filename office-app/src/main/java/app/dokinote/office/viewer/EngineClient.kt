package app.dokinote.office.viewer

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SharedMemory
import app.dokinote.office.lok.EngProto
import app.dokinote.office.lok.LokEngineService
import app.dokinote.office.lok.LokProtocol
import java.nio.ByteBuffer

/**
 * UI-process side of the viewer engine. Owns the shared memory the engine paints into (32 tile slots of 256x256 plus
 * one 8 MB slot for whole slides), binds the `:lok` service, and reports engine death so the caller can reopen.
 * Never touches a LibreOffice class.
 */
class EngineClient(private val app: Context, private val l: Listener) {
    interface Listener {
        fun onOpened(info: DocInfo)
        fun onOpenFailed(message: String)
        fun onTile(id: Int, slot: Int, ok: Boolean, ms: Double)
        fun onEngineDied()
        fun onCallback(signal: Int, payload: String)
        fun onSaved(ok: Boolean, ms: Double, bytes: Long, error: String?, merged: Boolean, mergeNote: String?)
        fun onBaseline(ok: Boolean, ms: Double, error: String?)
        /** The text of the selection, answering [copyText]. */
        fun onCopied(text: String) {}
        /** The edit could not be merged into the original file; the user has to choose ([saveChoice]). */
        fun onSaveDecision(note: String, ms: Double) {}
    }

    class DocInfo(val type: Int, val parts: Int, val wTwip: Long, val hTwip: Long, val loadMs: Double, val repaired: Boolean, val timing: String = "", val loadSplit: String = "")

    val nSlots = 32
    private val slotBytes = 256 * 256 * 4
    private val bigBytes = 8 * 1024 * 1024

    private var shm: SharedMemory? = null
    private var shmMap: ByteBuffer? = null
    private var bigShm: SharedMemory? = null
    private var bigMap: ByteBuffer? = null

    private var service: Messenger? = null
    private var conn: ServiceConnection? = null
    private var pendingPath: String? = null
    private var closing = false
    private var lost = false // the engine process went away while no document was being opened
    private var restartPending = false // a fresh engine process is being started after a kill
    private val main = Handler(Looper.getMainLooper())
    private val reply = Messenger(Handler(Looper.getMainLooper()) { m -> onReply(m); true })

    private fun ensureMemory() {
        if (shm != null) return
        val a = SharedMemory.create("dokinote-tiles", nSlots * slotBytes)
        shmMap = a.mapReadWrite()
        shm = a
        val b = SharedMemory.create("dokinote-slide", bigBytes)
        bigMap = b.mapReadWrite()
        bigShm = b
    }

    /**
     * Starts the engine process and LibreOffice before a document is known, so engine start overlaps with picking,
     * copying and checking the file. open() later finds it running (or still starting) and does not wait twice.
     */
    fun prewarm() {
        closing = false
        if (service != null || conn != null || restartPending) return
        bind()
    }

    fun open(path: String) {
        closing = false
        pendingPath = path
        ensureMemory()
        if (service != null) {
            sendOpen()
            return
        }
        if (lost) {
            unbindQuiet()
            lost = false
        }
        // A bind that is already under way (prewarm) or a restart in its delay sends the open when it connects.
        if (conn == null && !restartPending) bind()
    }

    /** Kills the engine and starts a new one; needed after fonts were added, because the engine reads fonts only at start. */
    fun restartEngine() {
        try {
            service?.send(Message.obtain(null, LokProtocol.MSG_KILL))
        } catch (e: Exception) {
            // already gone
        }
        unbindQuiet()
        service = null
        lost = false
        restartPending = true
        main.postDelayed({
            restartPending = false
            if (!closing && conn == null && service == null) bind()
        }, 450)
    }

    private fun bind() {
        val c = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder == null) return
                service = Messenger(binder)
                lost = false
                try {
                    service?.send(Message.obtain(null, EngProto.PREWARM))
                } catch (e: Exception) {
                    // engine death is reported through the connection
                }
                sendOpen()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
                lost = true
                if (!closing) l.onEngineDied()
            }
        }
        conn = c
        if (!app.bindService(Intent(app, LokEngineService::class.java), c, Context.BIND_AUTO_CREATE)) {
            l.onOpenFailed("could not start the engine process")
        }
    }

    private fun sendOpen() {
        val path = pendingPath ?: return
        val b = Bundle()
        b.putString("path", path)
        b.putParcelable("shm", shm)
        b.putParcelable("big", bigShm)
        b.putInt("slotBytes", slotBytes)
        b.putInt("slots", nSlots)
        val m = Message.obtain(null, EngProto.OPEN)
        m.data = b
        m.replyTo = reply
        try {
            service?.send(m)
        } catch (e: Exception) {
            l.onOpenFailed("engine did not accept the request: $e")
        }
    }

    fun render(id: Int, slot: Int, part: Int, x: Int, y: Int, twW: Int, twH: Int, pxW: Int, pxH: Int) {
        val b = Bundle()
        b.putInt("id", id)
        b.putInt("slot", slot)
        b.putInt("part", part)
        b.putInt("x", x)
        b.putInt("y", y)
        b.putInt("twW", twW)
        b.putInt("twH", twH)
        b.putInt("pxW", pxW)
        b.putInt("pxH", pxH)
        val m = Message.obtain(null, EngProto.RENDER)
        m.data = b
        m.replyTo = reply
        try {
            service?.send(m)
        } catch (e: Exception) {
            // engine death is reported through the connection
        }
    }

    private fun post(what: Int, fill: (Bundle) -> Unit) {
        val b = Bundle()
        fill(b)
        val m = Message.obtain(null, what)
        m.data = b
        m.replyTo = reply
        try {
            service?.send(m)
        } catch (e: Exception) {
            // engine death is reported through the connection
        }
    }

    fun text(s: String) = post(EngProto.TEXT) { it.putString("text", s) }
    fun key(code: Int, mod: Int = 0) = post(EngProto.KEY) { it.putInt("key", code); it.putInt("mod", mod) }
    fun saveChoice(path: String, accept: Boolean, note: String) = post(EngProto.SAVECHOICE) { it.putString("path", path); it.putBoolean("accept", accept); it.putString("note", note) }
    fun diag(on: Boolean) = post(EngProto.DIAG) { it.putBoolean("on", on) }
    fun copyText() = post(EngProto.COPYTEXT) {}
    fun pasteText(text: String) = post(EngProto.PASTE) { it.putString("text", text) }
    fun selectionHandle(type: Int, x: Int, y: Int) = post(EngProto.SELHANDLE) { it.putInt("type", type); it.putInt("x", x); it.putInt("y", y) }
    fun mouse(type: Int, x: Int, y: Int, count: Int) = post(EngProto.MOUSE) { it.putInt("type", type); it.putInt("x", x); it.putInt("y", y); it.putInt("count", count) }
    fun uno(cmd: String, args: String = "") = post(EngProto.UNO) { it.putString("cmd", cmd); it.putString("args", args) }
    fun zoom(tw: Int) = post(EngProto.ZOOM) { it.putInt("tw", tw) }
    fun save(path: String, fmt: String) = post(EngProto.SAVE) { it.putString("path", path); it.putString("fmt", fmt) }
    fun baseline() = post(EngProto.BASELINE) { }

    fun readSlot(slot: Int, bmp: Bitmap) {
        val m = shmMap ?: return
        val d = m.duplicate()
        d.position(slot * slotBytes)
        d.limit((slot + 1) * slotBytes)
        bmp.copyPixelsFromBuffer(d)
    }

    fun readBig(bmp: Bitmap) {
        val m = bigMap ?: return
        val d = m.duplicate()
        d.position(0)
        bmp.copyPixelsFromBuffer(d)
    }

    /** Kills the engine process (the only way to unload LibreOffice); the connection callback is not reported. */
    fun kill() {
        closing = true
        try {
            service?.send(Message.obtain(null, LokProtocol.MSG_KILL))
        } catch (e: Exception) {
            // already gone
        }
        main.postDelayed({ unbindQuiet() }, 300)
    }

    fun close() {
        closing = true
        try {
            service?.send(Message.obtain(null, EngProto.CLOSE))
            service?.send(Message.obtain(null, LokProtocol.MSG_KILL))
        } catch (e: Exception) {
            // already gone
        }
        main.postDelayed({ unbindQuiet() }, 300)
    }

    fun unbindForRestart() {
        unbindQuiet()
        service = null
        lost = false
    }

    private fun unbindQuiet() {
        val c = conn ?: return
        conn = null
        try {
            app.unbindService(c)
        } catch (e: IllegalArgumentException) {
            // not bound
        }
    }

    /** office-b hook: messages 40..69 belong to the slide viewer (slides/). */
    var extraHandler: ((Int, Bundle) -> Unit)? = null

    fun sendExtra(what: Int, fill: (Bundle) -> Unit) = post(what, fill)

    private fun onReply(m: Message) {
        if (m.what in 40..69) {
            extraHandler?.invoke(m.what, m.data)
            return
        }
        val d = m.data
        when (m.what) {
            EngProto.OPENED -> {
                if (d.getBoolean("ok")) {
                    l.onOpened(
                        DocInfo(
                            d.getInt("type"), d.getInt("parts"), d.getLong("w"), d.getLong("h"),
                            d.getDouble("loadMs"), d.getBoolean("repaired"), d.getString("timing") ?: "", d.getString("loadSplit") ?: "",
                        ),
                    )
                } else {
                    l.onOpenFailed(d.getString("error") ?: "unknown error")
                }
            }
            EngProto.TILE -> l.onTile(d.getInt("id"), d.getInt("slot"), d.getBoolean("ok"), d.getLong("ms10") / 100.0)
            EngProto.CB -> l.onCallback(d.getInt("signal"), d.getString("payload") ?: "")
            EngProto.SAVED -> l.onSaved(d.getBoolean("ok"), d.getDouble("ms"), d.getLong("bytes"), d.getString("error"), d.getBoolean("merged"), d.getString("mergeNote"))
            EngProto.SAVEDECISION -> l.onSaveDecision(d.getString("mergeNote") ?: "", d.getDouble("ms"))
            EngProto.COPIED -> l.onCopied(d.getString("text") ?: "")
            EngProto.BASELINED -> l.onBaseline(d.getBoolean("ok"), d.getDouble("ms"), d.getString("error"))
        }
    }
}
