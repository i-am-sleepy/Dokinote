package app.dokinote.office.lok

// Run formatting beyond bold/italic/underline (font size, colour, highlight) must reach the ORIGINAL paragraph in
// schema order and without disturbing what the user did not change.

fun check(name: String, cond: Boolean, extra: String = "") = println((if (cond) "PASS " else "FAIL ") + name + (if (extra.isNotEmpty()) "  [$extra]" else ""))

private val RPR_ORDER = listOf(
    "rStyle", "rFonts", "b", "bCs", "i", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline", "shadow", "emboss",
    "imprint", "noProof", "snapToGrid", "vanish", "webHidden", "color", "spacing", "w", "kern", "position", "sz", "szCs",
    "highlight", "u", "effect", "bdr", "shd", "fitText", "vertAlign", "rtl", "cs", "em", "lang", "eastAsianLayout", "specVanish", "oMath",
)

/** Every rPr in [xml] lists its children in schema order. */
fun inOrder(xml: String): Boolean {
    for (m in Regex("<w:rPr>(.*?)</w:rPr>").findAll(xml)) {
        val names = Regex("<w:([A-Za-z]+)[ />]").findAll(m.groupValues[1]).map { it.groupValues[1] }.toList()
        val idx = names.map { RPR_ORDER.indexOf(it) }
        if (idx.any { it < 0 }) continue
        if (idx != idx.sorted()) return false
    }
    return true
}

fun runs(xml: String): List<String> = Regex("<w:r>(.*?)</w:r>").findAll(xml).map { it.groupValues[1] }.toList()
fun text(r: String) = Regex("<w:t[^>]*>(.*?)</w:t>").find(r)?.groupValues?.get(1) ?: ""

