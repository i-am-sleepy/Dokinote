package app.dokinote.engine

import android.graphics.Bitmap
import android.util.LruCache

/**
 * One tile of one page rasterised at [width] x [height] px (the whole page). [col] = -1 marks the low-res
 * whole-page preview. Height is part of the key so tiles made before a page size was known are never reused.
 */
data class TileKey(val page: Int, val width: Int, val height: Int, val col: Int, val row: Int)

class RenderJob(
    val key: TileKey,
    /** Tile rectangle inside the page raster. */
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    /** Lower renders first. */
    val priority: Float,
)

/**
 * Bitmap LRU. Main thread only. Bitmaps are deliberately NOT recycled on eviction:
 * a hardware-accelerated canvas may still reference them; the GC frees them.
 */
class TileCache(maxBytes: Int) : LruCache<TileKey, Bitmap>(maxBytes) {
    override fun sizeOf(key: TileKey, value: Bitmap): Int = value.allocationByteCount
}
