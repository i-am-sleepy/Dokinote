package app.dokinote.office.compat

import android.content.Context
import android.os.Build
import java.io.File

/**
 * Names of the font families this phone can give the engine: Android's own fonts, the fonts bundled with the engine
 * (Carlito, Caladea, Liberation, ...) and fonts the user added. Read straight from the font files' 'name' tables
 * (see [FontScan]), so it does not depend on any Android text API. Names are lower-case. Family (id 1), typographic
 * family (16) and full name (4) are all included, because documents refer to fonts by any of them.
 *
 * The result is kept in memory and, per font file, in a cache file; [warmUp] fills it in the background.
 */
object FontCatalog {
    @Volatile private var cache: Set<String>? = null

    @Volatile private var familyList: List<FontScan.Family> = emptyList()

    /** The font families to offer in a font list (original spelling, with a file to preview them), once the scan has run. */
    fun families(): List<FontScan.Family> = familyList

    /** How the last call that really scanned went, for the status line: "N font files, M from cache, X ms". */
    @Volatile var lastScan: String = ""

    fun invalidate() {
        cache = null
    }

    /** Starts the scan on a background thread so it is ready (or nearly) when a document has been chosen. */
    fun warmUp(ctx: Context) {
        if (cache != null) return
        val app = ctx.applicationContext
        Thread {
            try {
                installed(app)
            } catch (t: Throwable) {
                // the real call will report it
            }
        }.also { it.isDaemon = true }.start()
    }

    @Synchronized
    fun installed(ctx: Context): Set<String> {
        cache?.let { return it }
        val t0 = System.nanoTime()
        val dirs = listOf(
            File("/system/fonts"), File("/system_ext/fonts"), File("/product/fonts"), File("/vendor/fonts"),
            File(ctx.applicationInfo.dataDir, "user/fonts"),
        )
        val r = FontScan.scan(dirs, File(ctx.cacheDir, "font-names.bin"), "v1|" + Build.FINGERPRINT)
        cache = r.names
        familyList = r.families
        lastScan = "%d font files, %d from cache, %d ms".format(r.files, r.reused, (System.nanoTime() - t0) / 1_000_000)
        return r.names
    }
}
