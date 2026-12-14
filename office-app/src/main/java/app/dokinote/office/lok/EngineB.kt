package app.dokinote.office.lok

import android.os.Bundle
import org.libreoffice.kit.Document
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Engine-side handling of the slide-show messages (ids 40..69, Claude B). Runs on the engine's worker thread, like
 * every other call into LibreOffice. LokEngineService only forwards the messages here.
 *
 *  SS_INFO  -> SS_INFO_R : ok, json (presentation info: slides, notes, transitions, animations, media)
 *  SS_BEGIN -> SS_BEGIN_R: slide, hash, w, h, background, master -> ok, w, h (size the engine will use)
 *  SS_NEXT  -> SS_NEXT_R : -> ok, done, bitmap, scale, json; the layer's pixels are in the shared big buffer
 *  SS_CLEANUP            : ends the layered rendering of the current slide
 */
object EngineB {
    const val SS_INFO = 40
    const val SS_INFO_R = 41
    const val SS_BEGIN = 42
    const val SS_BEGIN_R = 43
    const val SS_NEXT = 44
    const val SS_NEXT_R = 45
    const val SS_CLEANUP = 46

    fun handle(what: Int, d: Bundle, doc: Document?, big: ByteBuffer?, reply: (Int, Bundle) -> Unit) {
        val out = Bundle()
        out.putInt("token", d.getInt("token"))
        try {
            val dc = doc ?: throw IllegalStateException("no document")
            val h = dc.handle
            if (!SlideshowNative.available()) throw IllegalStateException("slide show library not loaded")
            if (!SlideshowNative.supported(h)) throw IllegalStateException("this engine has no slide show functions")
            when (what) {
                SS_INFO -> {
                    val b = SlideshowNative.info(h) ?: throw IllegalStateException("no presentation info")
                    out.putString("json", String(b, Charsets.UTF_8))
                    out.putBoolean("ok", true)
                    reply(SS_INFO_R, out)
                }
                SS_BEGIN -> {
                    val r = SlideshowNative.begin(
                        h, d.getString("hash") ?: "", d.getInt("slide"), d.getInt("w"), d.getInt("h"),
                        d.getBoolean("background", true), d.getBoolean("master", true),
                    ) ?: throw IllegalStateException("the engine refused to render this slide")
                    out.putInt("w", r[0])
                    out.putInt("h", r[1])
                    out.putBoolean("ok", true)
                    reply(SS_BEGIN_R, out)
                }
                SS_NEXT -> {
                    val buf = big ?: throw IllegalStateException("no shared buffer")
                    buf.clear()
                    // Every layer is painted on a transparent background: clear what the previous request left behind.
                    val n = minOf(d.getInt("bytes", buf.capacity()), buf.capacity())
                    val zeros = ByteArray(64 * 1024)
                    var at = 0
                    while (at < n) {
                        val k = minOf(zeros.size, n - at)
                        buf.position(at)
                        buf.put(zeros, 0, k)
                        at += k
                    }
                    buf.clear()
                    val r = SlideshowNative.next(h, buf) ?: throw IllegalStateException("layer rendering failed")
                    out.putBoolean("done", r[0].toInt() != 0)
                    out.putBoolean("bitmap", r[1].toInt() != 0)
                    out.putDouble("scale", ByteBuffer.wrap(r, 2, 8).order(ByteOrder.LITTLE_ENDIAN).double)
                    out.putString("json", String(r, 10, r.size - 10, Charsets.UTF_8))
                    out.putBoolean("ok", true)
                    reply(SS_NEXT_R, out)
                }
                SS_CLEANUP -> SlideshowNative.cleanup(h)
            }
        } catch (t: Throwable) {
            out.putBoolean("ok", false)
            out.putString("error", t.toString())
            if (what != SS_CLEANUP) reply(what + 1, out)
        }
    }
}
