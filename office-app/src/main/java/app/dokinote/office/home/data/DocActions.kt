package app.dokinote.office.home.data

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.FileProvider
import app.dokinote.office.viewer.ViewerActivity
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Things done with a document outside the viewer: open, share, rename, duplicate, delete, create. */
object DocActions {
    /** The PDF app of this project; PDFs are handed to it first when it is installed. */
    private const val PDF_APP = "app.dokinote.pdf"

    fun uriFor(ctx: Context, file: File): Uri =
        FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file, file.name)

    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "doc" -> "application/msword"
        "odt" -> "application/vnd.oasis.opendocument.text"
        "rtf" -> "application/rtf"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "ppt" -> "application/vnd.ms-powerpoint"
        "odp" -> "application/vnd.oasis.opendocument.presentation"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "xls" -> "application/vnd.ms-excel"
        "ods" -> "application/vnd.oasis.opendocument.spreadsheet"
        "csv" -> "text/csv"
        "pdf" -> "application/pdf"
        else -> "*/*"
    }

    /** Builds a reference for a Uri from the system picker or another app, preferring the real file path. */
    fun refFor(ctx: Context, uri: Uri): DocRef {
        val path = resolvePath(ctx, uri)
        if (path != null) return DocRef(path.substringAfterLast('/'), path = path)
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "document"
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
        return null
    }

    /** Opens a document: Word and Slides in this app's viewer, everything else in another app. */
    fun open(ctx: Context, ref: DocRef) {
        val kind = ref.kind
        val file = ref.path?.let { File(it) }
        if (file != null && !(file.isFile && file.canRead())) {
            Toast.makeText(ctx, "The file cannot be read. It may have been moved or deleted.", Toast.LENGTH_LONG).show()
            return
        }
        val uri = if (file != null) uriFor(ctx, file) else Uri.parse(requireNotNull(ref.uri))
        if (kind == null || kind.inApp) {
            val intent = Intent(ctx, ViewerActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (file != null) intent.putExtra(app.dokinote.office.home.CoverCapture.EXTRA_KEY, coverId(file))
            ctx.startActivity(intent)
        } else {
            openElsewhere(ctx, uri, ref.name, preferPdfApp = kind == Kind.PDF)
        }
    }

    /** "Open with": any app that can show this file. */
    fun openWith(ctx: Context, ref: DocRef) {
        val file = ref.path?.let { File(it) }
        val uri = if (file != null) uriFor(ctx, file) else Uri.parse(requireNotNull(ref.uri))
        openElsewhere(ctx, uri, ref.name, preferPdfApp = false)
    }

    private fun openElsewhere(ctx: Context, uri: Uri, name: String, preferPdfApp: Boolean) {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeOf(name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        view.clipData = ClipData.newRawUri(name, uri)
        try {
            if (preferPdfApp) {
                try {
                    ctx.startActivity(Intent(view).setPackage(PDF_APP))
                    return
                } catch (_: ActivityNotFoundException) {
                    // not installed: fall through to the chooser
                }
            }
            ctx.startActivity(Intent.createChooser(view, name))
        } catch (_: Exception) {
            Toast.makeText(ctx, "No app found to open this file", Toast.LENGTH_SHORT).show()
        }
    }

    fun share(ctx: Context, file: File) {
        try {
            val uri = uriFor(ctx, file)
            val send = Intent(Intent.ACTION_SEND)
                .setType(mimeOf(file.name))
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(file.name, uri)
            ctx.startActivity(Intent.createChooser(send, file.name))
        } catch (_: Exception) {
            Toast.makeText(ctx, "Cannot share this file", Toast.LENGTH_SHORT).show()
        }
    }

    /** Result of a file change: the new file, or a message to show. */
    class Change(val file: File?, val error: String?)

    private val badChars = Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]")

    fun cleanName(s: String): String = s.replace(badChars, "").trim().trimEnd('.')

    /** [base] is the new name without its extension; the extension stays. */
    fun rename(file: File, base: String): Change {
        val clean = cleanName(base)
        if (clean.isEmpty()) return Change(null, "Enter a name")
        val ext = file.extension
        val target = File(file.parentFile, if (ext.isEmpty()) clean else "$clean.$ext")
        if (target == file) return Change(file, null)
        if (target.exists()) return Change(null, "A file with that name already exists")
        return if (file.renameTo(target)) Change(target, null) else Change(null, "Could not rename this file")
    }

    fun duplicate(file: File): Change {
        val base = file.nameWithoutExtension
        val ext = file.extension
        var n = 1
        var target: File
        do {
            val suffix = if (n == 1) " (copy)" else " (copy $n)"
            target = File(file.parentFile, base + suffix + if (ext.isEmpty()) "" else ".$ext")
            n++
        } while (target.exists() && n < 100)
        return try {
            file.copyTo(target, overwrite = false)
            Change(target, null)
        } catch (e: Exception) {
            Change(null, "Could not copy this file")
        }
    }

    fun delete(file: File): Boolean = file.delete()

    /** Where new documents go: Documents/Dokinote on shared storage, else the app's own folder. */
    fun newDocumentDir(ctx: Context): File {
        val dir = if (Storage.hasAccess(ctx)) File(Storage.primary, "Documents/Dokinote")
        else File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "Documents")
        dir.mkdirs()
        return dir
    }

    /** Creates an empty Word document named [base].docx (numbered if the name is taken). */
    fun createBlankDocx(ctx: Context, base: String): Change {
        val clean = cleanName(base).ifEmpty { "Document" }
        val dir = newDocumentDir(ctx)
        var target = File(dir, "$clean.docx")
        var n = 2
        while (target.exists() && n < 1000) {
            target = File(dir, "$clean ($n).docx")
            n++
        }
        return try {
            target.writeBytes(BlankDocx.bytes())
            Change(target, null)
        } catch (e: Exception) {
            Change(null, "Could not create the document here")
        }
    }
}

