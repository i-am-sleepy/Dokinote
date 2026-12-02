package app.dokinote.data

import android.content.ClipData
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
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.FileProvider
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

    private fun resolvePath(ctx: Context, uri: Uri): String? {
        fun readable(p: String?) = p?.takeIf { File(it).isFile && File(it).canRead() }
        if (uri.scheme == "file") return readable(uri.path)
        if (uri.authority == "com.android.externalstorage.documents" && DocumentsContract.isDocumentUri(ctx, uri)) {
            val id = DocumentsContract.getDocumentId(uri)
            val volume = id.substringBefore(':')
            val rest = id.substringAfter(':', "")
            val base = if (volume == "primary") Storage.primary else "/storage/$volume"
            return readable("$base/$rest")
        }
        return runCatching {
            ctx.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) readable(c.getString(0)) else null
            }
        }.getOrNull()
    }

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
