package app.dokinote.office.lok

import android.content.Context
import android.content.res.AssetManager
import app.dokinote.office.BuildInfo
import org.libreoffice.kit.Document
import org.libreoffice.kit.LibreOfficeKit
import org.libreoffice.kit.Office
import java.io.File
import java.io.FileOutputStream

/**
 * Engine start for the viewer, same sequence the TDF Viewer uses: copy assets/unpack into the app data dir (UNO type
 * registries, sofficerc, fonts), set the environment, LibreOfficeKit.init, create the Office. Call only from the one
 * engine thread. The "already unpacked" marker is shared with the spike (LokBench).
 */
object LokInit {
    private var office: Office? = null

    /** How long the real start took (asset check, library load, init), in ms; 0 until it has happened. */
    @Volatile var lastInitMs = 0.0

    @Synchronized
    fun ensure(ctx: Context): Office {
        office?.let { return it }
        val t0 = System.nanoTime()
        unpack(ctx)
        LibreOfficeKit.putenv("SAL_LOG=-INFO-WARN")
        LibreOfficeKit.putenv("SAL_LOK_OPTIONS=compact_fonts")
        LibreOfficeKit.init(ctx)
        val off = Office(LibreOfficeKit.getLibreOfficeKitHandle())
        off.setOptionalFeatures(Document.LOK_FEATURE_DOCUMENT_PASSWORD)
        office = off
        lastInitMs = (System.nanoTime() - t0) / 1e6
        return off
    }

    private fun unpack(ctx: Context) {
        val dataDir = ctx.applicationInfo.dataDir
        val marker = File(ctx.filesDir, "spike/unpacked_for.txt")
        if (marker.exists() && marker.readText() == BuildInfo.VERSION + "|" + EngineId.read(ctx) && File(dataDir, "program/udkapi.rdb").exists()) return
        if (!copyTree(ctx.assets, "unpack", dataDir)) throw IllegalStateException("asset unpack failed")
        marker.parentFile?.mkdirs()
        marker.writeText(BuildInfo.VERSION + "|" + EngineId.read(ctx))
    }

    private fun copyTree(am: AssetManager, from: String, to: String): Boolean {
        val names = am.list(from) ?: return false
        var ok = true
        for (n in names) {
            val sub = "$from/$n"
            val children = am.list(sub)
            if (children == null || children.isEmpty()) {
                File(to).mkdirs()
                am.open(sub).use { input -> FileOutputStream(File(to, n)).use { out -> input.copyTo(out) } }
            } else {
                ok = copyTree(am, sub, "$to/$n") && ok
            }
        }
        return ok
    }
}
