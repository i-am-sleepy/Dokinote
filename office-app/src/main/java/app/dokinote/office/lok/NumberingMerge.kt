package app.dokinote.office.lok

import java.util.Random

/**
 * Carries list (bullet / numbering) definitions from LibreOffice's export into the ORIGINAL numbering.xml.
 *
 * LibreOffice re-numbers every list when it exports, so a numId of B0 / B1 is not a numId of the original. This class
 *  - learns which B0 list is which original list, from paragraphs that are in both ([learn]),
 *  - gives a paragraph whose list changed in B1 an original numId ([resolve]): an existing one when the list and its
 *    definition are unchanged, otherwise a NEW definition copied from B1 (new abstractNum + num, fresh ids and nsid),
 *  - re-points the original lists whose definition was changed in B1 ([redefineAll], e.g. a bullet style applied to an
 *    existing list),
 * and hands back the new numbering.xml ([result]). Pure string work (no Android, no DOM), checked on a desktop JVM.
 * A document that has no numbering.xml, or definitions it cannot copy (picture bullets), makes [resolve] return null:
 * the merge refuses and the app asks the user.
 */
internal class NumberingMerge(origXml: String?, private val b0: String?, private val b1: String?) {
    private var cur: String? = origXml
    private val orig0: String? = origXml
    var changed = false
        private set

    /** B0 numId -> original numId, learned from paragraphs present in both. */
    private val idMap = HashMap<String, String>()
    /** (B0 numId -> (B1 numId -> number of paragraphs seen in both)): LibreOffice renumbers lists on every export. */
    private val votes = HashMap<String, HashMap<String, Int>>()
    private val image = HashMap<String, String>() // B0 numId -> B1 numId (most votes)
    private val inverse = HashMap<String, String>() // B1 numId -> B0 numId
    /** B1 numId -> original numId created during this merge. */
    private val created = HashMap<String, String>()
    private var redefined: Set<String> = emptySet()
    private var nextAbs = 0
    private var nextNum = 0
    private val usedNsid = HashSet<String>()
    private val rnd = Random(0x4C157)

    val usable: Boolean get() = cur != null && b0 != null && b1 != null && cur!!.contains("<w:numbering")

    init {
        cur?.let { x ->
            nextAbs = (Regex("w:abstractNumId=\"(\\d+)\"").findAll(x).maxOfOrNull { it.groupValues[1].toInt() } ?: -1) + 1
            nextNum = (Regex("w:numId=\"(\\d+)\"").findAll(x).maxOfOrNull { it.groupValues[1].toInt() } ?: 0) + 1
            for (m in Regex("<w:nsid w:val=\"([0-9A-Fa-f]+)\"").findAll(x)) usedNsid.add(m.groupValues[1].uppercase())
        }
    }

    // ---------------------------------------------------------------- reading numbering.xml by scanning

