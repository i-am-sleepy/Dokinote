package app.dokinote.office.slides

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** An object that exists on both slides of a morph and moves or changes size between them. */
class MorphPair(val a: ShapeBox, val b: ShapeBox)

/**
 * Chooses which objects a morph moves. Like PowerPoint, two objects are "the same" when they hold the same content (the
 * same picture, the same text) or when both carry the same name that starts with "!!" (PowerPoint's way to force a
 * match). A plain name is not enough: duplicated slides keep default names such as "Picture 4", so two unrelated pictures
 * often share one and must not be turned into each other; only text objects of a similar shape that share a plain name
 * are still matched (a title that moves and changes a word). Objects that do not change are left alone (the slides' own
 * pictures already show them), and so are rotated ones, which cannot be moved faithfully from a flat picture. Pairs whose
 * old place is covered by another pair's new place are dropped, because that place cannot be cleaned from the other
 * slide. Plain Kotlin, tested on a desktop.
 */
object MorphPlanner {
    private const val MAX_PAIRS = 8

    fun plan(from: List<ShapeBox>, to: List<ShapeBox>): List<MorphPair> {
        class Cand(val i: Int, val j: Int, val score: Int)
        val cands = ArrayList<Cand>()
        for (i in from.indices) {
            val a = from[i]
            if (!movable(a)) continue
            for (j in to.indices) {
                val b = to[j]
                if (!movable(b) || a.kind != b.kind) continue
                val sameName = a.name.isNotEmpty() && a.name == b.name
                var score = when {
                    sameName && a.name.startsWith("!!") -> 6
                    a.key.isNotEmpty() && a.key == b.key -> 3
                    sameName && a.kind == ShapeKind.SHAPE && similarShape(a, b) -> 3
                    else -> continue
                }
                if (sameName) score += 1
                val ratio = (a.w * a.h) / max(1e-6f, b.w * b.h)
                if (ratio in 0.25f..4f) score += 1
                cands.add(Cand(i, j, score))
            }
        }
        cands.sortWith(compareByDescending<Cand> { it.score }.thenBy { it.i }.thenBy { it.j })
        val usedA = HashSet<Int>()
        val usedB = HashSet<Int>()
        val out = ArrayList<MorphPair>()
        for (c in cands) {
            if (c.i in usedA || c.j in usedB) continue
            usedA.add(c.i)
            usedB.add(c.j)
            val a = from[c.i]
            val b = to[c.j]
            if (!changes(a, b)) continue
            // Where this pair's old object stands, another pair's new object arrives (or the reverse): that place cannot be cleaned.
            if (out.any { overlap(a, it.b) || overlap(b, it.a) }) continue
            out.add(MorphPair(a, b))
            if (out.size >= MAX_PAIRS) break
        }
        return out
    }

    /** Two text objects of about the same shape (aspect ratio within 1.4x, area within 4x). */
    private fun similarShape(a: ShapeBox, b: ShapeBox): Boolean {
        val ra = a.w / max(1e-6f, a.h)
        val rb = b.w / max(1e-6f, b.h)
        val aspect = if (ra > rb) ra / max(1e-6f, rb) else rb / max(1e-6f, ra)
        val area = (a.w * a.h) / max(1e-6f, b.w * b.h)
        return aspect <= 1.4f && area in 0.25f..4f
    }

    private fun overlap(a: ShapeBox, b: ShapeBox): Boolean =
        min(a.x + a.w, b.x + b.w) - max(a.x, b.x) > 0.005f && min(a.y + a.h, b.y + b.h) - max(a.y, b.y) > 0.005f

    /** Whole-slide pictures (backgrounds), media, tiny objects and rotated objects are not moved as patches. */
    private fun movable(s: ShapeBox): Boolean {
        if (s.kind == ShapeKind.VIDEO || s.kind == ShapeKind.AUDIO) return false
        if (abs(s.rotation) > 0.5f) return false
        if (s.w > 0.95f && s.h > 0.95f) return false
        if (s.w < 0.01f || s.h < 0.01f) return false
        return true
    }

    private fun changes(a: ShapeBox, b: ShapeBox): Boolean {
        val eps = 0.004f
        return abs(a.x - b.x) > eps || abs(a.y - b.y) > eps || abs(a.w - b.w) > eps || abs(a.h - b.h) > eps
    }

    /** Fraction of the slide covered by the object, clipped to the slide; used to skip patches that are too big to cut out. */
    fun area(s: ShapeBox): Float {
        val w = min(1f, s.x + s.w) - max(0f, s.x)
        val h = min(1f, s.y + s.h) - max(0f, s.y)
        return max(0f, w) * max(0f, h)
    }
}
