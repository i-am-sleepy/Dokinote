package app.dokinote.office.lok
import java.io.File

fun check(name: String, xml: String, expectChange: Boolean) {
    val r = DocxFixups.stripTrailingPageBreaks(xml)
    val ok = (r != null) == expectChange
    println((if (ok) "PASS " else "FAIL ") + name + (if (r != null) "  -> " + r.length + " chars" else "  -> unchanged"))
}


fun check2(name: String, xml: String, expectChange: Boolean) {
    val r = DocxFixups.addEmptyTextBoxToPlainShapes(xml)
    val ok = (r != null) == expectChange
    println((if (ok) "PASS " else "FAIL ") + name + (if (r != null) "  -> " + r.length + " chars" else "  -> unchanged"))
}
fun shape(geom: String, txbx: Boolean) =
    "<wp:anchor><wps:wsp><wps:spPr><a:prstGeom prst=\"" + geom + "\"/></wps:spPr>" +
    (if (txbx) "<wps:txbx><w:txbxContent><w:p/></w:txbxContent></wps:txbx>" else "") + "<wps:bodyPr/></wps:wsp></wp:anchor>"
fun main2() {
    check2("plain rect + text box", shape("rect", false) + shape("rect", true), true)
    check2("plain rect only (no text box in doc)", shape("rect", false), false)
    check2("round rect + text box", shape("roundRect", false) + shape("rect", true), true)
    check2("line + text box", shape("line", false) + shape("rect", true), false)
    check2("all have text boxes", shape("rect", true) + shape("rect", true), false)
    check2("empty string", "", false)
}


fun check3(name: String, xml: String, expectChange: Boolean, mustContain: String? = null) {
    val r = DocxFixups.makeRowsUnsplittable(xml)
    var ok = (r != null) == expectChange
    if (ok && mustContain != null && r != null) ok = r.contains(mustContain)
    println((if (ok) "PASS " else "FAIL ") + name + (if (r != null) "  -> " + r.length + " chars" else "  -> unchanged"))
}
fun main3() {
    check3("row without trPr", "<w:tbl><w:tr><w:tc/></w:tr></w:tbl>", true, "<w:tr><w:trPr><w:cantSplit/></w:trPr><w:tc/>")
    check3("row with attrs and tblPrEx, no trPr", "<w:tr w14:paraId=\"1\"><w:tblPrEx><w:tblW/></w:tblPrEx><w:tc/></w:tr>", true, "</w:tblPrEx><w:trPr><w:cantSplit/></w:trPr><w:tc/>")
    check3("row with trPr", "<w:tr><w:trPr><w:trHeight w:val=\"3\"/></w:trPr><w:tc/></w:tr>", true, "<w:trPr><w:cantSplit/><w:trHeight")
    check3("row with tblPrEx and trPr then plain row", "<w:tr><w:tblPrEx><w:a/></w:tblPrEx><w:trPr><w:trHeight/></w:trPr><w:tc/></w:tr><w:tr><w:tc/></w:tr>", true)
    check3("already cantSplit", "<w:tr><w:trPr><w:cantSplit/></w:trPr><w:tc/></w:tr>", false)
    check3("empty trPr", "<w:tr><w:trPr/><w:tc/></w:tr>", true, "<w:trPr><w:cantSplit/></w:trPr>")
    check3("no table", "<w:p><w:r><w:t>x</w:t></w:r></w:p>", false)
    check3("trHeight is not a row", "<w:trHeight w:val=\"1\"/>", false)
}

fun main(args: Array<String>) {
    main2()
    main3()
    val br = """<w:p><w:r><w:br w:type="page"/></w:r></w:p>"""
    val hello = """<w:p><w:r><w:t>hello</w:t></w:r></w:p>"""
    val sect = """<w:sectPr><w:pgSz w:w="1"/></w:sectPr></w:body></w:document>"""
    val head = """<w:document><w:body>"""
    check("trailing break + empty para", head + hello + br + "<w:p/>" + sect, true)
    check("trailing break only", head + hello + br + sect, true)
    check("break then text", head + hello + br + hello + sect, false)
    check("no break", head + hello + "<w:p/>" + sect, false)
    check("table last then break + empty (MRCP shape)", head + "<w:tbl><w:tr/></w:tbl>" + br + "<w:p w:rsidR=\"1\"></w:p>" + sect, true)
    check("all blank", head + br + "<w:p/>" + sect, false)
    check("drawing para before blanks", head + "<w:p><w:r><w:drawing/></w:r></w:p>" + br + sect, true)
    check("break in para with drawing", head + hello + "<w:p><w:r><w:br w:type=\"page\"/><w:drawing/></w:r></w:p>" + sect, false)
    check("section break para", head + hello + "<w:p><w:pPr><w:sectPr/></w:pPr><w:r><w:br w:type=\"page\"/></w:r></w:p>" + sect, false)
    check("no sectPr", head + hello + br + "</w:body></w:document>", false)
    check("empty string", "", false)
    check("column break kept", head + hello + "<w:p><w:r><w:br w:type=\"column\"/></w:r></w:p>" + sect, false)
    for (a in args) {
        val r = DocxFixups.prepare(File(a), File("/tmp/docxfixups-out"))
        println(File(a).name + ": changed=" + r.changed + " note=" + r.note + " -> " + r.file.name)
    }
}
