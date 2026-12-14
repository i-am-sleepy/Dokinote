package app.dokinote.annot

/**
 * The Markdown projection of extracts and lists (design section 8). Each record is one managed block:
 *
 *     %% dk:begin id=<annId> rev=<n> h=<hash of the body> p=<page> o=<text offset> %%
 *     ...body...
 *     (blank line)
 *     %% dk:end %%
 *
 * Text outside blocks is never touched. A block whose body no longer matches its stored hash was edited by the user and
 * is left alone ([Outcome.CONFLICT]). New blocks go in reading order (page, text offset).
 */
object NoteMarkdown {
    enum class Outcome { INSERTED, REPLACED, UNCHANGED, CONFLICT }

    class Rendered(val id: String, val rev: Int, val page: Int, val offset: Int, val body: String) {
        val hash: String get() = bodyHash(body)
        val full: String
            // The blank line before the end marker matters: with the marker on the very next line Obsidian no longer treats
            // the trailing `^dk-...` as a block id and shows it as text (seen on the phone, 2026-12-03).
            get() = "%% dk:begin id=$id rev=$rev h=$hash p=$page o=$offset %%\n$body\n\n%% dk:end %%"
    }

    class Block(
        val id: String, val rev: Int, val hash: String, val page: Int, val offset: Int,
        /** Character range of the whole block, both marker lines included. */
        val start: Int, val end: Int, val body: String,
    )

    class Upsert(val text: String, val outcome: Outcome)

    fun bodyHash(body: String): String = Ids.sha1Hex(normalise(body)).take(8)

    private fun normalise(body: String) = body.replace("\r\n", "\n").trim('\n', ' ')

    fun link(docId: String, page: Int, annId: String) = "dokinote://open?doc=$docId&page=$page&ann=$annId"

    // ------------------------------------------------------------------ escaping

    /** Makes extracted text safe to put in Markdown: no accidental emphasis, tags, math, lists or comments. */
    fun escape(text: String): String = escapeAt(text, true, ' ', ' ')

    /**
     * [escape] for a piece of a longer text: [atLineStart] is false when the piece continues a line (no list or quote
     * escaping on its first line), [before] / [after] are the characters next to it.
     */
    private fun escapeAt(text: String, atLineStart: Boolean, before: Char, after: Char): String {
        val sb = StringBuilder(text.length + 8)
        for (i in text.indices) {
            val c = text[i]
            val next = if (i + 1 < text.length) text[i + 1] else after
            val prev = if (i > 0) text[i - 1] else before
            when {
                c == '\\' || c == '*' || c == '_' || c == '`' || c == '[' || c == ']' || c == '<' || c == '$' || c == '~' || c == '|' ->
                    sb.append('\\').append(c)
                c == '#' && !next.isWhitespace() -> sb.append("\\#")
                c == '=' && (next == '=' || prev == '=') -> sb.append("\\=")
                c == '%' && (next == '%' || prev == '%') -> sb.append("\\%")
                else -> sb.append(c)
            }
        }
        return sb.toString().lines().mapIndexed { n, line ->
            val t = line.trimStart()
            when {
                n == 0 && !atLineStart -> line
                t.startsWith(">") -> "\\$t"
                t.startsWith("-") || t.startsWith("+") -> "\\$t"
                t.startsWith("#") && t.dropWhile { it == '#' }.let { it.isEmpty() || it[0].isWhitespace() } -> "\\$t" // a heading
                else -> {
                    val digits = t.takeWhile { it in '0'..'9' }
                    if (digits.isNotEmpty() && digits.length < t.length && (t[digits.length] == '.' || t[digits.length] == ')'))
                        digits + "\\" + t.substring(digits.length)
                    else t
                }
            }
        }.joinToString("\n")
    }

    private fun oneLine(text: String) = text.replace(Regex("\\s+"), " ").trim()

    private enum class Fit { RAW, TRIMMED, FLAT }

