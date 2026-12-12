package app.dokinote.data

import app.dokinote.annot.OutlineRow
import app.dokinote.engine.OutlineItem
import app.dokinote.engine.PdfOutline

/** Between the engine's outline entries and the rows the outline screen edits. */
object OutlineWrite {
    /** Rows with keys from [firstKey] on. */
    fun rowsOf(items: List<OutlineItem>, firstKey: Long): List<OutlineRow> = items.mapIndexed { i, it ->
        OutlineRow(firstKey + i, it.title, it.page, it.y, it.level, it.num, it.page)
    }

    fun entriesOf(rows: List<OutlineRow>): List<PdfOutline.Entry> =
        rows.map { PdfOutline.Entry(it.num, it.title, it.level, it.page, it.keepsDestination) }

    /** True when every entry of the file's outline can be found again in the file (an empty outline is fine). */
    fun editable(items: List<OutlineItem>): Boolean = items.all { it.num > 0 }
}
