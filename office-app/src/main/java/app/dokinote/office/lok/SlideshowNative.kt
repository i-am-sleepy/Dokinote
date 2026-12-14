package app.dokinote.office.lok

import java.nio.ByteBuffer

/** Calls LibreOffice's slide-show functions through office-app/src/main/cpp/slideshow_jni.cpp. Engine process only. */
object SlideshowNative {
    private var loaded: Boolean? = null

    /** False when the library cannot be loaded (the viewer then works without the engine's slide-show data). */
    fun available(): Boolean {
        loaded?.let { return it }
        val ok = try {
            System.loadLibrary("dokinote_slides")
            true
        } catch (_: Throwable) {
            false
        }
        loaded = ok
        return ok
    }

    @JvmStatic external fun supported(handle: ByteBuffer): Boolean
    @JvmStatic external fun info(handle: ByteBuffer): ByteArray?
    @JvmStatic external fun begin(handle: ByteBuffer, hash: String, slide: Int, w: Int, h: Int, background: Boolean, master: Boolean): IntArray?
    @JvmStatic external fun next(handle: ByteBuffer, buffer: ByteBuffer): ByteArray?
    @JvmStatic external fun cleanup(handle: ByteBuffer)
}
