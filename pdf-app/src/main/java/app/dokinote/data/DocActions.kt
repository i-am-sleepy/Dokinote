package app.dokinote.data

import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.system.Os
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.FileProvider
import app.dokinote.engine.DocSource
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread

/** Things done with a document outside the viewer: resolve incoming Uris, share, print. */
object DocActions {
    /** Builds a reference for a Uri from the system picker or another app, preferring the real file path. */
    fun refFor(ctx: Context, uri: Uri): DocRef {
        val path = resolvePath(ctx, uri)
        if (path != null) return DocRef(path.substringAfterLast('/'), path = path)
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "document.pdf"
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) name = c.getString(0)
            }
        }
        return DocRef(name, uri = uri.toString())
    }

    /**
     * The real file behind a Uri, when there is one. A PDF that has a real file is opened, edited and noted in place; one
     * that has none is only a copy in the cache. Tried in turn: a file Uri, the storage and downloads providers, the media
     * database, a `_data` column, and last the file the provider's own descriptor points at.
     */
    private fun resolvePath(ctx: Context, uri: Uri): String? {
        var size = -1L
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) size = c.getLong(0)
            }
        }
        // A real file, readable, not our own cache copy, and (when the provider says) of the size the provider says.
        fun readable(p: String?): String? {
            val f = p?.let { File(it) } ?: return null
            return p.takeIf { f.isFile && f.canRead() && !DocSource.isCached(ctx, f) && (size < 0 || f.length() == size) }
        }
        if (uri.scheme == "file") return readable(uri.path)
        if (DocumentsContract.isDocumentUri(ctx, uri)) {
            val id = DocumentsContract.getDocumentId(uri)
            when (uri.authority) {
                "com.android.externalstorage.documents" -> {
                    val volume = id.substringBefore(':')
                    val rest = id.substringAfter(':', "")
                    val base = if (volume == "primary") Storage.primary else "/storage/$volume"
                    readable("$base/$rest")?.let { return it }
                }
                "com.android.providers.downloads.documents" -> {
                    if (id.startsWith("raw:")) readable(id.removePrefix("raw:"))?.let { return it }
                    (id.substringAfter(':').toLongOrNull() ?: id.toLongOrNull())?.let { n -> readable(mediaPath(ctx, n))?.let { return it } }
                }
                "com.android.providers.media.documents" -> {
                    id.substringAfter(':').toLongOrNull()?.let { n -> readable(mediaPath(ctx, n))?.let { return it } }
                }
            }
        }
        val data = runCatching {
            ctx.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
            }
        }.getOrNull()
        readable(data)?.let { return it }
        return readable(descriptorPath(ctx, uri))
    }

    /** The `_data` path the media database has for the file with [id] (it lists documents and downloads too), or null. */
    private fun mediaPath(ctx: Context, id: Long): String? = runCatching {
        val uri = ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), id)
        ctx.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }.getOrNull()

    /** Where the file descriptor a provider hands out leads, as a path an app can use (null when it is not a shared-storage file). */
    private fun descriptorPath(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            val link = Os.readlink("/proc/self/fd/${pfd.fd}")
            when {
                link.startsWith("/storage/") -> link
                link.startsWith("/sdcard/") -> Storage.primary + link.removePrefix("/sdcard")
                link.startsWith("/mnt/user/") -> link.removePrefix("/mnt/user/").substringAfter('/', "").let { "/storage/$it" }
                else -> null
            }
        }
    }.getOrNull()

    fun share(ctx: Context, file: File, name: String) {
        try {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file, name)
            val send = Intent(Intent.ACTION_SEND)
                .setType("application/pdf")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(name, uri)
            ctx.startActivity(Intent.createChooser(send, name))
        } catch (_: Exception) {
            Toast.makeText(ctx, "Cannot share this file", Toast.LENGTH_SHORT).show()
        }
    }

    /** [activity] must be an Activity context. */
    fun print(activity: Context, file: File, name: String) {
        val manager = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes,
                cancellationSignal: CancellationSignal?,
                callback: PrintDocumentAdapter.LayoutResultCallback,
                extras: Bundle?,
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                val info = PrintDocumentInfo.Builder(name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build()
                callback.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pages: Array<out PageRange>?,
                destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal?,
                callback: PrintDocumentAdapter.WriteResultCallback,
            ) {
                thread {
                    try {
                        file.inputStream().use { input ->
                            FileOutputStream(destination.fileDescriptor).use { input.copyTo(it) }
                        }
                        callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                    } catch (e: Exception) {
                        callback.onWriteFailed(e.message)
                    }
                }
            }
        }
        try {
            manager.print(name, adapter, null)
        } catch (_: Exception) {
            Toast.makeText(activity, "Printing is not available", Toast.LENGTH_SHORT).show()
        }
    }
}
