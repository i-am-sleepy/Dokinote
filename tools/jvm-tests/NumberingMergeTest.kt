package app.dokinote.office.lok

// Lists: bullets, numbering and multilevel presets must reach the ORIGINAL file with its own ids, definitions added
// (never LibreOffice's renumbered ones copied blindly) and everything else untouched.

private fun check(name: String, cond: Boolean, extra: String = "") = println((if (cond) "PASS " else "FAIL ") + name + (if (extra.isNotEmpty()) "  [$extra]" else ""))

private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

private fun lvl(i: Int, fmt: String, text: String) = "<w:lvl w:ilvl=\"$i\"><w:start w:val=\"1\"/><w:numFmt w:val=\"$fmt\"/><w:lvlText w:val=\"$text\"/><w:pPr><w:ind w:left=\"${720 * (i + 1)}\" w:hanging=\"360\"/></w:pPr></w:lvl>"
private fun abs(id: Int, nsid: String?, fmt: String, text: String) =
    "<w:abstractNum w:abstractNumId=\"$id\">" + (if (nsid != null) "<w:nsid w:val=\"$nsid\"/>" else "") + "<w:multiLevelType w:val=\"hybridMultilevel\"/>" + lvl(0, fmt, text) + lvl(1, fmt, text) + "</w:abstractNum>"
private fun num(id: Int, absId: Int, extra: String = "") = "<w:num w:numId=\"$id\"><w:abstractNumId w:val=\"$absId\"/>$extra</w:num>"
private fun numbering(body: String, tail: String = "") = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:numbering xmlns:w=\"$W\">$body$tail</w:numbering>"

