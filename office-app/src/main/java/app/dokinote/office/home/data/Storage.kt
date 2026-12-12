package app.dokinote.office.home.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Shared-storage access ("All files access" on Android 11+) and volume roots. Same approach as the PDF app. */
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