fun main() {
    val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    val head = "<w:document xmlns:w=\"$W\" xmlns:w14=\"http://schemas.microsoft.com/office/word/2010/wordml\"><w:body>"
    val tail = "<w:sectPr><w:pgSz w:w=\"11906\"/></w:sectPr></w:body></w:document>"
    val oRp = "<w:rPr><w:rFonts w:ascii=\"Times New Roman\" w:hint=\"default\"/><w:sz w:val=\"24\"/><w:szCs w:val=\"24\"/></w:rPr>"
    val o = head + "<w:p w14:paraId=\"A1\"><w:r>$oRp<w:t>Hello world today</w:t></w:r></w:p>" + tail
    val lo = "<w:sz w:val=\"24\"/><w:szCs w:val=\"24\"/>"
    fun p(vararg parts: Pair<String, String>, pPr: String = "<w:pStyle w:val=\"Normal\"/>") =
        "<w:p><w:pPr>$pPr</w:pPr>" + parts.joinToString("") { "<w:r><w:rPr>${it.second}</w:rPr><w:t xml:space=\"preserve\">${it.first}</w:t></w:r>" } + "</w:p>"
    val b0 = head + p("Hello world today" to lo) + tail

    // 1 size of one word
    var r = DocxMerge.mergeXml(o, b0, head + p("Hello " to lo, "world" to "<w:sz w:val=\"32\"/><w:szCs w:val=\"24\"/>", " today" to lo) + tail)
    var m = r.xml ?: ""
    check("size of one word: merged", r.xml != null, r.note)
    check("size: three runs, texts", runs(m).map { text(it) } == listOf("Hello ", "world", " today"), runs(m).map { text(it) }.toString())
    check("size: middle run sz=32, szCs untouched, font kept", runs(m)[1].contains("<w:sz w:val=\"32\"/>") && runs(m)[1].contains("<w:szCs w:val=\"24\"/>") && runs(m)[1].contains("Times New Roman"))
    check("size: schema order", inOrder(m))
    check("size: other runs untouched (still sz 24)", runs(m)[0].contains("<w:sz w:val=\"24\"/>") && runs(m)[2].contains("<w:sz w:val=\"24\"/>"))

    // 2 colour, 3 highlight (as LibreOffice writes it: shd), 4 all together with bold
    r = DocxMerge.mergeXml(o, b0, head + p("Hello " to lo, "world" to "<w:color w:val=\"FF0000\"/>$lo<w:shd w:fill=\"FFFF00\" w:val=\"clear\"/>", " today" to lo) + tail)
    m = r.xml ?: ""
    check("colour + shading: merged", r.xml != null, r.note)
    val mid = runs(m).getOrElse(1) { "" }
    check("colour present", mid.contains("<w:color w:val=\"FF0000\"/>"), mid)
    check("shading present with fill and val", mid.contains("w:fill=\"FFFF00\"") && mid.contains("w:val=\"clear\""))
    check("colour+shading: schema order", inOrder(m), mid)

    r = DocxMerge.mergeXml(o, b0, head + p("Hello " to lo, "world" to "<w:b/><w:bCs/><w:color w:val=\"00AA00\"/><w:sz w:val=\"40\"/><w:szCs w:val=\"24\"/>", " today" to lo) + tail)
    m = r.xml ?: ""
    check("bold + colour + size: merged, order", r.xml != null && inOrder(m), r.note)
    check("bold + colour + size: values", runs(m).getOrElse(1) { "" }.let { it.contains("<w:b/>") && it.contains("00AA00") && it.contains("w:val=\"40\"") })

    // 5 removal of a colour that the original has
    val oC = head + "<w:p w14:paraId=\"A1\"><w:r><w:rPr><w:color w:val=\"00FF00\"/><w:sz w:val=\"24\"/></w:rPr><w:t>Hello world today</w:t></w:r></w:p>" + tail
    val b0C = head + p("Hello world today" to "<w:color w:val=\"00FF00\"/><w:sz w:val=\"24\"/>") + tail
    r = DocxMerge.mergeXml(oC, b0C, head + p("Hello " to "<w:color w:val=\"00FF00\"/><w:sz w:val=\"24\"/>", "world" to "<w:sz w:val=\"24\"/>", " today" to "<w:color w:val=\"00FF00\"/><w:sz w:val=\"24\"/>") + tail)
    m = r.xml ?: ""
    check("colour removed from one word", r.xml != null && !runs(m)[1].contains("color") && runs(m)[0].contains("00FF00") && runs(m)[2].contains("00FF00"), r.note)

    // 6 typing next to formatted text keeps one run (no split from a different representation)
    val b0R = head + p("Hello world today" to "<w:color w:val=\"FF0000\"/>$lo") + tail
    val oR = head + "<w:p w14:paraId=\"A1\"><w:r><w:rPr><w:rFonts w:ascii=\"Times New Roman\"/><w:color w:val=\"FF0000\" w:themeColor=\"accent2\"/><w:sz w:val=\"24\"/></w:rPr><w:t>Hello world today</w:t></w:r></w:p>" + tail
    r = DocxMerge.mergeXml(oR, b0R, head + p("Hello worlds today" to "<w:color w:val=\"FF0000\"/>$lo") + tail)
    m = r.xml ?: ""
    check("typing inside a coloured run: one run, theme colour of the original kept", r.xml != null && runs(m).size == 1 && runs(m)[0].contains("themeColor=\"accent2\"") && text(runs(m)[0]) == "Hello worlds today", runs(m).toString())

    // 9 the user changes only bold; the original's colour representation must not be overwritten by LibreOffice's
    r = DocxMerge.mergeXml(oR, b0R, head + p("Hello " to "<w:color w:val=\"FF0000\"/>$lo", "world" to "<w:b/><w:color w:val=\"FF0000\"/>$lo", " today" to "<w:color w:val=\"FF0000\"/>$lo") + tail)
    m = r.xml ?: ""
    check("bold only: runs keep the original colour element", r.xml != null && runs(m).all { it.contains("themeColor=\"accent2\"") } && runs(m)[1].contains("<w:b/>"), runs(m).toString())

    // 7 whole-paragraph size change also changes the paragraph mark's rPr: still merges
    r = DocxMerge.mergeXml(o, b0, head + p("Hello world today" to "<w:sz w:val=\"32\"/><w:szCs w:val=\"32\"/>", pPr = "<w:pStyle w:val=\"Normal\"/><w:rPr><w:sz w:val=\"32\"/></w:rPr>") + tail)
    m = r.xml ?: ""
    check("whole paragraph resized (mark rPr differs): merged", r.xml != null && runs(m).size == 1 && runs(m)[0].contains("w:val=\"32\"") && inOrder(m), r.note)

    // 8 a paragraph property the merge does not know is still refused (here: a style change)
    r = DocxMerge.mergeXml(o, b0, head + p("Hello world today" to lo, pPr = "<w:pStyle w:val=\"Heading1\"/>") + tail)
    check("paragraph style change: refused", r.xml == null, r.note)

    // 10 an empty paragraph whose mark changed is refused (nothing carries the change)
    val oE = head + "<w:p w14:paraId=\"A9\"/>" + tail
    val b0E = head + "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/></w:pPr></w:p>" + tail
    val b1E = head + "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/><w:rPr><w:sz w:val=\"40\"/></w:rPr></w:pPr></w:p>" + tail
    r = DocxMerge.mergeXml(oE, b0E, b1E)
    check("empty paragraph mark formatting: refused", r.xml == null, r.note)

    // ---- paragraph properties (0.5.2): alignment, indent, spacing
    val PPR_ORDER = listOf("pStyle", "keepNext", "keepLines", "pageBreakBefore", "widowControl", "numPr", "pBdr", "shd", "kinsoku", "wordWrap", "overflowPunct", "topLinePunct",
        "autoSpaceDE", "autoSpaceDN", "bidi", "adjustRightInd", "snapToGrid", "spacing", "ind", "contextualSpacing", "jc", "textAlignment", "rPr")
    fun pprInOrder(xml: String): Boolean = Regex("<w:pPr>(.*?)</w:pPr>").findAll(xml).all { m ->
        val inner = m.groupValues[1].replace(Regex("<w:rPr>.*?</w:rPr>"), "<w:rPr/>").replace(Regex("<w:(numPr|pBdr|tabs)>.*?</w:\\1>"), "<w:$1/>")
        val idx = Regex("<w:([A-Za-z]+)[ />]").findAll(inner).map { PPR_ORDER.indexOf(it.groupValues[1]) }.toList()
        idx.none { it < 0 } && idx == idx.sorted()
    }
    val wpsP = "<w:pStyle w:val=\"Normal\"/><w:keepNext/><w:widowControl/><w:kinsoku/><w:wordWrap/><w:adjustRightInd/><w:snapToGrid/><w:spacing w:before=\"100\" w:after=\"200\"/><w:ind w:firstLine=\"240\" w:firstLineChars=\"100\"/><w:textAlignment w:val=\"baseline\"/><w:rPr><w:sz w:val=\"24\"/></w:rPr>"
    val oPP = head + "<w:p w14:paraId=\"A1\"><w:pPr>$wpsP</w:pPr><w:r>$oRp<w:t>Hello world today</w:t></w:r></w:p>" + tail
    val loP = "<w:pStyle w:val=\"Normal\"/><w:keepNext/><w:widowControl/><w:spacing w:before=\"100\" w:after=\"200\"/><w:ind w:firstLine=\"240\"/>"
    val b0P = head + p("Hello world today" to lo, pPr = loP) + tail

    r = DocxMerge.mergeXml(oPP, b0P, head + p("Hello world today" to lo, pPr = "$loP<w:jc w:val=\"center\"/>") + tail)
    m = r.xml ?: ""
    check("centered: merged", r.xml != null, r.note)
    check("centered: jc inserted after the WPS properties that follow ind, before the mark rPr", pprInOrder(m) && m.contains("<w:jc w:val=\"center\"/>") && m.indexOf("<w:jc") < m.indexOf("<w:rPr><w:sz"), m.take(0))
    check("centered: every other original paragraph property is untouched", listOf("kinsoku", "wordWrap", "adjustRightInd", "snapToGrid", "textAlignment", "firstLineChars=\"100\"", "w:before=\"100\"").all { m.contains(it) })

    r = DocxMerge.mergeXml(oPP, b0P, head + p("Hello world today" to lo, pPr = loP.replace("<w:ind w:firstLine=\"240\"/>", "<w:ind w:left=\"720\" w:firstLine=\"240\"/>")) + tail)
    m = r.xml ?: ""
    check("indent left=720: set, firstLine and firstLineChars kept", r.xml != null && m.contains("w:left=\"720\"") && m.contains("w:firstLine=\"240\"") && m.contains("firstLineChars=\"100\"") && pprInOrder(m), r.note)

    r = DocxMerge.mergeXml(oPP, b0P, head + p("Hello world today" to lo, pPr = loP.replace("<w:ind w:firstLine=\"240\"/>", "<w:ind w:left=\"720\" w:hanging=\"360\"/>")) + tail)
    m = r.xml ?: ""
    check("hanging indent replaces firstLine and firstLineChars", r.xml != null && m.contains("w:hanging=\"360\"") && !m.contains("w:firstLine=") && !m.contains("firstLineChars"), r.note)

    r = DocxMerge.mergeXml(oPP, b0P, head + p("Hello world today" to lo, pPr = loP.replace("<w:spacing w:before=\"100\" w:after=\"200\"/>", "<w:spacing w:before=\"100\" w:after=\"200\" w:line=\"360\" w:lineRule=\"auto\"/>")) + tail)
    m = r.xml ?: ""
    check("line spacing 1.5 added to the existing spacing element", r.xml != null && m.contains("w:line=\"360\"") && m.contains("w:lineRule=\"auto\"") && m.contains("w:before=\"100\"") && m.contains("w:after=\"200\"") && pprInOrder(m), r.note)

    r = DocxMerge.mergeXml(oPP, b0P, head + p("Hello world today" to lo, pPr = loP.replace("w:after=\"200\"", "w:after=\"0\"")) + tail)
    m = r.xml ?: ""
    check("space after changed: only that attribute", r.xml != null && m.contains("w:after=\"0\"") && m.contains("w:before=\"100\""), r.note)

    // alignment together with a text edit and a size change
    r = DocxMerge.mergeXml(oPP, b0P, head + p("Hello " to lo, "BIG" to "<w:sz w:val=\"40\"/><w:szCs w:val=\"24\"/>", " world today" to lo, pPr = "$loP<w:jc w:val=\"both\"/>") + tail)
    m = r.xml ?: ""
    check("justified + inserted large text: both carried", r.xml != null && m.contains("w:val=\"both\"") && m.contains(">BIG<") && m.contains("w:val=\"40\"") && pprInOrder(m) && inOrder(m), r.note)

    // jc removed again (user chose left, LibreOffice writes nothing for default left in B1)
    val b0J = head + p("Hello world today" to lo, pPr = "$loP<w:jc w:val=\"center\"/>") + tail
    val oJ = head + "<w:p w14:paraId=\"A1\"><w:pPr><w:pStyle w:val=\"Normal\"/><w:jc w:val=\"center\"/></w:pPr><w:r>$oRp<w:t>Hello world today</w:t></w:r></w:p>" + tail
    r = DocxMerge.mergeXml(oJ, b0J, head + p("Hello world today" to lo, pPr = loP) + tail)
    check("alignment back to default removes the jc element", r.xml != null && !(r.xml ?: "").contains("<w:jc"), r.note)

    // alignment of an empty paragraph (no text, mark unchanged)
    val oEm = head + "<w:p w14:paraId=\"A9\"><w:pPr><w:pStyle w:val=\"Normal\"/></w:pPr></w:p>" + tail
    val b0Em = head + "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/></w:pPr></w:p>" + tail
    r = DocxMerge.mergeXml(oEm, b0Em, head + "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/><w:jc w:val=\"right\"/></w:pPr></w:p>" + tail)
    check("empty paragraph centered/right: merged", r.xml != null && (r.xml ?: "").contains("w:val=\"right\""), r.note)

    // list level of an item inside the same list (Increase / Decrease Indent)
    val oL = head + "<w:p w14:paraId=\"L1\"><w:pPr><w:pStyle w:val=\"List\"/><w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"2\"/></w:numPr><w:rPr><w:sz w:val=\"24\"/></w:rPr></w:pPr><w:r>$oRp<w:t>Item one</w:t></w:r></w:p>" + tail
    val b0L = head + p("Item one" to lo, pPr = "<w:pStyle w:val=\"List\"/><w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"2\"/></w:numPr>") + tail
    r = DocxMerge.mergeXml(oL, b0L, head + p("Item one" to lo, pPr = "<w:pStyle w:val=\"List\"/><w:numPr><w:ilvl w:val=\"1\"/><w:numId w:val=\"2\"/></w:numPr>") + tail)
    m = r.xml ?: ""
    check("list level 0 -> 1 in the same list: merged", r.xml != null && m.contains("<w:ilvl w:val=\"1\"/>") && m.contains("<w:numId w:val=\"2\"/>") && m.indexOf("<w:ilvl") < m.indexOf("<w:numId"), r.note)
    r = DocxMerge.mergeXml(oL, b0L, head + p("Item one" to lo, pPr = "<w:pStyle w:val=\"List\"/><w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"7\"/></w:numPr>") + tail)
    check("moving an item to another list: refused", r.xml == null, r.note)
    r = DocxMerge.mergeXml(oL, b0L, head + p("Item one" to lo, pPr = "<w:pStyle w:val=\"List\"/>") + tail)
    check("taking an item out of its list: refused", r.xml == null, r.note)

    // strikethrough and super / subscript
    r = DocxMerge.mergeXml(o, b0, head + p("Hello " to lo, "world" to "<w:strike/>$lo<w:vertAlign w:val=\"superscript\"/>", " today" to lo) + tail)
    m = r.xml ?: ""
    check("strikethrough + superscript: merged", r.xml != null, r.note)
    check("strike and vertAlign present, in schema order", runs(m).getOrElse(1) { "" }.let { it.contains("<w:strike/>") && it.contains("w:val=\"superscript\"") } && inOrder(m), runs(m).getOrElse(1) { "" })
    val oS = head + "<w:p w14:paraId=\"S1\"><w:r><w:rPr><w:strike/><w:sz w:val=\"24\"/></w:rPr><w:t>Hello world today</w:t></w:r></w:p>" + tail
    val b0S = head + p("Hello world today" to "<w:strike/><w:sz w:val=\"24\"/>") + tail
    r = DocxMerge.mergeXml(oS, b0S, head + p("Hello " to "<w:strike/><w:sz w:val=\"24\"/>", "world" to "<w:sz w:val=\"24\"/>", " today" to "<w:strike/><w:sz w:val=\"24\"/>") + tail)
    m = r.xml ?: ""
    check("strikethrough removed from one word", r.xml != null && !runs(m)[1].contains("strike") && runs(m)[0].contains("<w:strike/>"), r.note)

    // ---- Font strip (0.7.0): font name, effects, spacing, underline style, clear formatting, case
    val fOrig = head + "<w:p w14:paraId=\"F1\"><w:r><w:rPr><w:rFonts w:ascii=\"Times New Roman\" w:hAnsi=\"Times New Roman\" w:eastAsia=\"SimSun\" w:hint=\"eastAsia\"/><w:b/><w:bCs/><w:color w:val=\"1F4E79\"/><w:sz w:val=\"28\"/><w:szCs w:val=\"28\"/></w:rPr><w:t>Hello world today</w:t></w:r></w:p>" + tail
    val fl = "<w:rFonts w:ascii=\"Times New Roman\" w:hAnsi=\"Times New Roman\" w:eastAsia=\"SimSun\"/><w:b/><w:bCs/><w:color w:val=\"1F4E79\"/><w:sz w:val=\"28\"/><w:szCs w:val=\"28\"/>"
    val fB0 = head + p("Hello world today" to fl) + tail
    fun f1(vararg parts: Pair<String, String>) = head + p(*parts) + tail

    r = DocxMerge.mergeXml(fOrig, fB0, f1("Hello " to fl, "world" to fl.replace("w:ascii=\"Times New Roman\" w:hAnsi=\"Times New Roman\"", "w:ascii=\"Arial\" w:hAnsi=\"Arial\""), " today" to fl))
    m = r.xml ?: ""
    check("font name: merged", r.xml != null, r.note)
    check("font name: only the middle run has Arial, SimSun kept, the old hint dropped", runs(m).size == 3 && runs(m)[1].contains("w:ascii=\"Arial\"") && runs(m)[1].contains("w:eastAsia=\"SimSun\"") && !runs(m)[1].contains("w:hint") && runs(m)[0].contains("Times New Roman") && runs(m)[0].contains("w:hint=\"eastAsia\"") && inOrder(m), runs(m).getOrElse(1) { "" })

    r = DocxMerge.mergeXml(fOrig, fB0, f1("Hello " to fl, "world" to "<w:rFonts w:ascii=\"Times New Roman\" w:hAnsi=\"Times New Roman\" w:eastAsia=\"SimSun\"/><w:b/><w:bCs/><w:smallCaps/><w:shadow/><w:color w:val=\"1F4E79\"/><w:spacing w:val=\"-20\"/><w:sz w:val=\"28\"/><w:szCs w:val=\"28\"/><w:u w:val=\"double\"/>", " today" to fl))
    m = r.xml ?: ""
    check("small caps + shadow + spacing + double underline: merged in schema order", r.xml != null && inOrder(m) && runs(m)[1].let { it.contains("<w:smallCaps/>") && it.contains("<w:shadow/>") && it.contains("w:val=\"-20\"") && it.contains("w:val=\"double\"") }, runs(m).getOrElse(1) { "" })

    // clear formatting: B1 has no run properties at all
    r = DocxMerge.mergeXml(fOrig, fB0, f1("Hello " to fl, "world" to "", " today" to fl))
    m = r.xml ?: ""
    check("clear formatting: every property of that word is removed, the rest keeps its own", r.xml != null && runs(m).size == 3 && !runs(m)[1].contains("<w:rFonts") && !runs(m)[1].contains("<w:b/>") && !runs(m)[1].contains("<w:color") && !runs(m)[1].contains("<w:sz ") && runs(m)[0].contains("<w:rFonts") && runs(m)[2].contains("<w:color"), runs(m).getOrElse(1) { "" })

    // case change is a text change with the formatting kept
    r = DocxMerge.mergeXml(fOrig, fB0, f1("Hello " to fl, "WORLD" to fl, " today" to fl))
    m = r.xml ?: ""
    check("upper case on one word: text changed, formatting kept in the original run", r.xml != null && m.contains("WORLD") && !m.contains(">world<") && runs(m).all { it.contains("w:val=\"1F4E79\"") && it.contains("w:hint=\"eastAsia\"") }, runs(m).toString())

    // the user's formatting on one word must not disturb a theme font of the rest
    val fTheme = head + "<w:p w14:paraId=\"F2\"><w:r><w:rPr><w:rFonts w:asciiTheme=\"minorHAnsi\" w:hAnsiTheme=\"minorHAnsi\"/><w:sz w:val=\"22\"/></w:rPr><w:t>Hello world today</w:t></w:r></w:p>" + tail
    val tl = "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\"/><w:sz w:val=\"22\"/>"
    r = DocxMerge.mergeXml(fTheme, head + p("Hello world today" to tl) + tail, f1("Hello " to tl, "world" to "<w:rFonts w:ascii=\"Arial\" w:hAnsi=\"Arial\"/><w:sz w:val=\"22\"/>", " today" to tl))
    m = r.xml ?: ""
    check("font change on a theme-font run: the theme attributes of the changed run are replaced, the rest keeps them", r.xml != null && runs(m).size == 3 && !runs(m)[1].contains("Theme") && runs(m)[0].contains("asciiTheme=\"minorHAnsi\"") && runs(m)[2].contains("asciiTheme"), runs(m).toString())

    // ---- Paragraph strip: shading, borders, keep with next, any other paragraph property is carried (not the style)
    r = DocxMerge.mergeXml(oPP, b0P, head + p("Hello world today" to lo, pPr = "$loP<w:shd w:val=\"clear\" w:fill=\"FFFF00\"/>") + tail)
    m = r.xml ?: ""
    check("paragraph shading added: merged, in schema order, rest untouched", r.xml != null && m.contains("w:fill=\"FFFF00\"") && pprInOrder(m) && m.contains("kinsoku") && m.contains("firstLineChars=\"100\""), r.note)

    r = DocxMerge.mergeXml(oPP, b0P, head + p("Hello world today" to lo, pPr = "$loP<w:pBdr><w:top w:val=\"single\" w:sz=\"4\" w:space=\"1\" w:color=\"auto\"/></w:pBdr>") + tail)
    m = r.xml ?: ""
    check("paragraph border added: whole pBdr element copied before the spacing", r.xml != null && m.contains("<w:pBdr>") && m.contains("w:val=\"single\"") && m.indexOf("<w:pBdr>") < m.indexOf("<w:spacing") && pprInOrder(m), r.note)

    val b0K = head + p("Hello world today" to lo, pPr = "$loP<w:keepLines w:val=\"false\"/>") + tail
    r = DocxMerge.mergeXml(oPP, b0K, head + p("Hello world today" to lo, pPr = "$loP<w:keepLines w:val=\"true\"/>") + tail)
    m = r.xml ?: ""
    check("keep lines together toggled: carried", r.xml != null && m.contains("<w:keepLines w:val=\"true\"/>") && pprInOrder(m), r.note)

    val oSh = head + "<w:p w14:paraId=\"H1\"><w:pPr><w:pStyle w:val=\"Normal\"/><w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"00FF00\"/></w:pPr><w:r>$oRp<w:t>Hello world today</w:t></w:r></w:p>" + tail
    r = DocxMerge.mergeXml(oSh, head + p("Hello world today" to lo, pPr = "<w:pStyle w:val=\"Normal\"/><w:shd w:val=\"clear\" w:fill=\"00FF00\"/>") + tail, head + p("Hello world today" to lo, pPr = "<w:pStyle w:val=\"Normal\"/>") + tail)
    check("shading removed again", r.xml != null && !(r.xml ?: "").contains("<w:shd"), r.note)

    r = DocxMerge.mergeXml(oPP, b0P, head + p("Hello world today" to lo, pPr = loP.replace("<w:spacing w:before=\"100\" w:after=\"200\"/>", "<w:spacing w:beforeAutospacing=\"0\" w:before=\"157\" w:afterAutospacing=\"0\" w:after=\"257\"/>")) + tail)
    m = r.xml ?: ""
    check("more space around the paragraph (LibreOffice's step)", r.xml != null && m.contains("w:before=\"157\"") && m.contains("w:after=\"257\"") && pprInOrder(m), r.note)

    r = DocxMerge.mergeXml(oPP, b0P, head + p("Hello world today" to lo, pPr = loP.replace("<w:pStyle w:val=\"Normal\"/>", "<w:pStyle w:val=\"Heading1\"/>")) + tail)
    check("a style change is still refused", r.xml == null, r.note)
}
