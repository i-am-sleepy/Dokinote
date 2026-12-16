package app.dokinote.annot

import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

const val SCHEMA_VERSION = 1

object Ids {
    fun newId(): String = UUID.randomUUID().toString()

    /** Eight characters, used in Markdown block ids (`^dk-1a2b3c4d`) and links. */
    fun short(id: String): String = id.replace("-", "").take(8)

    fun sha1Hex(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun now(): String = Instant.now().toString()
}

/**
 * The selected passage with its surroundings, to find it again when the page text changes. [layout] is set only when the
 * passage is a list as printed (see [ListShape]): its items one per line, each indented by a tab per nesting level; the
 * items joined by a space are [exact].
 */
data class Quote(val exact: String, val prefix: String = "", val suffix: String = "", val layout: String = "")

/**
 * Where an annotation sits. [page] is 1-based (as people and Obsidian count). [quads] holds 8 page-normalised floats per
 * quad (ul, ur, ll, lr; x,y each; origin top-left). [start]/[end] are UTF-16 offsets into the normalised page text.
 */
class Anchor(
    val page: Int, val quads: FloatArray, val quote: Quote, val start: Int, val end: Int,
    /** The pages after [page] when the passage runs over a page break, in order; each holds its own part ([quote] is all the text). */
    val more: List<Span> = emptyList(),
) {
    /** Every page the anchor covers with its part there, the first one first. */
    val spans: List<Span> get() = if (more.isEmpty()) listOf(Span(page, quads, start, end)) else listOf(Span(page, quads, start, end)) + more

    /** The last page (1-based); the same as [page] for a passage on one page. */
    val lastPage: Int get() = more.lastOrNull()?.page ?: page

    /** "3" or "3–4": what a link to the passage calls its pages. */
    val pages: String get() = if (more.isEmpty()) "$page" else "$page–$lastPage"

    /** True when [other] covers the same places. */
    fun sameSpot(other: Anchor): Boolean {
        val a = spans
        val b = other.spans
        return a.size == b.size && a.indices.all { a[it].page == b[it].page && a[it].start == b[it].start && a[it].end == b[it].end }
    }

    fun bbox(): FloatArray {
        if (quads.size < 8) return floatArrayOf(0f, 0f, 0f, 0f)
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (i in quads.indices step 2) {
            l = min(l, quads[i]); r = max(r, quads[i])
            t = min(t, quads[i + 1]); b = max(b, quads[i + 1])
        }
        return floatArrayOf(l, t, r, b)
    }
}

/** The part of a passage on one page: [page] is 1-based; [quads] and [start]/[end] as in [Anchor]. */
class Span(val page: Int, val quads: FloatArray, val start: Int, val end: Int)

/** One entry of a list: [ref] is the id of the extract it quotes, [level] its nesting depth (0 = top). */
/** [marker] is the label as printed in the PDF ("II.", "A.", "3)"), empty for an item added by hand. */
data class ListItem(val ref: String, val level: Int = 0, val note: String = "", val marker: String = "")

data class Rev(val n: Int, val at: String, val by: String)

/**
 * One record in the vault sidecar. [kind] is "extract" (text taken from the PDF, invisible in the PDF itself) or "list".
 * [extra] and [contentExtra] keep fields this version does not know, so newer writers are never damaged.
 */
data class Annotation(
    val id: String,
    val doc: String,
    val kind: String,
    val visibility: String = "semantic",
    val anchor: Anchor? = null,
    /** paragraph | heading:1..6 | quote | item */
    val role: String = "paragraph",
    /** The user's comment, Markdown. */
    val note: String = "",
    val tags: List<String> = emptyList(),
    val title: String = "",
    val ordered: Boolean = false,
    /** For lists: "" = bullets (or numbers when [ordered]), "line" = texts side by side, "flow" = side by side with arrows, "vflow" = stacked with arrows. */
    val style: String = "",
    /** The topic note this goes into (a [TopicRecord] id); empty = the document's own note. */
    val topic: String = "",
    val items: List<ListItem> = emptyList(),
    val deleted: Boolean = false,
    val rev: Rev,
    val extra: Map<String, Any?> = emptyMap(),
    val contentExtra: Map<String, Any?> = emptyMap(),
    /** "" for a plain extract; highlight | underline | strike | squiggly for a mark (see [Marks]): also painted on the page and written into the PDF. */
    val mark: String = "",
    /** `#rrggbb` of a mark. */
    val color: String = "",
    /**
     * Where a mark stands in the PDF file: "" or "pending" = still to write, "written" = in the file, "removed" = taken out again,
     * "adopted" = the mark was imported from another app's annotation, which is still in the file as that app made it (Dokinote
     * hides it while showing the PDF and paints its own copy; the first change or delete replaces or takes out the original).
     */
    val pdf: String = "",
    /** false = a mark that stays out of the note (a strikethrough by default); it is still painted, written into the PDF and deletable. */
    val inNote: Boolean = true,
    /** Strength of a mark in percent (5..100); 0 = made before this was recorded, see [Marks.opacityOf]. */
    val opacity: Int = 0,
    /** The pages (1-based) a mark has been written to in the PDF; empty = not known (written when it was one page: its anchor's page). */
    val pdfPages: List<Int> = emptyList(),
    /**
     * Set when the mark was imported from an annotation another app made: the signature of that annotation (see
     * `ForeignMarks.sigOf` in the engine) - how Dokinote finds it again in the file. Stays after the file holds Dokinote's own
     * annotation instead; a mark with a [src] is an imported one (Settings: "Add imported annotations to notes").
     */
    val src: String = "",
) {
    /** Hash of what the user can change or see; unchanged hash = nothing to write. */
    fun contentHash(): String {
        val sb = StringBuilder()
        sb.append(kind).append('|').append(role).append('|').append(note).append('|').append(tags.joinToString(","))
        sb.append('|').append(title).append('|').append(ordered).append('|').append(style).append('|').append(topic).append('|').append(deleted)
        for (i in items) {
            sb.append('|').append(i.ref).append(':').append(i.level).append(':').append(i.note)
            if (i.marker.isNotEmpty()) sb.append(':').append(i.marker)
        }
        anchor?.let { sb.append('|').append(it.page).append(':').append(it.start).append(':').append(it.end).append(':').append(it.quote.exact) }
        anchor?.more?.forEach { sb.append('|').append(it.page).append(':').append(it.start).append(':').append(it.end) }
        anchor?.quote?.layout?.takeIf { it.isNotEmpty() }?.let { sb.append("|layout:").append(it) }
        if (mark.isNotEmpty()) sb.append("|mark:").append(mark).append(':').append(color).append(':').append(opacity)
        return Ids.sha1Hex(sb.toString())
    }

    fun next(by: String, at: String = Ids.now()): Rev = Rev(rev.n + 1, at, by)

    fun toJson(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        m["schema"] = SCHEMA_VERSION
        m["id"] = id
        m["doc"] = doc
        m["deleted"] = deleted
        m["kind"] = kind
        m["visibility"] = visibility
        anchor?.let { a ->
            val q = ArrayList<Any?>()
            for (k in 0 until a.quads.size / 8) q.add((0 until 8).map { round5(a.quads[k * 8 + it]) })
            val am = linkedMapOf<String, Any?>(
                "page" to a.page,
                "quads" to q,
                "quote" to linkedMapOf<String, Any?>("exact" to a.quote.exact, "prefix" to a.quote.prefix, "suffix" to a.quote.suffix)
                    .also { if (a.quote.layout.isNotEmpty()) it["layout"] = a.quote.layout },
                "position" to linkedMapOf("start" to a.start, "end" to a.end),
                "bbox" to a.bbox().map { round5(it) },
            )
            if (a.more.isNotEmpty()) {
                am["more"] = a.more.map { sp ->
                    val sq = ArrayList<Any?>()
                    for (k in 0 until sp.quads.size / 8) sq.add((0 until 8).map { round5(sp.quads[k * 8 + it]) })
                    linkedMapOf<String, Any?>("page" to sp.page, "quads" to sq, "position" to linkedMapOf("start" to sp.start, "end" to sp.end))
                }
            }
            m["anchor"] = am
        }
        val c = LinkedHashMap<String, Any?>()
        c["markdown"] = note
        c["role"] = role
        c["tags"] = tags
        for ((k, v) in contentExtra) c[k] = v
        m["content"] = c
        if (kind == "list") {
            m["title"] = title
            m["ordered"] = ordered
            if (style.isNotEmpty()) m["style"] = style
            m["items"] = items.map { i ->
                linkedMapOf<String, Any?>("ref" to i.ref, "level" to i.level, "note" to i.note).also { if (i.marker.isNotEmpty()) it["marker"] = i.marker }
            }
        }
        if (topic.isNotEmpty()) m["topic"] = topic
        if (mark.isNotEmpty()) {
            val mk = linkedMapOf<String, Any?>("type" to mark, "color" to color, "pdf" to pdf)
            if (!inNote) mk["note"] = false
            if (opacity > 0) mk["opacity"] = opacity
            if (pdfPages.isNotEmpty()) mk["pages"] = pdfPages
            if (src.isNotEmpty()) mk["src"] = src
            m["mark"] = mk
        }
        m["rev"] = linkedMapOf("n" to rev.n, "at" to rev.at, "by" to rev.by)
        for ((k, v) in extra) m[k] = v
        return m
    }

    fun toJsonText(): String = Json.write(toJson())

    companion object {
        private val known = setOf(
            "schema", "id", "doc", "deleted", "kind", "visibility", "anchor", "content", "title", "ordered", "style", "topic", "items", "rev", "mark",
        )

        private fun round5(f: Float): Double = (f * 100000.0).roundToLong() / 100000.0

        @Suppress("UNCHECKED_CAST")
        fun fromJson(m: Map<String, Any?>): Annotation {
            fun str(v: Any?, d: String = ""): String = v as? String ?: d
            fun int(v: Any?, d: Int = 0): Int = (v as? Number)?.toInt() ?: d
            val id = str(m["id"]).ifEmpty { throw Json.JsonException("Annotation without id") }
            val a = (m["anchor"] as? Map<String, Any?>)?.let { am ->
                val quads = (am["quads"] as? List<Any?>).orEmpty().flatMap { q ->
                    (q as? List<Any?>).orEmpty().map { (it as? Number)?.toFloat() ?: 0f }
                }
                val q = am["quote"] as? Map<String, Any?>
                val pos = am["position"] as? Map<String, Any?>
                val more = (am["more"] as? List<Any?>).orEmpty().mapNotNull { e ->
                    val sm = e as? Map<String, Any?> ?: return@mapNotNull null
                    val sq = (sm["quads"] as? List<Any?>).orEmpty().flatMap { qq ->
                        (qq as? List<Any?>).orEmpty().map { (it as? Number)?.toFloat() ?: 0f }
                    }
                    val sp = sm["position"] as? Map<String, Any?>
                    Span(int(sm["page"], 1), sq.toFloatArray(), int(sp?.get("start")), int(sp?.get("end")))
                }
                Anchor(
                    int(am["page"], 1), quads.toFloatArray(),
                    Quote(str(q?.get("exact")), str(q?.get("prefix")), str(q?.get("suffix")), str(q?.get("layout"))),
                    int(pos?.get("start")), int(pos?.get("end")), more,
                )
            }
            val content = m["content"] as? Map<String, Any?> ?: emptyMap()
            val r = m["rev"] as? Map<String, Any?>
            val mk = m["mark"] as? Map<String, Any?>
            return Annotation(
                id = id,
                doc = str(m["doc"]),
                kind = str(m["kind"], "extract"),
                visibility = str(m["visibility"], "semantic"),
                anchor = a,
                role = str(content["role"], "paragraph"),
                note = str(content["markdown"]),
                tags = (content["tags"] as? List<Any?>).orEmpty().mapNotNull { it as? String },
                title = str(m["title"]),
                ordered = m["ordered"] as? Boolean ?: false,
                style = str(m["style"]),
                topic = str(m["topic"]),
                items = (m["items"] as? List<Any?>).orEmpty().mapNotNull { e ->
                    val im = e as? Map<String, Any?> ?: return@mapNotNull null
                    ListItem(str(im["ref"]), int(im["level"]), str(im["note"]), str(im["marker"]))
                },
                deleted = m["deleted"] as? Boolean ?: false,
                rev = Rev(int(r?.get("n"), 1), str(r?.get("at")), str(r?.get("by"))),
                extra = m.filterKeys { it !in known },
                contentExtra = content.filterKeys { it != "markdown" && it != "role" && it != "tags" },
                mark = str(mk?.get("type")),
                color = str(mk?.get("color")),
                pdf = str(mk?.get("pdf")),
                inNote = mk?.get("note") as? Boolean ?: true,
                opacity = int(mk?.get("opacity")),
                pdfPages = (mk?.get("pages") as? List<Any?>).orEmpty().mapNotNull { (it as? Number)?.toInt() },
                src = str(mk?.get("src")),
            )
        }

        fun fromJsonText(text: String): Annotation = fromJson(Json.parseObject(text))
    }
}

/** What the vault knows about one PDF. [note] is the companion note's path relative to the vault root. */
data class DocRecord(
    val id: String,
    val title: String,
    val fingerprint: String,
    val pages: Int,
    val paths: List<String> = emptyList(),
    val note: String = "",
    val createdAt: String = Ids.now(),
    val extra: Map<String, Any?> = emptyMap(),
    /** The user switched notes off for this PDF: no Extract button, nothing is written to the vault. */
    val noNotes: Boolean = false,
    /** Block order of this PDF's own note as the user last arranged it in the app (annotation ids); empty = never arranged. */
    val order: List<String> = emptyList(),
) {
    fun toJson(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        m["schema"] = SCHEMA_VERSION
        m["id"] = id
        m["title"] = title
        m["fingerprint"] = fingerprint
        m["pages"] = pages
        m["paths"] = paths
        m["note"] = note
        m["createdAt"] = createdAt
        if (noNotes) m["noNotes"] = true
        if (order.isNotEmpty()) m["order"] = order
        for ((k, v) in extra) m[k] = v
        return m
    }

    fun toJsonText(): String = Json.write(toJson())

    companion object {
        private val known = setOf("schema", "id", "title", "fingerprint", "pages", "paths", "note", "createdAt", "noNotes", "order")

        @Suppress("UNCHECKED_CAST")
        fun fromJson(m: Map<String, Any?>): DocRecord = DocRecord(
            id = (m["id"] as? String)?.ifEmpty { null } ?: throw Json.JsonException("Document without id"),
            title = m["title"] as? String ?: "",
            fingerprint = m["fingerprint"] as? String ?: "",
            pages = (m["pages"] as? Number)?.toInt() ?: 0,
            paths = (m["paths"] as? List<Any?>).orEmpty().mapNotNull { it as? String },
            note = m["note"] as? String ?: "",
            createdAt = m["createdAt"] as? String ?: "",
            noNotes = m["noNotes"] as? Boolean ?: false,
            order = (m["order"] as? List<Any?>).orEmpty().mapNotNull { it as? String },
            extra = m.filterKeys { it !in known },
        )

        fun fromJsonText(text: String): DocRecord = fromJson(Json.parseObject(text))
    }
}

/**
 * A note that collects extracts from several PDFs (a topic studied in three textbooks). [file] is its path relative to
 * the vault root, chosen when the note is first written. Extracts join it through [Annotation.topic].
 */
data class TopicRecord(
    val id: String,
    val title: String,
    val file: String = "",
    val createdAt: String = Ids.now(),
    val extra: Map<String, Any?> = emptyMap(),
    /** Block order of the note as the user last arranged it in the app (annotation ids of every PDF); empty = never arranged. */
    val order: List<String> = emptyList(),
) {
    fun toJson(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        m["schema"] = SCHEMA_VERSION
        m["id"] = id
        m["title"] = title
        m["file"] = file
        m["createdAt"] = createdAt
        if (order.isNotEmpty()) m["order"] = order
        for ((k, v) in extra) m[k] = v
        return m
    }

    fun toJsonText(): String = Json.write(toJson())

    companion object {
        private val known = setOf("schema", "id", "title", "file", "createdAt", "order")

        fun fromJson(m: Map<String, Any?>) = TopicRecord(
            id = (m["id"] as? String)?.takeIf { it.isNotEmpty() } ?: throw Json.JsonException("Topic without id"),
            title = m["title"] as? String ?: "",
            file = m["file"] as? String ?: "",
            createdAt = m["createdAt"] as? String ?: "",
            extra = m.filterKeys { it !in known },
            order = (m["order"] as? List<*>).orEmpty().mapNotNull { it as? String },
        )
    }
}
