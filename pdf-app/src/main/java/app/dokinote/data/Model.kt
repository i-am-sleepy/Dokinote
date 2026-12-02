package app.dokinote.data

data class PdfFile(val path: String, val name: String, val size: Long, val modified: Long) {
    val folder: String get() = path.substringBeforeLast('/')
    val ref: DocRef get() = DocRef(name, path = path)
}

/** Something that can be opened: a real file path, or a content Uri when no path is known. */
data class DocRef(val name: String, val path: String? = null, val uri: String? = null) {
    val key: String get() = path ?: uri.orEmpty()
}
