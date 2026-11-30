package app.dokinote.office.compat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/** Copies user-chosen font files into the folder LibreOffice scans (`<dataDir>/user/fonts`). Files are prefixed `added_`. */
object FontInstaller {
    fun dir(ctx: Context): File = File(ctx.applicationInfo.dataDir, "user/fonts")

    /** @return (installed, skipped) */
    fun install(ctx: Context, uris: List<Uri>): Pair<Int, Int> {
        val dir = dir(ctx)
        dir.mkdirs()
        var ok = 0
        var skipped = 0
        for (u in uris) {
            val name = try {
                ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            } catch (e: Exception) {
                null
            }
            if (name == null) {
                skipped++
                continue
            }
            val lower = name.lowercase()
            if (!(lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".ttc"))) {
                skipped++
                continue
            }
            val safe = "added_" + name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            try {
                ctx.contentResolver.openInputStream(u)?.use { input -> File(dir, safe).outputStream().use { input.copyTo(it) } }
                ok++
            } catch (e: Exception) {
                skipped++
            }
        }
        FontCatalog.invalidate()
        return Pair(ok, skipped)
    }

    fun removeAdded(ctx: Context): Int {
        val files = dir(ctx).listFiles()?.filter { it.name.startsWith("added_") } ?: emptyList()
        for (f in files) f.delete()
        FontCatalog.invalidate()
        return files.size
    }
}
