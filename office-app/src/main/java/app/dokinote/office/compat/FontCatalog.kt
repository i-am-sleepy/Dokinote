package app.dokinote.office.compat

import android.content.Context
import java.io.File
import java.io.RandomAccessFile

/**
 * Names of the font families this phone can give the engine: Android's own fonts, the fonts bundled with the engine
 * (Carlito, Caladea, Liberation, ...) and fonts the user added. Read straight from the font files' 'name' tables, so it
 * does not depend on any Android text API. Names are lower-case. Family (id 1), typographic family (16) and full name
 * (4) are all included, because documents refer to fonts by any of them.
 */
object FontCatalog {
    @Volatile private var cache: Set<String>? = null

    fun invalidate() {
        cache = null
    }

    fun installed(ctx: Context): Set<String> {
        cache?.let { return it }
        val out = HashSet<String>()
        val dirs = listOf(
            File("/system/fonts"), File("/system_ext/fonts"), File("/product/fonts"), File("/vendor/fonts"),
            File(ctx.applicationInfo.dataDir, "user/fonts"),
        )
        for (d in dirs) {
            val files = d.listFiles() ?: continue
            for (f in files) {
                val n = f.name.lowercase()
                if (n.endsWith(".ttf") || n.endsWith(".otf") || n.endsWith(".ttc") || n.endsWith(".otc")) readNames(f, out)
            }
        }
        cache = out
        return out
    }

    private fun readNames(f: File, out: MutableSet<String>) {
        try {
            RandomAccessFile(f, "r").use { r ->
                val offsets = ArrayList<Long>()
                val tag = r.readInt()
                if (tag == 0x74746366) { // 'ttcf'
                    r.readInt()
                    val n = minOf(r.readInt(), 16)
                    for (i in 0 until n) offsets.add(r.readInt().toLong() and 0xFFFFFFFFL)
                } else {
                    offsets.add(0L)
                }
                for (off in offsets) {
                    r.seek(off + 4)
                    val numTables = r.readUnsignedShort()
                    r.skipBytes(6)
                    var nameOff = -1L
                    for (i in 0 until numTables) {
                        val t = r.readInt()
                        r.readInt()
                        val o = r.readInt().toLong() and 0xFFFFFFFFL
                        r.readInt()
                        if (t == 0x6E616D65) nameOff = o // 'name'
                    }
                    if (nameOff < 0) continue
                    r.seek(nameOff)
                    r.readUnsignedShort()
                    val count = r.readUnsignedShort()
                    val strOff = r.readUnsignedShort()
                    for (i in 0 until count) {
                        r.seek(nameOff + 6 + i * 12L)
                        val platform = r.readUnsignedShort()
                        r.readUnsignedShort()
                        r.readUnsignedShort()
                        val nameId = r.readUnsignedShort()
                        val len = r.readUnsignedShort()
                        val so = r.readUnsignedShort()
                        if ((nameId == 1 || nameId == 16 || nameId == 4) && len in 1..200) {
                            r.seek(nameOff + strOff + so)
                            val b = ByteArray(len)
                            r.readFully(b)
                            val s = if (platform == 3 || platform == 0) String(b, Charsets.UTF_16BE) else String(b, Charsets.ISO_8859_1)
                            val t = s.trim()
                            if (t.isNotEmpty()) out.add(t.lowercase())
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // unreadable or unusual font file: skip it
        }
    }
}
