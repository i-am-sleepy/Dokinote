package app.dokinote.engine

import app.dokinote.annot.PageText
import app.dokinote.annot.PageTextBuilder
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Quad
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.StructuredTextWalker

/** Reads the text of one MuPDF page into the engine-independent [PageText] (query thread only). */
internal object PageTextLoader {
    fun load(page: Page, index: Int): PageText {
        val b = page.getBounds()
        val w = (b.x1 - b.x0).takeIf { it > 0f } ?: 1f
        val h = (b.y1 - b.y0).takeIf { it > 0f } ?: 1f
        val builder = PageTextBuilder(index)
        val st = page.toStructuredText()
        try {
            st.walk(object : StructuredTextWalker {
                override fun onImageBlock(bbox: Rect?, transform: Matrix?, image: Image?) {}
                override fun beginTextBlock(bbox: Rect?, flags: Int) = builder.beginBlock()
                override fun endTextBlock() {}
                override fun beginLine(bbox: Rect?, wmode: Int, dir: Point?) = builder.beginLine()
                override fun endLine() = builder.endLine()
                override fun onChar(
                    c: Int, origin: Point?, font: Font?, size: Float, q: Quad?, argb: Int, flags: Int, bidi: Int,
                ) {
                    if (q == null) return
                    if (q.ul_x.isNaN() || q.ul_y.isNaN() || q.ur_x.isNaN() || q.ur_y.isNaN() ||
                        q.ll_x.isNaN() || q.ll_y.isNaN() || q.lr_x.isNaN() || q.lr_y.isNaN()
                    ) return
                    builder.addChar(
                        c,
                        (q.ul_x - b.x0) / w, (q.ul_y - b.y0) / h, (q.ur_x - b.x0) / w, (q.ur_y - b.y0) / h,
                        (q.ll_x - b.x0) / w, (q.ll_y - b.y0) / h, (q.lr_x - b.x0) / w, (q.lr_y - b.y0) / h,
                        baseline = origin?.let { (it.y - b.y0) / h } ?: Float.NaN,
                        em = if (size > 0f) size / h else Float.NaN,
                    )
                }
                override fun beginStruct(standard: String?, raw: String?, index: Int) {}
                override fun endStruct() {}
                override fun onVector(bbox: Rect?, info: StructuredTextWalker.VectorInfo?, argb: Int) {}
            })
        } finally {
            st.destroy()
        }
        return builder.build()
    }
}
