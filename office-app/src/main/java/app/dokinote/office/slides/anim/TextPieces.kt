package app.dokinote.office.slides.anim

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A rectangle in pixels of a layer picture; [r] and [b] are exclusive. */
class PieceRect(val l: Int, val t: Int, val r: Int, val b: Int) {
    val w: Int get() = r - l
    val h: Int get() = b - t
}

/**
 * Where the words and letters of a picture of text are, so a text can be built word by word or letter by letter. The
 * engine paints a paragraph as one picture; the pieces are found in the picture itself: lines are the bands of rows that
 * hold ink, words and letters the runs of columns inside a line (letters that touch are split by their width).
 *
 * The pieces tile the whole picture without gaps or overlaps (the space between two pieces goes to the one before), so
 * showing every piece shows the whole picture. They are in reading order, left to right and top to bottom.
 */
class TextPieces(
    val width: Int,
    val height: Int,
    val words: List<PieceRect>,
    val letters: List<PieceRect>,
    /** For each letter, the index of the word it belongs to. */
    val wordOfLetter: IntArray,
) {
    companion object {
        /** [argb] is the picture, [w] x [h] pixels, not premultiplied. Null when there is no text in it. */
        fun analyze(argb: IntArray, w: Int, h: Int): TextPieces? {
            if (w < 2 || h < 2 || argb.size < w * h) return null
            // Bounds of what is painted at all.
            var bl = w
            var bt = h
            var br = 0
            var bb = 0
            for (y in 0 until h) for (x in 0 until w) if (argb[y * w + x] ushr 24 != 0) {
                if (x < bl) bl = x
                if (x >= br) br = x + 1
                if (y < bt) bt = y
                bb = y + 1
            }
            if (br <= bl || bb <= bt) return null
            val area = (br - bl).toLong() * (bb - bt)

            // A shape with a fill: its colour is the commonest opaque colour, and is not ink.
            val hist = IntArray(4096)
            var opaque = 0L
            for (y in bt until bb) for (x in bl until br) {
                val c = argb[y * w + x]
                if (c ushr 24 >= 250) {
                    hist[((c shr 20) and 0xF shl 8) or ((c shr 12) and 0xF shl 4) or ((c shr 4) and 0xF)]++
                    opaque++
                }
            }
            var top = 0
            for (i in hist.indices) if (hist[i] > hist[top]) top = i
            val backdrop = hist[top] > 0.4 * area
            val bgR = ((top shr 8) and 0xF) * 17
            val bgG = ((top shr 4) and 0xF) * 17
            val bgB = (top and 0xF) * 17
            val margin = if (backdrop) max(3, (min(br - bl, bb - bt) * 0.04).toInt()) else 0

            val ink = BooleanArray(w * h)
            for (y in bt + margin until bb - margin) for (x in bl + margin until br - margin) {
                val c = argb[y * w + x]
                val a = c ushr 24
                ink[y * w + x] = if (backdrop) {
                    val dr = ((c shr 16) and 0xFF) - bgR
                    val dg = ((c shr 8) and 0xFF) - bgG
                    val db = (c and 0xFF) - bgB
                    a >= 200 && dr * dr + dg * dg + db * db > 80 * 80
                } else a >= 48
            }

            if (backdrop) dropEdgeInk(ink, argb, w, h, max(3, (min(br - bl, bb - bt) * 0.045).toInt()))

            // Lines: bands of rows holding ink (a gap of one or two rows does not end a line).
            val bands = ArrayList<IntArray>() // top, bottom (exclusive)
            var y = 0
            while (y < h) {
                if (!rowHasInk(ink, w, y)) { y++; continue }
                val start = y
                var end = y + 1
                var gap = 0
                var yy = y + 1
                while (yy < h && gap <= 2) {
                    if (rowHasInk(ink, w, yy)) { end = yy + 1; gap = 0 } else gap++
                    yy++
                }
                bands.add(intArrayOf(start, end))
                y = end
            }
            if (bands.isEmpty()) return null

            val words = ArrayList<PieceRect>()
            val letters = ArrayList<PieceRect>()
            val wordOf = ArrayList<Int>()

            // Letter width, for splitting touching letters: the median run width of the whole picture.
            val allRuns = bands.map { runs(ink, w, it[0], it[1]) }
            val runWidths = allRuns.flatten().map { it[1] - it[0] }.sorted()
            val bandH = bands.map { it[1] - it[0] }.sorted()[bands.size / 2]
            val typicalLetter = max(if (runWidths.size >= 3) runWidths[runWidths.size / 2].toDouble() else 0.0, 0.5 * bandH)

            val cutoff = wordGapCutoff(allRuns, bandH)

            for ((bi, band) in bands.withIndex()) {
                val runs = allRuns[bi]
                if (runs.isEmpty()) continue
                val lineTop = if (bi == 0) 0 else (bands[bi - 1][1] + band[0]) / 2
                val lineBottom = if (bi == bands.size - 1) h else (band[1] + bands[bi + 1][0]) / 2
                val gaps = IntArray(runs.size - 1) { runs[it + 1][0] - runs[it][1] }
                val wordGap = BooleanArray(gaps.size) { gaps[it] >= cutoff }

                // Group runs into words.
                var first = 0
                for (i in runs.indices) {
                    val last = i == runs.size - 1 || wordGap[i]
                    if (!last) continue
                    val wl = if (first == 0) 0 else (runs[first - 1][1] + runs[first][0]) / 2
                    val wr = if (i == runs.size - 1) w else (runs[i][1] + runs[i + 1][0]) / 2
                    val wordIndex = words.size
                    words.add(PieceRect(wl, lineTop, wr, lineBottom))
                    // Letters of this word: its runs, the wide ones split in equal parts.
                    val cuts = ArrayList<Int>() // right edges of the letters
                    for (k in first..i) {
                        val run = runs[k]
                        val rw = run[1] - run[0]
                        val parts = if (rw > 1.75 * typicalLetter) max(2, (rw / typicalLetter).roundToInt()) else 1
                        for (p in 1 until parts) cuts.add(run[0] + rw * p / parts)
                        cuts.add(if (k == i) wr else (run[1] + runs[k + 1][0]) / 2)
                    }
                    var left = wl
                    for (c in cuts) {
                        letters.add(PieceRect(left, lineTop, max(c, left + 1), lineBottom))
                        wordOf.add(wordIndex)
                        left = max(c, left + 1)
                    }
                    first = i + 1
                }
            }
            if (words.isEmpty()) return null
            return TextPieces(w, h, words, letters, wordOf.toIntArray())
        }

        /**
         * The gap between two runs of ink from which on it is a space between words. Letter gaps are alike and word gaps
         * are wider, so it is the value above the biggest jump in the sorted gaps of the whole picture, if that jump is
         * clear and the gap is not tiny next to the line height; Int.MAX_VALUE when the picture has no space in it.
         */
        private fun wordGapCutoff(allRuns: List<List<IntArray>>, bandH: Int): Int {
            val gaps = ArrayList<Int>()
            for (runs in allRuns) for (i in 0 until runs.size - 1) gaps.add(runs[i + 1][0] - runs[i][1])
            if (gaps.isEmpty()) return Int.MAX_VALUE
            if (gaps.size == 1) return if (gaps[0] >= max(3.0, 0.25 * bandH)) gaps[0] else Int.MAX_VALUE
            gaps.sort()
            var bestDiff = 0
            var cut = Int.MAX_VALUE
            for (i in 0 until gaps.size - 1) {
                val diff = gaps[i + 1] - gaps[i]
                if (diff > bestDiff) { bestDiff = diff; cut = gaps[i + 1] }
            }
            return if (bestDiff >= 2 && cut >= max(3.0, 0.2 * bandH)) cut else Int.MAX_VALUE
        }

        /**
         * Removes the ink within [zone] pixels of the shape's edge (its outline), keeping the text inside. The distance
         * to the edge is a two-pass city-block distance transform over the painted pixels.
         */
        private fun dropEdgeInk(ink: BooleanArray, argb: IntArray, w: Int, h: Int, zone: Int) {
            val inf = w + h
            val d = IntArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                d[i] = if (argb[i] ushr 24 < 128) 0 else minOf(
                    inf,
                    1 + minOf(if (x > 0) d[i - 1] else 0, if (y > 0) d[i - w] else 0),
                )
            }
            for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
                val i = y * w + x
                if (d[i] == 0) continue
                val right = if (x < w - 1) d[i + 1] else 0
                val down = if (y < h - 1) d[i + w] else 0
                d[i] = minOf(d[i], 1 + minOf(right, down))
            }
            for (i in ink.indices) if (ink[i] && d[i] <= zone) ink[i] = false
        }

        private fun rowHasInk(ink: BooleanArray, w: Int, y: Int): Boolean {
            val o = y * w
            for (x in 0 until w) if (ink[o + x]) return true
            return false
        }

        /** Runs of columns holding ink in the rows [y0, y1): pairs of start and end (exclusive). */
        private fun runs(ink: BooleanArray, w: Int, y0: Int, y1: Int): List<IntArray> {
            val out = ArrayList<IntArray>()
            var start = -1
            for (x in 0 until w) {
                var any = false
                for (yy in y0 until y1) if (ink[yy * w + x]) { any = true; break }
                if (any) { if (start < 0) start = x } else if (start >= 0) { out.add(intArrayOf(start, x)); start = -1 }
            }
            if (start >= 0) out.add(intArrayOf(start, w))
            return out
        }
    }
}
