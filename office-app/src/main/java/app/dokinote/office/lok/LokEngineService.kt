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
    private var slots: Array<ByteBuffer>? = null
    private var big: ByteBuffer? = null
    private var currentPart = -1

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun onMsg(m: Message) {
        when (m.what) {
            EngProto.OPEN -> {
                val d = Bundle(m.data)
                val reply = m.replyTo
                worker.execute { open(d, reply) }
            }
            EngProto.RENDER -> {
                val d = Bundle(m.data)
                val reply = m.replyTo
                worker.execute { render(d, reply) }
            }
            EngProto.CLOSE -> worker.execute { closeDoc() }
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
    }

    private fun open(d: Bundle, reply: Messenger?) {
        val out = Bundle()
        try {
            closeDoc()
            val path = d.getString("path") ?: throw IllegalArgumentException("no path")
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
            val off = LokInit.ensure(this)
            val pf = ZipPreflight.prepare(File(path), File(cacheDir, "repaired"))
            val t0 = System.nanoTime()
            val loaded = off.documentLoad(pf.file.absolutePath)
            if (loaded == null) {
                out.putBoolean("ok", false)
                out.putString("error", "LibreOffice could not load this file: " + off.getError())
            } else {
                loaded.setMessageCallback(Document.MessageCallback { _, _ -> })
                loaded.initializeForRendering()
                loaded.setPart(0)
                currentPart = 0
                doc = loaded
                out.putBoolean("ok", true)
                out.putInt("type", loaded.getDocumentType())
                out.putInt("parts", loaded.getParts())
                out.putLong("w", loaded.getDocumentWidth())
                out.putLong("h", loaded.getDocumentHeight())
                out.putDouble("loadMs", (System.nanoTime() - t0) / 1_000_000.0)
                out.putBoolean("repaired", pf.repaired)
            }
            File(cacheDir, "repaired").deleteRecursively()
        } catch (t: Throwable) {
            out.putBoolean("ok", false)
            out.putString("error", t.toString())
        }
        send(reply, EngProto.OPENED, out)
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
