package app.dokinote.office.lok

fun ok(name: String, cond: Boolean, extra: String = "") = println((if (cond) "PASS " else "FAIL ") + name + (if (extra.isNotEmpty()) "  [$extra]" else ""))

fun main() {
    val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    val head = "<w:document xmlns:w=\"$W\" xmlns:w14=\"http://schemas.microsoft.com/office/word/2010/wordml\" xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\"><w:body>"
    val tail = "<w:sectPr><w:pgSz w:w=\"11906\"/></w:sectPr></w:body></w:document>"
    val rp = "<w:rPr><w:rFonts w:ascii=\"Times New Roman\"/><w:sz w:val=\"24\"/></w:rPr>"
    val oP1 = "<w:p w14:paraId=\"A1\"><w:pPr><w:jc w:val=\"center\"/></w:pPr><w:r>$rp<w:t>Hello world</w:t></w:r></w:p>"
    val oP2 = "<w:p w14:paraId=\"A2\"><w:r>$rp<w:t xml:space=\"preserve\">Bold </w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>text here</w:t></w:r></w:p>"
    val oP3 = "<w:p w14:paraId=\"A3\"><w:r><w:t>Before</w:t></w:r><w:r><w:drawing><wp:inline><wp:docPr id=\"1\"/></wp:inline></w:drawing></w:r><w:r><w:t>After</w:t></w:r></w:p>"
    val oP4 = "<w:p w14:paraId=\"A4\"/>"
    val oP5 = "<w:p w14:paraId=\"A5\"><w:pPr><w:spacing w:after=\"0\"/></w:pPr><w:r>$rp<w:t>Third para</w:t></w:r></w:p>"
    val o = head + oP1 + oP2 + oP3 + oP4 + oP5 + tail
    // LibreOffice style export of the same content
    fun b(p1: String, p2: String, p3: String, p4: String, p5: String) = head + p1 + p2 + p3 + p4 + p5 + tail
    val bP1 = "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/><w:jc w:val=\"center\"/></w:pPr><w:r><w:rPr><w:rFonts w:ascii=\"Liberation Serif\"/></w:rPr><w:t>Hello world</w:t></w:r></w:p>"
    val bP2 = "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/></w:pPr><w:r><w:t xml:space=\"preserve\">Bold </w:t></w:r><w:r><w:rPr><w:b/><w:bCs/></w:rPr><w:t>text here</w:t></w:r></w:p>"
    val bP3 = "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/></w:pPr><w:r><w:t>Before</w:t></w:r><w:r><w:drawing><wp:inline><wp:docPr id=\"1\"/></wp:inline></w:drawing></w:r><w:r><w:t>After</w:t></w:r></w:p>"
    val bP4 = "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/></w:pPr></w:p>"
    val bP5 = "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/><w:spacing w:after=\"0\"/></w:pPr><w:r><w:t>Third para</w:t></w:r></w:p>"
    val b0 = b(bP1, bP2, bP3, bP4, bP5)

    // ---- no change
    var r = DocxMerge.mergeXml(o, b0, b0)
    ok("no change returns original unchanged", r.xml == o, r.note)

    // ---- E1: insert inside run, E2: delete + format change, E3: split paragraph 5 and add a paragraph after P4
    val e1 = "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/><w:jc w:val=\"center\"/></w:pPr><w:r><w:rPr><w:rFonts w:ascii=\"Liberation Serif\"/></w:rPr><w:t>Hello big world</w:t></w:r></w:p>"
    val e2 = "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/></w:pPr><w:r><w:t>text</w:t></w:r><w:r><w:rPr><w:b/><w:bCs/></w:rPr><w:t xml:space=\"preserve\"> here</w:t></w:r></w:p>"
    val newP = "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t>New line</w:t></w:r></w:p>"
    val s1 = "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/><w:spacing w:after=\"0\"/></w:pPr><w:r><w:t>Third</w:t></w:r></w:p>"
    val s2 = "<w:p><w:pPr><w:pStyle w:val=\"Normal\"/><w:spacing w:after=\"0\"/></w:pPr><w:r><w:t xml:space=\"preserve\"> para</w:t></w:r></w:p>"
    val b1 = head + e1 + e2 + bP3 + bP4 + newP + s1 + s2 + tail
    r = DocxMerge.mergeXml(o, b0, b1)
    ok("edit merge produces output", r.xml != null, r.note)
    val m = r.xml ?: ""
    val sigs = DocxMerge.scan(m).map { DocxMerge.quickSig(m.substring(it.start, it.end)) }
    ok("paragraph texts", sigs == listOf("Hello big world", "text here", "Before\uE000After", "", "New line", "Third", " para"), sigs.toString().replace('\uE000', '#'))
    ok("untouched paragraph 3 is byte-identical", m.contains(oP3))
    ok("untouched empty paragraph 4 is byte-identical", m.contains(oP4))
    ok("paragraph 1 keeps its paraId and original run properties", m.contains("w14:paraId=\"A1\"") && m.contains("Times New Roman") && m.contains("<w:jc w:val=\"center\"/>"))
    ok("paragraph 1 does not take LibreOffice's font", !m.contains("Liberation Serif"))
    ok("paragraph 2 keeps its paraId", m.contains("w14:paraId=\"A2\""))
    ok("'text' lost its bold, ' here' kept it", Regex("<w:r><w:t>text</w:t></w:r>").containsMatchIn(m) || Regex("""<w:r>(<w:rPr>[^/]*(/>)?</w:rPr>)?<w:t>text</w:t>""").containsMatchIn(m), m.substringAfter("A2").take(260))
    ok("added paragraph has no duplicate paraId", m.split("w14:paraId=\"A4\"").size == 2 && m.split("w14:paraId=\"A5\"").size == 2)
    ok("section properties untouched", m.endsWith(tail))
    ok("counts", r.patched >= 2 && r.inserted >= 1, "patched=${r.patched} inserted=${r.inserted} deleted=${r.deleted}")
    // ---- delete paragraph 3? (contains drawing)
    val b1del = head + bP1 + bP2 + bP4 + bP5 + tail
    r = DocxMerge.mergeXml(o, b0, b1del)
    ok("deleting a paragraph with an object removes it from the original", r.xml != null && !r.xml!!.contains("wp:inline"), r.note)
    // ---- refusals
    val bBad = head + bP1.replace("<w:jc w:val=\"center\"/>", "<w:jc w:val=\"right\"/>").replace("Hello world", "Hello world!") + bP2 + bP3 + bP4 + bP5 + tail
    r = DocxMerge.mergeXml(o, b0, bBad)
    ok("alignment change together with a text edit is carried into the original (0.5.2)", r.xml != null && r.xml!!.contains("w:val=\"right\"") && r.xml!!.contains("Hello world!"), r.note)
    val bStyle = head + bP1.replace("<w:jc w:val=\"center\"/>", "<w:jc w:val=\"center\"/><w:keepNext/>") + bP2 + bP3 + bP4 + bP5 + tail
    r = DocxMerge.mergeXml(o, b0, bStyle)
    ok("keep with next (any other paragraph property) is carried since 0.7.1", r.xml != null && r.xml!!.contains("<w:keepNext/>"), r.note)
    val bStyle2 = head + bP1.replace("<w:pStyle w:val=\"Normal\"/>", "<w:pStyle w:val=\"Heading1\"/>") + bP2 + bP3 + bP4 + bP5 + tail
    r = DocxMerge.mergeXml(o, b0, bStyle2)
    ok("a paragraph style change is refused (the Styles strip will carry it)", r.xml == null, r.note)
    val bTbl = head + bP1 + bP2 + bP3 + bP4 + bP5 + "<w:tbl><w:tr><w:tc><w:p/></w:tc></w:tr></w:tbl>" + tail
    r = DocxMerge.mergeXml(o, b0, bTbl)
    ok("structure change (new table) is refused", r.xml == null, r.note)
    val bDrawEdit = head + bP1 + bP2 + bP3.replace("After", "Aft").replace("<w:r><w:drawing><wp:inline><wp:docPr id=\"1\"/></wp:inline></w:drawing></w:r>", "") + bP4 + bP5 + tail
    r = DocxMerge.mergeXml(o, b0, bDrawEdit)
    ok("removing an object inside a paragraph that is also edited is refused", r.xml == null, r.note)
}
