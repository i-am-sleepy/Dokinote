import app.dokinote.office.slides.anim.TextPieces
import java.io.File
import javax.imageio.ImageIO

private var failed = 0
private fun check(name: String, ok: Boolean, extra: String = "") {
    println((if (ok) "ok   " else "FAIL ") + name + (if (extra.isNotEmpty()) "  $extra" else ""))
    if (!ok) failed++
}

private fun load(path: String): Triple<IntArray, Int, Int> {
    val im = ImageIO.read(File(path))
    val w = im.width
    val h = im.height
    val px = IntArray(w * h)
    im.getRGB(0, 0, w, h, px, 0, w)
    return Triple(px, w, h)
}

fun main(args: Array<String>) {
    val dir = args.getOrElse(0) { "fixtures" }
    val (a, w, h) = load("$dir/b_s1_5.png")
    val p = TextPieces.analyze(a, w, h)!!
    check("two lines nine words", p.words.size == 9, "words=${p.words.size}")
    check("35 letters", p.letters.size == 35, "letters=${p.letters.size}")
    check("letters know their word", p.wordOfLetter.size == p.letters.size && p.wordOfLetter.last() == 8 && p.wordOfLetter.first() == 0)
    // tiling: the word rectangles of one line are side by side, and together cover the picture's width
    val firstLine = p.words.filter { it.t == p.words[0].t }
    check("first line has 8 words", firstLine.size == 8, "n=${firstLine.size}")
    check("first line tiles the width", firstLine.first().l == 0 && firstLine.last().r == w &&
        firstLine.zipWithNext().all { (x, y) -> x.r == y.l })
    check("second line below", p.words.last().t >= p.words[0].b - 1)
    var coverage = 0L
    for (r in p.letters) coverage += r.w.toLong() * r.h
    check("letters tile the whole picture", coverage == w.toLong() * h, "cov=$coverage of ${w.toLong() * h}")

    val (a2, w2, h2) = load("$dir/b_s2_4.png")
    val q = TextPieces.analyze(a2, w2, h2)!!
    check("Hello letters: 2 words, 11 or 12 letters (tt is one glyph)", q.words.size == 2 && q.letters.size in 11..12, "words=${q.words.size} letters=${q.letters.size}")

    // a filled shape with text: the text only
    val (a3, w3, h3) = load("$dir/b_s3_6.png")
    val r = TextPieces.analyze(a3, w3, h3)
    check("filled shape: only the text 'Fill' (1 word, 4 letters)", r != null && r.words.size == 1 && r.letters.size == 4, "words=${r?.words?.size} letters=${r?.letters?.size}")
    val (a4, w4, h4) = load("$dir/b_s3_7.png")
    val s = TextPieces.analyze(a4, w4, h4)
    check("'Font colour' = 2 words, 10 letters", s != null && s.words.size == 2 && s.letters.size == 10, "words=${s?.words?.size} letters=${s?.letters?.size}")
    println(if (failed == 0) "ALL OK" else "$failed FAILED")
    if (failed != 0) System.exit(1)
}