fun main() {
    val head = "<w:document xmlns:w=\"$W\" xmlns:w14=\"http://schemas.microsoft.com/office/word/2010/wordml\"><w:body>"
    val tail = "<w:sectPr><w:pgSz w:w=\"11906\"/></w:sectPr></w:body></w:document>"
    fun para(text: String, list: Pair<Int, Int>? = null, id: String? = null) =
        "<w:p${if (id != null) " w14:paraId=\"$id\"" else ""}><w:pPr><w:pStyle w:val=\"Normal\"/>" +
            (if (list != null) "<w:numPr><w:ilvl w:val=\"${list.second}\"/><w:numId w:val=\"${list.first}\"/></w:numPr>" else "") +
            "</w:pPr><w:r><w:t>$text</w:t></w:r></w:p>"
    fun doc(vararg ps: String) = head + ps.joinToString("") + tail

    // the original: one bullet list (numId 1), the second paragraph is plain
    val origNum = numbering(abs(0, "11111111", "bullet", "•") + num(1, 0), "<w:numIdMacAtCleanup w:val=\"1\"/>")
    val o = doc(para("Item one", 1 to 0, "A1"), para("Plain text", null, "A2"))
    // LibreOffice's B0: the same bullet list under ITS ids (numId 3, abstract 5)
    val b0Num = numbering(abs(5, "22222222", "bullet", "•") + num(3, 5))
    val b0 = doc(para("Item one", 3 to 0), para("Plain text"))

    // 1. a numbered list starts on the plain paragraph (B1 has a new list, numId 4 on a new abstractNum 6)
    val b1NumNew = numbering(abs(5, "22222222", "bullet", "•") + abs(6, "33333333", "decimal", "%1.") + num(3, 5) + num(4, 6))
    var nm = NumberingMerge(origNum, b0Num, b1NumNew)
    var r = DocxMerge.mergeXml(o, b0, doc(para("Item one", 3 to 0), para("Plain text", 4 to 0)), nm)
    var x = r.xml ?: ""
    var n = r.numbering ?: ""
    check("new numbered list: merged", r.xml != null && r.numbering != null, r.note)
    check("new list gets original ids 1 / 2 (not LibreOffice's 4 / 6)", n.contains("w:abstractNumId=\"1\"") && n.contains("<w:num w:numId=\"2\"") && !n.contains("w:numId=\"4\"") && !n.contains("w:abstractNumId=\"6\""), n)
    check("the paragraph joined the new list at level 0", x.contains("<w:numId w:val=\"2\"/>") && x.contains("<w:ilvl w:val=\"0\"/>"), x.take(0))
    check("the first paragraph is untouched (still numId 1)", x.contains("<w:numId w:val=\"1\"/>"))
    check("numbering.xml order: abstractNums, nums, numIdMacAtCleanup last", n.indexOf("<w:abstractNum w:abstractNumId=\"1\"") < n.indexOf("<w:num w:numId=\"1\"") && n.indexOf("<w:num w:numId=\"2\"") < n.indexOf("<w:numIdMacAtCleanup"), n)
    check("the new definition has its own nsid (not 22222222 / 11111111 / 33333333 duplicated)", Regex("<w:nsid w:val=\"([0-9A-F]{8})\"/>").findAll(n).map { it.groupValues[1] }.toList().let { it.size == 2 && it.toSet().size == 2 && "33333333" !in it }, n)
    check("the original definition and list are byte-identical inside the new numbering.xml", n.contains(abs(0, "11111111", "bullet", "•")) && n.contains(num(1, 0)))

    // 2. the plain paragraph joins the EXISTING list (B1 gives it numId 3 like its neighbour)
    nm = NumberingMerge(origNum, b0Num, b0Num)
    r = DocxMerge.mergeXml(o, b0, doc(para("Item one", 3 to 0), para("Plain text", 3 to 0)), nm)
    x = r.xml ?: ""
    check("joining an existing list: uses the original id 1, numbering.xml unchanged", r.xml != null && r.numbering == null && Regex("<w:numId w:val=\"1\"/>").findAll(x).count() == 2, r.note)

    // 3. the bullet is switched off
    nm = NumberingMerge(origNum, b0Num, b0Num)
    r = DocxMerge.mergeXml(o, b0, doc(para("Item one"), para("Plain text")), nm)
    x = r.xml ?: ""
    check("list switched off: numPr removed", r.xml != null && !x.contains("<w:numPr>"), r.note)

    // 4. a numbering style is applied to the existing list (definition changes, paragraphs do not)
    val b1NumRedef = numbering(abs(5, "22222222", "decimal", "%1)") + num(3, 5))
    nm = NumberingMerge(origNum, b0Num, b1NumRedef)
    r = DocxMerge.mergeXml(o, b0, doc(para("Item one", 3 to 0), para("Plain text")), nm)
    n = r.numbering ?: ""
    x = r.xml ?: ""
    check("list restyled: the original num 1 points to a new definition with the new format", r.xml != null && n.contains("<w:num w:numId=\"1\"><w:abstractNumId w:val=\"1\"/>") && n.contains("w:val=\"decimal\"") && n.contains("%1)"), n)
    check("list restyled: paragraphs untouched", x == o || x.contains("<w:numId w:val=\"1\"/>"))
    check("list restyled: the old abstractNum is kept (other lists may use it)", n.contains("w:abstractNumId=\"0\""))

    // 5. level change in a changed list in the same merge
    nm = NumberingMerge(origNum, b0Num, b1NumNew)
    r = DocxMerge.mergeXml(o, b0, doc(para("Item one", 3 to 1), para("Plain text", 4 to 1)), nm)
    x = r.xml ?: ""
    check("level 1 on both: ilvl carried for the same list and for the new one", r.xml != null && Regex("<w:ilvl w:val=\"1\"/>").findAll(x).count() == 2, r.note)

    // 6. no numbering.xml in the original: refuse (the app asks the user)
    nm = NumberingMerge(null, null, b1NumNew)
    r = DocxMerge.mergeXml(o.replace("<w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"1\"/></w:numPr>", ""), b0.replace("<w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"3\"/></w:numPr>", ""), doc(para("Item one"), para("Plain text", 4 to 0)), nm)
    check("document without numbering.xml: refused", r.xml == null, r.note)

    // 7. picture bullets are not copied
    val pic = numbering(abs(5, "22222222", "bullet", "•") + abs(6, "33333333", "bullet", "x").replace("<w:lvlText ", "<w:lvlPicBulletId w:val=\"0\"/><w:lvlText ") + num(3, 5) + num(4, 6))
    nm = NumberingMerge(origNum, b0Num, pic)
    r = DocxMerge.mergeXml(o, b0, doc(para("Item one", 3 to 0), para("Plain text", 4 to 0)), nm)
    check("picture bullet list: refused", r.xml == null, r.note)

    // 8. two paragraphs on the SAME new list share one new original list
    val o3 = doc(para("Item one", 1 to 0, "A1"), para("Two", null, "A2"), para("Three", null, "A3"))
    val b03 = doc(para("Item one", 3 to 0), para("Two"), para("Three"))
    nm = NumberingMerge(origNum, b0Num, b1NumNew)
    r = DocxMerge.mergeXml(o3, b03, doc(para("Item one", 3 to 0), para("Two", 4 to 0), para("Three", 4 to 1)), nm)
    x = r.xml ?: ""
    n = r.numbering ?: ""
    check("one new list for two paragraphs: a single abstractNum added", r.xml != null && Regex("<w:abstractNum ").findAll(n).count() == 2 && Regex("<w:num ").findAll(n).count() == 2 && Regex("<w:numId w:val=\"2\"/>").findAll(x).count() == 2, n)
}