/** A minimal, valid .docx with one empty paragraph (Calibri 11 pt, A4 or Letter by region). */
object BlankDocx {
    private const val NS_W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    fun bytes(): ByteArray {
        val letter = Locale.getDefault().country in setOf("US", "CA", "MX", "PH")
        val pg = if (letter) "w:w=\"12240\" w:h=\"15840\"" else "w:w=\"11906\" w:h=\"16838\""
        val now = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }.format(Date())
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun put(name: String, text: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
            val head = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
            put(
                "[Content_Types].xml",
                head + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                    "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                    "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                    "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
                    "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>" +
                    "<Override PartName=\"/docProps/core.xml\" ContentType=\"application/vnd.openxmlformats-package.core-properties+xml\"/>" +
                    "<Override PartName=\"/docProps/app.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.extended-properties+xml\"/>" +
                    "</Types>",
            )
            put(
                "_rels/.rels",
                head + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                    "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
                    "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties\" Target=\"docProps/core.xml\"/>" +
                    "<Relationship Id=\"rId3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties\" Target=\"docProps/app.xml\"/>" +
                    "</Relationships>",
            )
            put(
                "docProps/core.xml",
                head + "<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\" " +
                    "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:dcterms=\"http://purl.org/dc/terms/\" " +
                    "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"><dc:creator>Dokinote Office</dc:creator>" +
                    "<dcterms:created xsi:type=\"dcterms:W3CDTF\">$now</dcterms:created>" +
                    "<dcterms:modified xsi:type=\"dcterms:W3CDTF\">$now</dcterms:modified></cp:coreProperties>",
            )
            put(
                "docProps/app.xml",
                head + "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\">" +
                    "<Application>Dokinote Office</Application></Properties>",
            )
            put(
                "word/_rels/document.xml.rels",
                head + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                    "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>" +
                    "</Relationships>",
            )
            put(
                "word/styles.xml",
                head + "<w:styles xmlns:w=\"$NS_W\"><w:docDefaults><w:rPrDefault><w:rPr>" +
                    "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:eastAsia=\"Calibri\" w:cs=\"Calibri\"/>" +
                    "<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/><w:lang w:val=\"en-US\" w:eastAsia=\"en-US\" w:bidi=\"ar-SA\"/>" +
                    "</w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after=\"160\" w:line=\"259\" w:lineRule=\"auto\"/>" +
                    "</w:pPr></w:pPrDefault></w:docDefaults>" +
                    "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
                    "</w:styles>",
            )
            put(
                "word/document.xml",
                head + "<w:document xmlns:w=\"$NS_W\"><w:body><w:p/><w:sectPr><w:pgSz $pg/>" +
                    "<w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>" +
                    "</w:sectPr></w:body></w:document>",
            )
        }
        return out.toByteArray()
    }
}