    /** numId -> the whole `<w:num ...>...</w:num>` text. */
    private fun nums(x: String): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        var i = x.indexOf("<w:num ")
        while (i >= 0) {
            val end = x.indexOf("</w:num>", i)
            if (end < 0) break
            val tagEnd = x.indexOf('>', i)
            val tag = x.substring(i, tagEnd)
            val k = tag.indexOf("w:numId=\"")
            if (k >= 0) m[tag.substring(k + 9, tag.indexOf('"', k + 9))] = x.substring(i, end + "</w:num>".length)
            i = x.indexOf("<w:num ", end)
        }
        return m
    }

    /** abstractNumId -> the whole `<w:abstractNum ...>...</w:abstractNum>` text. */
    private fun abstracts(x: String): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        var i = x.indexOf("<w:abstractNum ")
        while (i >= 0) {
            val end = x.indexOf("</w:abstractNum>", i)
            if (end < 0) break
            val tag = x.substring(i, x.indexOf('>', i))
            val k = tag.indexOf("w:abstractNumId=\"")
            if (k >= 0) m[tag.substring(k + 17, tag.indexOf('"', k + 17))] = x.substring(i, end + "</w:abstractNum>".length)
            i = x.indexOf("<w:abstractNum ", end)
        }
        return m
    }

    private fun absRef(num: String): String? {
        val k = num.indexOf("<w:abstractNumId w:val=\"")
        if (k < 0) return null
        return num.substring(k + 24, num.indexOf('"', k + 24))
    }

    /** The definition of list [id] in numbering text [x] without ids, nsid and template code: equal when the lists look equal. */
    private fun signature(x: String, id: String): String? {
        val num = nums(x)[id] ?: return null
        val ab = abstracts(x)[absRef(num) ?: return null] ?: return null
        val a = ab.replace(Regex("w:abstractNumId=\"\\d+\""), "").replace(Regex("<w:nsid [^>]*/>"), "").replace(Regex("<w:tmpl [^>]*/>"), "")
        val n = num.replace(Regex("w:numId=\"\\d+\""), "").replace(Regex("<w:abstractNumId [^>]*/>"), "")
        return a + "|" + n
    }

    // ---------------------------------------------------------------- learning and resolving

    /** An original paragraph and its B0 counterpart are in the same list (B0 id [b0Id], original id [origId]). */
    fun learn(b0Id: String, origId: String) {
        idMap.putIfAbsent(b0Id, origId)
    }

    /** A paragraph that exists in B0 and B1 is in list [b0Id] before and [b1Id] after. */
    fun vote(b0Id: String, b1Id: String) {
        val m = votes.getOrPut(b0Id) { HashMap() }
        m[b1Id] = (m[b1Id] ?: 0) + 1
    }

    /** All votes are in: B0 list y is B1 list image[y]. */
    fun settle() {
        val best = HashMap<String, Pair<String, Int>>() // B1 id -> (B0 id, votes)
        for ((y, m) in votes) {
            val top = m.maxByOrNull { it.value } ?: continue
            image[y] = top.key
            val cur = best[top.key]
            if (cur == null || top.value > cur.second) best[top.key] = y to top.value
        }
        for ((x, yv) in best) inverse[x] = yv.first
    }

    /**
     * A paragraph in B0 list [b0Id] and B1 list [b1Id] is in the same, unchanged list: the ids match up through the paragraphs
     * both files have, and the definition is the same (or it is a list of the original, whose redefinition is carried as a whole).
     */
    fun sameList(b0Id: String, b1Id: String): Boolean {
        if (image[b0Id] != b1Id) return false
        if (idMap[b0Id] != null) return true
        val x0 = b0 ?: return true
        val x1 = b1 ?: return true
        return signature(x0, b0Id) == signature(x1, b1Id)
    }

    /** Lists of the original whose definition B1 changed (their paragraphs may not show any change). */
    fun redefineAll(): Boolean {
        val x0 = b0 ?: return true
        val x1 = b1 ?: return true
        if (cur == null) return true
        val set = HashSet<String>()
        for ((y, n) in idMap.toMap()) {
            val x = image[y] ?: continue
            val s0 = signature(x0, y) ?: continue
            val s1 = signature(x1, x) ?: continue
            if (s0 == s1) continue
            set.add(x)
            if (!repoint(n, x)) return false
        }
        redefined = set
        return true
    }

    /** The original numId for B1's list [b1Id]; null when it cannot be carried. */
    fun resolve(b1Id: String): String? {
        if (!usable) return null
        created[b1Id]?.let { return it }
        signature(b1!!, b1Id) ?: return null
        // a list the original already has (found through the paragraphs both files share): its own id
        val y = inverse[b1Id]
        val known = if (y != null) idMap[y] else null
        if (known != null) return known
        // a list that did not exist in the original: add its definition
        val newId = addDefinition(b1Id, null) ?: return null
        created[b1Id] = newId
        return newId
    }

    // ---------------------------------------------------------------- writing

    private fun newNsid(): String {
        while (true) {
            val v = "%08X".format(rnd.nextInt())
            if (usedNsid.add(v)) return v
        }
    }

    /** Copies B1's definition of list [b1Id] into the original with fresh ids; [reuseNumId] replaces that num element instead of adding one. */
    private fun addDefinition(b1Id: String, reuseNumId: String?): String? {
        val x1 = b1 ?: return null
        var x = cur ?: return null
        val num = nums(x1)[b1Id] ?: return null
        val absId = absRef(num) ?: return null
        var ab = abstracts(x1)[absId] ?: return null
        if (ab.contains("w:lvlPicBulletId") || ab.contains("<w:numPicBullet")) return null // picture bullets are not copied
        val newAbs = nextAbs++
        ab = ab.replace(Regex("w:abstractNumId=\"\\d+\""), "w:abstractNumId=\"$newAbs\"")
        ab = ab.replace(Regex("<w:tmpl [^>]*/>"), "")
        ab = if (ab.contains("<w:nsid ")) ab.replace(Regex("<w:nsid [^>]*/>"), "<w:nsid w:val=\"${newNsid()}\"/>")
        else ab.replaceFirst(Regex("(<w:abstractNum [^>]*>)"), "$1<w:nsid w:val=\"${newNsid()}\"/>")
        val numId = reuseNumId ?: (nextNum++).toString()
        var nn = num.replace(Regex("w:numId=\"\\d+\""), "w:numId=\"$numId\"").replace(Regex("<w:abstractNumId w:val=\"\\d+\"/>"), "<w:abstractNumId w:val=\"$newAbs\"/>")
        // abstractNum elements come before all num elements, num elements before numIdMacAtCleanup
        val firstNum = x.indexOf("<w:num ")
        val mac = x.indexOf("<w:numIdMacAtCleanup")
        val close = x.lastIndexOf("</w:numbering>")
        if (close < 0) return null
        val absAt = if (firstNum >= 0) firstNum else if (mac >= 0) mac else close
        x = x.substring(0, absAt) + ab + x.substring(absAt)
        if (reuseNumId != null) {
            val s = x.indexOf("<w:num w:numId=\"$reuseNumId\"")
            val e = if (s >= 0) x.indexOf("</w:num>", s) else -1
            if (s < 0 || e < 0) return null
            x = x.substring(0, s) + nn + x.substring(e + "</w:num>".length)
        } else {
            val macAt = x.indexOf("<w:numIdMacAtCleanup")
            val at = if (macAt >= 0) macAt else x.lastIndexOf("</w:numbering>")
            x = x.substring(0, at) + nn + x.substring(at)
        }
        cur = x
        changed = true
        return numId
    }

    /** Original list [origId] gets B1's definition of B0 list [b0Id] (the user changed the list's style). */
    private fun repoint(origId: String, b0Id: String): Boolean = addDefinition(b0Id, origId) != null

    /** The new numbering.xml, or null when nothing changed. */
    fun result(): String? = if (changed) cur else null
}