    /** Outermost first: a squiggly mark is inline code, which shows its text as it is, so it can only be the innermost. */
    private val NEST = listOf(Marks.HIGHLIGHT, Marks.STRIKE, Marks.UNDERLINE, Marks.SQUIGGLY)

    private fun opener(type: String) = when (type) { Marks.HIGHLIGHT -> "=="; Marks.STRIKE -> "~~"; else -> "<u>" }

    private fun closer(type: String) = when (type) { Marks.HIGHLIGHT -> "=="; Marks.STRIKE -> "~~"; else -> "</u>" }

    private fun tag(type: String) = when (type) { Marks.HIGHLIGHT -> "mark"; Marks.STRIKE -> "s"; Marks.SQUIGGLY -> "code"; else -> "u" }

    /**
     * Text inside HTML tags: Obsidian does not read Markdown there while editing (backslashes would show), so the characters
     * that mean something to HTML or Markdown are written as entities, which look the same in every view.
     */
    private fun htmlText(text: String): String {
        val sb = StringBuilder(text.length + 8)
        for ((i, c) in text.withIndex()) {
            val twin = (i > 0 && text[i - 1] == c) || (i + 1 < text.length && text[i + 1] == c)
            when {
                c == '&' -> sb.append("&amp;")
                c == '<' -> sb.append("&lt;")
                c == '>' -> sb.append("&gt;")
                c in "\\*_`[]$~|" || ((c == '=' || c == '%') && twin) -> sb.append("&#").append(c.code).append(';')
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private class Chunk(var text: String, val act: List<String>)

    private fun lineIsBlank(sb: CharSequence): Boolean {
        var i = sb.length - 1
        while (i >= 0 && sb[i] != '\n') {
            if (!sb[i].isWhitespace()) return false
            i--
        }
        return true
    }

    private fun touchesHighlight(open: List<String>, next: List<String>): Boolean {
        var k = 0
        while (k < open.size && k < next.size && open[k] == next[k]) k++
        return open.drop(k).any { it == Marks.HIGHLIGHT } || next.drop(k).any { it == Marks.HIGHLIGHT }
    }

    /**
     * The text of [a] as Markdown: escaped, with the marks that lie inside it ([Merge.pieces] of [all]) shown as their
     * Obsidian twin. [fit] is how the surrounding block wants it: as it is, trimmed, or on one line.
     */
    private fun textOf(a: Annotation, all: Collection<Annotation>, fit: Fit): String {
        val pieces = if (all.isEmpty()) emptyList() else Merge.pieces(a, all)
        return inline(a.anchor?.quote?.exact.orEmpty(), pieces, fit)
    }

    private fun plain(text: String, fit: Fit) = when (fit) {
        Fit.RAW -> escape(text)
        Fit.TRIMMED -> escape(text.trim())
        Fit.FLAT -> escape(oneLine(text))
    }

    /**
     * [text] with [pieces] (marks, in it, possibly overlapping) shown as their Obsidian twins. Overlapping marks nest, marks of
     * one kind that overlap or touch run together as one, and the spaces at the ends of a marked stretch are put outside it.
     */
    private fun inline(text: String, pieces: List<Merge.Piece>, fit: Fit): String {
        if (pieces.isEmpty()) return plain(text, fit)
        val lead = text.length - text.trimStart().length
        val body = text.trim()
        // the stretches of each kind (a `%%` in squiggly text would read as an Obsidian comment, so that text takes the underline)
        val byType = HashMap<String, MutableList<IntArray>>()
        for (p in pieces) {
            val from = (p.from - lead).coerceIn(0, body.length)
            val to = (p.to - lead).coerceIn(from, body.length)
            if (to <= from) continue
            val type = if (p.type == Marks.SQUIGGLY && "%%" in body.substring(from, to)) Marks.UNDERLINE else p.type
            if (type in NEST) byType.getOrPut(type) { ArrayList() }.add(intArrayOf(from, to))
        }
        if (byType.isEmpty()) return plain(text, fit)
        val runs = HashMap<String, List<IntArray>>()
        val cuts = sortedSetOf(0, body.length)
        for ((type, list) in byType) {
            list.sortBy { it[0] }
            val merged = ArrayList<IntArray>()
            for (iv in list) {
                val last = merged.lastOrNull()
                if (last != null && iv[0] <= last[1]) last[1] = maxOf(last[1], iv[1]) else merged.add(iv.copyOf())
            }
            runs[type] = merged
            for (iv in merged) {
                cuts.add(iv[0])
                cuts.add(iv[1])
            }
        }
        // pieces of text between two cuts, each with the kinds that cover it
        val ws = Regex("\\s+")
        val chunks = ArrayList<Chunk>()
        var carry = ""
        val edges = cuts.toList()
        for (i in 0 until edges.size - 1) {
            val from = edges[i]
            val to = edges[i + 1]
            val act = NEST.filter { t -> runs[t]?.any { it[0] <= from && to <= it[1] } == true }
            var t = body.substring(from, to)
            if (fit == Fit.FLAT || act.isNotEmpty()) t = t.replace(ws, " ")
            if (act.isNotEmpty() && t.isBlank()) { // a mark over only a space: the space joins its neighbour
                if (chunks.isEmpty()) carry += t else chunks.last().text += t
                continue
            }
            val last = chunks.lastOrNull()
            if (last != null && last.act == act) last.text += t else chunks.add(Chunk(carry + t, act))
            carry = ""
        }
        if (chunks.isEmpty()) return plain(text, fit)
        // Two kinds on the same words: `==<u>x</u>==` shows only one of the two while editing in Obsidian (seen on the phone),
        // so then every mark of this text is written as HTML, which nests properly.
        if (chunks.any { it.act.size > 1 }) return asHtml(chunks)
        val sb = StringBuilder()
        val open = ArrayList<String>()
        var pending = "" // spaces that ended a marked stretch: they go after the marks that close there
        for ((i, chunk) in chunks.withIndex()) {
            val act = chunk.act
            val leaf = act.lastOrNull() == Marks.SQUIGGLY
            val wrap = if (leaf) act.dropLast(1) else act
            val core = if (act.isEmpty()) chunk.text else chunk.text.trim()
            val head = if (act.isEmpty()) "" else chunk.text.substring(0, chunk.text.length - chunk.text.trimStart().length)
            val tail = if (act.isEmpty()) "" else chunk.text.substring(chunk.text.trimEnd().length)
            var k = 0
            while (k < open.size && k < wrap.size && open[k] == wrap[k]) k++
            while (open.size > k) sb.append(closer(open.removeAt(open.size - 1)))
            sb.append(pending).append(head)
            for (j in k until wrap.size) {
                sb.append(opener(wrap[j]))
                open.add(wrap[j])
            }
            if (leaf) {
                sb.append(Marks.markdown(Marks.SQUIGGLY, core) { escapeAt(it, false, ' ', ' ') })
            } else {
                val before = if (sb.isNotEmpty() && sb[sb.length - 1] == '=') '=' else ' '
                val after = if (touchesHighlight(open, if (i + 1 < chunks.size) chunks[i + 1].act.filter { it != Marks.SQUIGGLY } else emptyList())) '=' else ' '
                sb.append(escapeAt(core, lineIsBlank(sb), before, after))
            }
            pending = tail
        }
        while (open.isNotEmpty()) sb.append(closer(open.removeAt(open.size - 1)))
        sb.append(pending)
        return sb.toString()
    }

    /** [chunks] with their marks as nested HTML tags; the text between marks stays Markdown. */
    private fun asHtml(chunks: List<Chunk>): String {
        val sb = StringBuilder()
        val open = ArrayList<String>()
        var pending = ""
        for (chunk in chunks) {
            val act = chunk.act
            val core = if (act.isEmpty()) chunk.text else chunk.text.trim()
            val head = if (act.isEmpty()) "" else chunk.text.substring(0, chunk.text.length - chunk.text.trimStart().length)
            val tail = if (act.isEmpty()) "" else chunk.text.substring(chunk.text.trimEnd().length)
            var k = 0
            while (k < open.size && k < act.size && open[k] == act[k]) k++
            while (open.size > k) sb.append("</").append(tag(open.removeAt(open.size - 1))).append('>')
            sb.append(pending).append(head)
            for (j in k until act.size) {
                sb.append('<').append(tag(act[j])).append('>')
                open.add(act[j])
            }
            sb.append(
                when {
                    // the code box paints over a highlight around it, so a highlight is repeated inside the box
                    act.lastOrNull() == Marks.SQUIGGLY && Marks.HIGHLIGHT in act -> "<mark>" + htmlText(core) + "</mark>"
                    act.isNotEmpty() -> htmlText(core)
                    else -> escapeAt(core, lineIsBlank(sb), ' ', ' ')
                }
            )
            pending = tail
        }
        while (open.isNotEmpty()) sb.append("</").append(tag(open.removeAt(open.size - 1))).append('>')
        sb.append(pending)
        return sb.toString()
    }

    // ------------------------------------------------------------------ rendering

    private fun pageOf(a: Annotation) = a.anchor?.page ?: 1

    /** "3", or "3–4" for a passage over a page break: the label of the page link. */
    private fun pagesOf(a: Annotation) = a.anchor?.pages ?: "1"

    private fun blockId(a: Annotation) = "^dk-" + Ids.short(a.id)

    /**
     * The Markdown of an extract that is a list as printed ([Quote.layout], see [ListShape]): a list line for each item, nested by
     * level, with the marks that lie in it shown in the item they touch (never over the marker). Null when there is no layout or it
     * does not fit the text.
     */
    private fun listLines(a: Annotation, all: Collection<Annotation>, shared: List<Merge.Piece>? = null): String? {
        val q = a.anchor?.quote ?: return null
        if (q.layout.isBlank()) return null
        val rows = q.layout.split('\n')
        val levels = rows.map { r -> r.takeWhile { it == '\t' }.length }
        val texts = rows.mapIndexed { i, r -> r.substring(levels[i]) }
        if (texts.joinToString(" ") != q.exact) return null
        val pieces = shared ?: if (a.mark in Marks.types) listOf(Merge.Piece(a.id, 0, q.exact.length, a.mark)) else Merge.pieces(a, all)
        val out = StringBuilder()
        var pos = 0
        var previous = -1 // level of the item above, -1 after a plain line
        for ((i, t) in texts.withIndex()) {
            val start = pos
            pos += t.length + 1
            val m = ListShape.markerOf(t)
            val skip = m?.length?.coerceAtMost(t.length) ?: 0
            val local = pieces.mapNotNull { p ->
                val from = maxOf(p.from, start + skip)
                val to = minOf(p.to, start + t.length)
                if (to > from) Merge.Piece(p.id, from - start - skip, to - start - skip, p.type) else null
            }
            val shown = inline(t.substring(skip), local, Fit.FLAT)
            if (m == null && previous >= 0 && (i + 1 until texts.size).any { ListShape.markerOf(texts[it]) != null }) {
                // A line that is no item in the middle of the list (a running header, a remark): it stays under the item
                // above, because a paragraph here would cut the list and flatten what follows.
                out.append('\n').append("    ".repeat(previous + 1)).append(shown)
            } else if (m == null) { // before or after the list: a paragraph of its own
                if (out.isNotEmpty()) out.append("\n\n")
                out.append(shown)
                previous = -1
            } else {
                // Never jump two levels at once: Markdown would turn the item into a code block.
                val level = levels[i].coerceIn(0, previous + 1)
                if (out.isNotEmpty()) out.append(if (previous < 0) "\n\n" else "\n") // a list needs a blank line after a paragraph
                previous = level
                val marker = when (m.kind) {
                    ListShape.Kind.ORDERED -> "${m.number}. "
                    ListShape.Kind.BULLET -> "- "
                    ListShape.Kind.OTHER -> "- ${escape(m.text)} "
                }
                out.append("    ".repeat(level)).append(marker).append(shown)
            }
        }
        return out.toString()
    }

    /** [all] are the document's records: marks inside this extract are shown in its text (see [Merge]). */
    fun renderExtract(a: Annotation, all: Collection<Annotation> = emptyList()): Rendered {
        val anchor = a.anchor
        val text = anchor?.quote?.exact.orEmpty()
        val page = pageOf(a)
        val link = "[p.${anchor?.pages ?: page}](${link(a.doc, page, a.id)})"
        val role = a.role
        if (a.mark in Marks.types && all.isNotEmpty()) { // the head of marks that share text: one block for all of them
            val group = Merge.groupOf(a, all)
            if (group != null && group.head.id == a.id) {
                val rev = group.members.maxOf { it.rev.n }
                // a member that covers all of the combined text and is a printed list keeps its lines
                val list = group.members.firstOrNull { it.anchor?.quote?.exact == group.text && !it.anchor.quote.layout.isBlank() }
                val lines = list?.let { listLines(it, all, group.pieces) }
                val body = if (lines != null) "$lines\n\n$link ${blockId(a)}" else "${inline(group.text, group.pieces, Fit.FLAT)} $link ${blockId(a)}"
                return Rendered(a.id, rev, page, anchor?.start ?: 0, body)
            }
        }
        val body = when {
            role == "quote" -> {
                val sb = StringBuilder("> [!quote] $link")
                for (line in textOf(a, all, Fit.RAW).lines()) sb.append(if (line.isBlank()) "\n>" else "\n> $line")
                if (a.note.isNotBlank()) {
                    sb.append("\n>")
                    for (line in a.note.trim().lines()) sb.append(if (line.isBlank()) "\n>" else "\n> $line")
                }
                sb.append("\n\n").append(blockId(a))
                sb.toString()
            }
            role.startsWith("heading:") -> {
                val level = (role.substringAfter(':').toIntOrNull() ?: 2).coerceIn(1, 6)
                val sb = StringBuilder("#".repeat(level)).append(' ').append(textOf(a, all, Fit.FLAT)).append("\n").append(link)
                if (a.note.isNotBlank()) sb.append("\n\n").append(a.note.trim())
                sb.toString()
            }
            else -> { // paragraph (and an item shown on its own); a mark carries the Markdown twin of its PDF mark
                val lines = if (role == "paragraph") listLines(a, all) else null
                val shown = when {
                    lines != null -> lines + "\n"
                    a.mark in Marks.types -> Marks.markdown(a.mark, oneLine(text), ::escape)
                    else -> textOf(a, all, Fit.TRIMMED)
                }
                val sb = StringBuilder(shown).append(if (lines != null) "\n" else " ").append(link)
                if (a.note.isBlank()) sb.append(' ').append(blockId(a))
                else sb.append("\n\n").append(a.note.trim()).append(' ').append(blockId(a))
                sb.toString()
            }
        }
        return Rendered(a.id, a.rev.n, page, anchor?.start ?: 0, body)
    }

    /** [sources] maps an extract id to its record; an item whose source is missing is written as a placeholder. */
    fun renderList(list: Annotation, sources: Map<String, Annotation>): Rendered {
        if (list.style == "line" || list.style == "flow" || list.style == "vflow") return renderChain(list, sources)
        val sb = StringBuilder()
        if (list.title.isNotBlank()) sb.append("**").append(escape(oneLine(list.title))).append("**\n\n")
        var previous = -1
        var n = 0
        val count = IntArray(16) // numbering of the items that have no printed label, per level
        var firstPage = Int.MAX_VALUE
        var firstOffset = 0
        for (item in list.items) {
            val src = sources[item.ref]
            // Never jump two levels at once: Markdown would turn the item into a code block.
            val level = item.level.coerceIn(0, previous + 1).coerceAtLeast(0)
            previous = level
            val indent = "    ".repeat(level)
            val slot = level.coerceAtMost(count.size - 1)
            for (deeper in slot + 1 until count.size) count[deeper] = 0
            val printed = if (item.marker.isEmpty()) null else ListShape.markerOf(item.marker + " ")
            val marker = when {
                printed == null -> if (list.ordered) "${++count[slot]}. " else "- "
                printed.kind == ListShape.Kind.ORDERED -> "${printed.number}. ".also { count[slot] = printed.number }
                printed.kind == ListShape.Kind.BULLET -> "- "
                else -> "- ${escape(item.marker)} " // "II.", "a)": Markdown has no such numbers, the label stays as text
            }
            if (n > 0) sb.append('\n')
            n++
            val anchor = src?.anchor
            if (anchor != null && (anchor.page < firstPage || (anchor.page == firstPage && anchor.start < firstOffset))) {
                firstPage = anchor.page
                firstOffset = anchor.start
            }
            val text = if (src == null) "(source missing)" else textOf(src, sources.values, Fit.FLAT)
            val id = "^dk-" + Ids.short(item.ref)
            val link = if (src != null) " [p.${pagesOf(src)}](${link(src.doc, pageOf(src), src.id)})" else ""
            sb.append(indent).append(marker).append(text).append(link)
            if (item.note.isBlank()) sb.append(' ').append(id)
            else sb.append('\n').append(indent).append(" ".repeat(marker.length)).append(item.note.trim().replace("\n", " ")).append(' ').append(id)
        }
        if (n == 0) sb.append("*(empty list)*")
        return Rendered(list.id, list.rev.n, if (firstPage == Int.MAX_VALUE) 0 else firstPage, firstOffset, sb.toString())
    }

    /**
     * A line or flow: the items one after another in the order they were added, side by side ("line": a gap, "flow": an
     * arrow) or stacked with arrows ("vflow"). Only the first text carries the page link, to keep the note small.
     */
    private fun renderChain(list: Annotation, sources: Map<String, Annotation>): Rendered {
        val sb = StringBuilder()
        if (list.title.isNotBlank()) sb.append("**").append(escape(oneLine(list.title))).append("**\n\n")
        val sep = when (list.style) {
            "flow" -> " \u2192 "
            "vflow" -> "  \n\u2193  \n" // two trailing spaces = hard line break
            else -> " &emsp; "
        }
        var firstPage = Int.MAX_VALUE
        var firstOffset = 0
        var n = 0
        for (item in list.items) {
            val src = sources[item.ref]
            val anchor = src?.anchor
            if (anchor != null && (anchor.page < firstPage || (anchor.page == firstPage && anchor.start < firstOffset))) {
                firstPage = anchor.page
                firstOffset = anchor.start
            }
            if (n > 0) sb.append(sep)
            sb.append(if (src == null) "(source missing)" else textOf(src, sources.values, Fit.FLAT))
            if (n == 0 && src != null) sb.append(" [p.${pagesOf(src)}](${link(src.doc, pageOf(src), src.id)})")
            if (item.note.isNotBlank()) sb.append(" (").append(item.note.trim().replace("\n", " ")).append(')')
            n++
        }
        if (n == 0) sb.append("*(empty list)*") else sb.append(" ^dk-").append(Ids.short(list.id))
        return Rendered(list.id, list.rev.n, if (firstPage == Int.MAX_VALUE) 0 else firstPage, firstOffset, sb.toString())
    }

    // ------------------------------------------------------------------ parsing and merging

    private val begin = Regex("^%% dk:begin (.*) %%\\s*$")
    private const val END = "%% dk:end %%"

    fun parseBlocks(note: String): List<Block> {
        val out = ArrayList<Block>()
        var pos = 0
        var open: Map<String, String>? = null
        var openStart = 0
        var bodyStart = 0
        while (pos <= note.length) {
            var eol = note.indexOf('\n', pos)
            if (eol < 0) eol = note.length
            val line = note.substring(pos, eol).trimEnd('\r')
            if (open == null) {
                val m = begin.matchEntire(line)
                if (m != null) {
                    open = m.groupValues[1].split(' ').filter { it.contains('=') }
                        .associate { it.substringBefore('=') to it.substringAfter('=') }
                    openStart = pos
                    bodyStart = minOf(eol + 1, note.length)
                }
            } else if (line.trimEnd() == END) {
                val o = open
                val id = o["id"]
                if (id != null) {
                    val body = note.substring(minOf(bodyStart, pos), pos).replace("\r\n", "\n").trimEnd('\n')
                    out.add(
                        Block(
                            id, o["rev"]?.toIntOrNull() ?: 0, o["h"] ?: "", o["p"]?.toIntOrNull() ?: 0,
                            o["o"]?.toIntOrNull() ?: 0, openStart, pos + line.length, body,
                        )
                    )
                }
                open = null
            }
            pos = eol + 1
        }
        return out
    }

    /**
     * Adds the blank line before every end marker that lacks one (notes written before 2026-12-03 show `^dk-...` ids in
     * Obsidian). Only whitespace after a block's last line changes, so hashes and edited blocks are unaffected.
     */
    fun normaliseLayout(note: String): String {
        var text = note
        for (b in parseBlocks(note).asReversed()) {
            val s = text.lastIndexOf('\n', b.end - 1) + 1 // start of the end-marker line
            if (s <= b.start) continue
            if (!text.substring(b.start, s).replace("\r", "").endsWith("\n\n")) {
                val nl = if (s >= 2 && text[s - 2] == '\r') "\r\n" else "\n"
                text = text.substring(0, s) + nl + text.substring(s)
            }
        }
        return text
    }

    /** A new note for a document: frontmatter that names the document, then the title. */
    fun newNote(title: String, docId: String, pdfName: String): String {
        val name = pdfName.replace("\\", "\\\\").replace("\"", "\\\"")
        return "---\ndk-doc: $docId\npdf: \"$name\"\n---\n# ${oneLine(title)}\n"
    }

    /** A new topic note: frontmatter that names the topic, then the title. */
    fun newTopicNote(title: String, topicId: String): String = "---\ndk-note: $topicId\n---\n# ${oneLine(title)}\n"

    /**
     * Writes the block into the note: replaced in place when it is already there, otherwise inserted in reading order
     * (page, offset), or, with [append], after the last block (in the order extracted, for topic notes).
     */
    fun upsert(note: String, r: Rendered, append: Boolean = false): Upsert {
        val blocks = parseBlocks(note)
        val existing = blocks.firstOrNull { it.id == r.id }
        if (existing != null) {
            if (bodyHash(existing.body) != existing.hash) return Upsert(note, Outcome.CONFLICT)
            // Identical text (line endings aside), so a block in the older layout (no blank line before the end marker) is rewritten too.
            if (note.substring(existing.start, existing.end).replace("\r\n", "\n") == r.full) return Upsert(note, Outcome.UNCHANGED)
            return Upsert(note.substring(0, existing.start) + r.full + note.substring(existing.end), Outcome.REPLACED)
        }
        if (append) {
            val last = blocks.lastOrNull()
            if (last != null) return Upsert(note.substring(0, last.end) + "\n\n" + r.full + note.substring(last.end), Outcome.INSERTED)
        }
        val next = if (append) null else blocks.firstOrNull { it.page > r.page || (it.page == r.page && it.offset > r.offset) }
        if (next != null) {
            return Upsert(note.substring(0, next.start) + r.full + "\n\n" + note.substring(next.start), Outcome.INSERTED)
        }
        val head = note.trimEnd('\n', '\r', ' ')
        return Upsert(head + "\n\n" + r.full + "\n", Outcome.INSERTED)
    }

    // ------------------------------------------------------------------ arranging

    /**
     * Rearranges the managed blocks to follow [ids] (ids not in the note are ignored, blocks not listed keep their relative
     * order after the listed ones). A block travels with the free text written below it, up to the next block, so a comment
     * typed under an extract stays with it; the text above the first block (frontmatter, title, intro) stays on top.
     * The note is returned unchanged when the order already matches or when block ids repeat (not safe to rearrange).
     */
    fun reorder(note: String, ids: List<String>): String {
        val blocks = parseBlocks(note)
        if (blocks.size < 2) return note
        val present = blocks.map { it.id }
        if (present.toSet().size != present.size) return note
        val listed = ids.filter { it in present }.distinct()
        val rest = present.filter { it !in listed }
        val full = listed + rest
        if (full == present) return note
        val chunk = HashMap<String, String>()
        for ((k, b) in blocks.withIndex()) {
            val end = if (k + 1 < blocks.size) blocks[k + 1].start else note.length
            chunk[b.id] = note.substring(b.start, end).trimEnd('\n', '\r')
        }
        val sb = StringBuilder()
        val head = note.substring(0, blocks[0].start).trimEnd('\n', '\r')
        if (head.isNotEmpty()) sb.append(head).append("\n\n")
        for ((k, id) in full.withIndex()) {
            sb.append(chunk.getValue(id))
            sb.append(if (k == full.size - 1) "\n" else "\n\n")
        }
        return sb.toString()
    }

    private val docLink = Regex("dokinote://open\\?doc=([^&)\\s]+)")

    /** The document a block's page link points to, or null (a block without a link). */
    fun docOf(body: String): String? = docLink.find(body)?.groupValues?.get(1)

    /** A short plain-text look at a block for lists: no block id, no callout marker, links reduced to their label. */
    fun preview(body: String): String = body.replace("\r\n", "\n").lines()
        .joinToString("\n") { it.removePrefix("> ").removePrefix(">").removePrefix("[!quote] ") }
        .replace(Regex("\\[([^\\]]*)]\\(dokinote://[^)]*\\)"), "[$1]")
        .replace(Regex("</?(mark|u|s|code)(\\s[^>]*)?>"), "")
        .replace(Regex("&#(\\d{1,5});")) { it.groupValues[1].toInt().toChar().toString() }
        .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
        .replace(Regex("\\s*\\^dk-[A-Za-z0-9]+\\s*$"), "")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

    /**
     * Keeps the text of the block of [id] but cuts it from the PDF: its page link becomes plain "p.N (page removed)", and the
     * block stays as a left-over (its hash is rewritten so it does not count as edited by the user). Null when the block is
     * missing or the user edited it (their edit is not touched).
     */
    fun detach(note: String, id: String): String? {
        val b = parseBlocks(note).firstOrNull { it.id == id } ?: return null
        if (bodyHash(b.body) != b.hash) return null
        val body = b.body.replace(Regex("\\[(p\\.[^\\]]*)]\\(dokinote://[^)]*\\)")) { "${it.groupValues[1]} (page removed)" }
        if (body == b.body) return note
        return note.substring(0, b.start) + Rendered(b.id, b.rev, b.page, b.offset, body).full + note.substring(b.end)
    }

    /**
     * Removes the block of [id] (and one blank line after it). Null when it is missing, or when the user edited it and
     * [force] is false (a deletion the user asked for in the app passes force = true and keeps a copy of the edit).
     */
    fun remove(note: String, id: String, force: Boolean = false): String? {
        val b = parseBlocks(note).firstOrNull { it.id == id } ?: return null
        if (!force && bodyHash(b.body) != b.hash) return null
        var end = b.end
        if (note.startsWith("\r\n", end)) end += 2 else if (note.startsWith("\n", end)) end += 1
        if (note.startsWith("\r\n", end)) end += 2 else if (note.startsWith("\n", end)) end += 1
        return note.substring(0, b.start) + note.substring(end)
    }
}
