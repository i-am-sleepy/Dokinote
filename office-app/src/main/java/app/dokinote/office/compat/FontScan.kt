package app.dokinote.office.compat

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads the family names out of font files. No Android dependencies, so it can be checked on a desktop JVM.
 *
 * Speed: the first version read every 'name' record with several unbuffered 2-byte reads (thousands of system calls
 * per font, hundreds of fonts on a phone). This one reads the table directory and the whole 'name' table with one
 * read each, and remembers the result per file (path, size, modification time) in a small cache file, so after the
 * first run only new or changed fonts are read.
 */
object FontScan {
    /** A font family as the font file spells it (original case), and a file to draw a preview with. */
    class Family(val name: String, val path: String)

    class Result(val names: Set<String>, val files: Int, val reused: Int, val families: List<Family> = emptyList())

    private class Entry(val path: String, val size: Long, val mtime: Long, val names: List<String>, val families: List<String>)

    private class Both(val names: List<String>, val families: List<String>)

    private const val MAGIC = 0x464E4333 // 'FNC3' (names and families)
    private const val MAX_NAME_TABLE = 2 * 1024 * 1024

    fun isFontFile(name: String): Boolean {
        val n = name.lowercase()
        return n.endsWith(".ttf") || n.endsWith(".otf") || n.endsWith(".ttc") || n.endsWith(".otc")
    }

    /** @param salt changes whenever the cache must be thrown away (for example the phone's build fingerprint). */
    fun scan(dirs: List<File>, cacheFile: File?, salt: String): Result {
        val old = HashMap<String, Entry>()
        if (cacheFile != null) {
            try {
                if (cacheFile.exists()) readCache(cacheFile, salt, old)
            } catch (e: Exception) {
                old.clear()
            }
        }
        val out = HashSet<String>()
        val fams = LinkedHashMap<String, Family>()
        val fresh = ArrayList<Entry>()
        var reused = 0
        for (d in dirs) {
            val files = d.listFiles() ?: continue
            for (f in files) {
                if (!isFontFile(f.name)) continue
                val size = f.length()
                val mtime = f.lastModified()
                val e = old[f.path]
                val both = if (e != null && e.size == size && e.mtime == mtime) {
                    reused++
                    Both(e.names, e.families)
                } else {
                    readBoth(f)
                }
                fresh.add(Entry(f.path, size, mtime, both.names, both.families))
                out.addAll(both.names)
                for (fam in both.families) fams.putIfAbsent(fam.lowercase(), Family(fam, f.path))
            }
        }
        if (cacheFile != null && (reused != fresh.size || old.size != fresh.size)) {
            try {
                writeCache(cacheFile, salt, fresh)
            } catch (e: Exception) {
                // the cache only saves time; ignore a failed write
            }
        }
        return Result(out, fresh.size, reused, fams.values.sortedBy { it.name.lowercase() })
    }

    private fun readCache(f: File, salt: String, into: MutableMap<String, Entry>) {
        DataInputStream(f.inputStream().buffered(64 * 1024)).use { s ->
            if (s.readInt() != MAGIC) return
            if (s.readUTF() != salt) return
            val n = s.readInt()
            if (n < 0 || n > 100_000) return
            for (i in 0 until n) {
                val path = s.readUTF()
                val size = s.readLong()
                val mtime = s.readLong()
                val k = s.readInt()
                if (k < 0 || k > 10_000) return
                val names = ArrayList<String>(k)
                for (j in 0 until k) names.add(s.readUTF())
                val kf = s.readInt()
                if (kf < 0 || kf > 10_000) return
                val fam = ArrayList<String>(kf)
                for (j in 0 until kf) fam.add(s.readUTF())
                into[path] = Entry(path, size, mtime, names, fam)
            }
        }
    }

