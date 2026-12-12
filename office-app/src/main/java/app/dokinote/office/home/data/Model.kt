package app.dokinote.office.home.data

import java.security.MessageDigest

/** The kinds of documents the home screen lists. Word and Slides open in this app; Sheets and PDF go to another app. */
enum class Kind(val label: String, val tag: String) {
    WORD("Word", "DOC"), SLIDES("Slides", "PPT"), SHEETS("Sheets", "XLS"), PDF("PDF", "PDF");

    /** Opened by this app's own viewer. */
    val inApp: Boolean get() = this == WORD || this == SLIDES

    companion object {
        private val byExt: Map<String, Kind> = buildMap {
            for (e in listOf("docx", "doc", "docm", "odt", "rtf")) put(e, WORD)
            for (e in listOf("pptx", "ppt", "pptm", "pps", "ppsx", "odp")) put(e, SLIDES)
            for (e in listOf("xlsx", "xls", "xlsm", "ods", "csv")) put(e, SHEETS)
            put("pdf", PDF)
        }
        val extensions: Set<String> get() = byExt.keys
        fun ofName(name: String): Kind? = byExt[name.substringAfterLast('.', "").lowercase()]
    }
}

data class DocFile(val path: String, val name: String, val size: Long, val modified: Long) {
    val folder: String get() = path.substringBeforeLast('/')
    val kind: Kind get() = Kind.ofName(name) ?: Kind.WORD
    val ref: DocRef get() = DocRef(name, path = path)
}

/** Something that can be opened: a real file path, or a content Uri when no path is known. */
data class DocRef(val name: String, val path: String? = null, val uri: String? = null) {
    val key: String get() = path ?: uri.orEmpty()
    val kind: Kind? get() = Kind.ofName(name)
}

enum class SortKey { DATE, NAME, SIZE }
enum class ThemeMode { SYSTEM, LIGHT, DARK }

fun sha1Hex(s: String): String =
    MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
