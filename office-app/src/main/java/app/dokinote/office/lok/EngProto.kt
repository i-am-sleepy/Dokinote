package app.dokinote.office.lok

/** Messenger protocol of the viewer engine service (UI process <-> `:lok`). Plain constants only. */
object EngProto {
    const val OPEN = 11    // UI -> engine: path, shm, big, slotBytes, slots
    const val RENDER = 12  // UI -> engine: id, slot (-1 = big slot), part, x, y, twW, twH, pxW, pxH
    const val CLOSE = 13   // UI -> engine: destroy the document
    const val OPENED = 21  // engine -> UI: ok, error, type, parts, w, h, loadMs, repaired
    const val TILE = 22    // engine -> UI: id, slot, ok, ms10, error

    const val DOCTYPE_TEXT = 0
    const val DOCTYPE_PRESENTATION = 2
}
