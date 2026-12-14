package app.dokinote.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Shared-storage access ("All files access" on Android 11+) and volume roots. */
object Storage {
    fun hasAccess(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED

    /** Opens the system screen where the user grants All files access (Android 11+). */
    fun requestAllFiles(ctx: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))
            )
        } catch (_: Exception) {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        }
    }

    @Suppress("DEPRECATION")
    val primary: String get() = Environment.getExternalStorageDirectory().absolutePath

    /** The Dokinote folder on the main storage (`/storage/emulated/0/Dokinote`): where the PDFs Dokinote makes are saved. */
    fun appFolder(): java.io.File = java.io.File(primary, "Dokinote")

    /** The Dokinote folder, made when it is missing. Second value: why it cannot be used (null when it can). */
    fun prepareAppFolder(): Pair<java.io.File?, String?> {
        val dir = appFolder()
        return try {
            if (!dir.isDirectory) dir.mkdirs()
            if (dir.isDirectory && dir.canWrite()) dir to null
            else null to "Dokinote cannot save into its folder (${dir.absolutePath}). Turn on \"All files access\" for Dokinote in the phone's settings."
        } catch (e: SecurityException) {
            null to "Dokinote cannot save into its folder (${dir.absolutePath}). Turn on \"All files access\" for Dokinote in the phone's settings."
        }
    }

    /** Primary storage first, then SD cards / USB volumes. */
    fun roots(ctx: Context): List<String> {
        val others = ctx.getExternalFilesDirs(null).mapNotNull { dir ->
            dir?.absolutePath?.substringBefore("/Android/data/", "")?.takeIf { it.isNotEmpty() }
        }
        return (listOf(primary) + others).distinct()
    }

    fun folderName(path: String): String = when {
        path == primary -> "Internal storage"
        path.startsWith("/storage/") && path.count { it == '/' } == 2 -> "SD card"
        else -> path.substringAfterLast('/')
    }
}