    private fun writeCache(f: File, salt: String, entries: List<Entry>) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered(64 * 1024)).use { s ->
            s.writeInt(MAGIC)
            s.writeUTF(salt)
            s.writeInt(entries.size)
            for (e in entries) {
                s.writeUTF(e.path)
                s.writeLong(e.size)
                s.writeLong(e.mtime)
                s.writeInt(e.names.size)
                for (n in e.names) s.writeUTF(n)
                s.writeInt(e.families.size)
                for (n in e.families) s.writeUTF(n)
            }
        }
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    /** Lower-case family (id 1), typographic family (16) and full name (4) of every font in the file. */
    fun readNames(f: File): List<String> = readBoth(f).names

    /** Names for matching (lower case, all of them) and the family names as the font spells them (for a font list). */
    private fun readBoth(f: File): Both {
        val out = LinkedHashSet<String>()
        val families = LinkedHashSet<String>()
        try {
            RandomAccessFile(f, "r").use { r ->
                val fileLen = r.length()
                val offsets = ArrayList<Long>()
                val head = ByteArray(12)
                r.readFully(head)
                val hb = ByteBuffer.wrap(head).order(ByteOrder.BIG_ENDIAN)
                if (hb.getInt(0) == 0x74746366) { // 'ttcf'
                    val n = minOf(hb.getInt(8), 16)
                    if (n > 0) {
                        val tb = ByteArray(n * 4)
                        r.readFully(tb)
                        val b = ByteBuffer.wrap(tb).order(ByteOrder.BIG_ENDIAN)
                        for (i in 0 until n) offsets.add(b.getInt(i * 4).toLong() and 0xFFFFFFFFL)
                    }
                } else {
                    offsets.add(0L)
                }
                for (off in offsets) {
                    if (off + 12 > fileLen) continue
                    r.seek(off)
                    val oh = ByteArray(12)
                    r.readFully(oh)
                    val numTables = ((oh[4].toInt() and 0xFF) shl 8) or (oh[5].toInt() and 0xFF)
                    if (numTables <= 0 || numTables > 4096) continue
                    val dir = ByteArray(numTables * 16)
                    r.readFully(dir)
                    val db = ByteBuffer.wrap(dir).order(ByteOrder.BIG_ENDIAN)
                    var nameOff = -1L
                    var nameLen = 0L
                    for (i in 0 until numTables) {
                        if (db.getInt(i * 16) == 0x6E616D65) { // 'name'
                            nameOff = db.getInt(i * 16 + 8).toLong() and 0xFFFFFFFFL
                            nameLen = db.getInt(i * 16 + 12).toLong() and 0xFFFFFFFFL
                            break
                        }
                    }
                    if (nameOff < 0 || nameOff + 6 > fileLen) continue
                    val len = minOf(nameLen, fileLen - nameOff, MAX_NAME_TABLE.toLong()).toInt()
                    if (len < 6) continue
                    val nt = ByteArray(len)
                    r.seek(nameOff)
                    r.readFully(nt)
                    val nb = ByteBuffer.wrap(nt).order(ByteOrder.BIG_ENDIAN)
                    val count = nb.getShort(2).toInt() and 0xFFFF
                    val strOff = nb.getShort(4).toInt() and 0xFFFF
                    var fam1: String? = null
                    var fam16: String? = null
                    for (i in 0 until count) {
                        val rec = 6 + i * 12
                        if (rec + 12 > len) break
                        val platform = nb.getShort(rec).toInt() and 0xFFFF
                        val nameId = nb.getShort(rec + 6).toInt() and 0xFFFF
                        val sl = nb.getShort(rec + 8).toInt() and 0xFFFF
                        val so = nb.getShort(rec + 10).toInt() and 0xFFFF
                        if ((nameId == 1 || nameId == 16 || nameId == 4) && sl in 1..200) {
                            val s0 = strOff + so
                            if (s0 + sl > len) continue
                            val s = if (platform == 3 || platform == 0) {
                                String(nt, s0, sl, Charsets.UTF_16BE)
                            } else {
                                String(nt, s0, sl, Charsets.ISO_8859_1)
                            }
                            val t = s.trim()
                            if (t.isNotEmpty()) {
                                out.add(t.lowercase())
                                if (nameId == 1 && (fam1 == null || platform == 3)) fam1 = t
                                if (nameId == 16 && (fam16 == null || platform == 3)) fam16 = t
                            }
                        }
                    }
                    (fam16 ?: fam1)?.let { families.add(it) }
                }
            }
        } catch (e: Exception) {
            // unreadable or unusual font file: use whatever was read
        }
        return Both(out.toList(), families.toList())
    }
}
