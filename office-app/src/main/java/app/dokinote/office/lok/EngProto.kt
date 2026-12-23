package app.dokinote.office.lok

/** Messenger protocol of the viewer engine service (UI process <-> `:lok`). Plain constants only. */
object EngProto {
    const val OPEN = 11    // UI -> engine: path, shm, big, slotBytes, slots
    const val RENDER = 12  // UI -> engine: id, slot (-1 = big slot), part, x, y, twW, twH, pxW, pxH
    const val CLOSE = 13   // UI -> engine: destroy the document
    const val OPENED = 21  // engine -> UI: ok, error, type, parts, w, h, loadMs, repaired
    const val TILE = 22    // engine -> UI: id, slot, ok, ms10, error
    const val SAVED = 23   // engine -> UI: ok, ms, bytes, error, merged, mergeNote
    const val CB = 24      // engine -> UI: signal, payload (cursor, selection, invalidation, size)
    const val TEXT = 14    // UI -> engine: text typed
    const val KEY = 15     // UI -> engine: key, mod (special key press + release)
    const val MOUSE = 16   // UI -> engine: type, x, y (twips), count
    const val UNO = 17     // UI -> engine: cmd, args
    const val ZOOM = 18    // UI -> engine: tw (tile width in twips for a 256 px tile)
    const val SAVE = 19    // UI -> engine: path, fmt
    const val BASELINE = 25  // UI -> engine: export the unedited document (baseline for the non-destructive save)
    const val BASELINED = 26 // engine -> UI: ok, ms, error
    const val DIAG = 34         // UI -> engine: on (forward every LibreOffice callback, for the dialog probe)
    const val SAVECHOICE = 32   // UI -> engine: path, accept: finish the pending lossy save (copy LibreOffice's export to path) or drop it
    const val SAVEDECISION = 33 // engine -> UI: mergeNote, ms: the edit cannot be merged into the original, the user must choose
    const val COPYTEXT = 29  // UI -> engine: read the selected text (reply COPIED)
    const val COPIED = 30    // engine -> UI: text
    const val PASTE = 31     // UI -> engine: paste plain text (text)
    const val SELHANDLE = 28 // UI -> engine: move a text selection handle: type (0 start, 1 end), x, y (twips)
    const val PREWARM = 27   // UI -> engine: start LibreOffice now (no reply), so the later OPEN does not wait for it

    // com.sun.star.awt.Key values LibreOffice expects for special keys
    const val KEY_DOWN = 1024
    const val KEY_UP = 1025
    const val KEY_LEFT = 1026
    const val KEY_RIGHT = 1027
    const val KEY_HOME = 1028
    const val KEY_END = 1029
    const val KEY_PAGEUP = 1030
    const val KEY_PAGEDOWN = 1031
    const val KEY_RETURN = 1280
    const val KEY_TAB = 1282
    const val KEY_BACKSPACE = 1283
    const val KEY_DELETE = 1286

    const val DOCTYPE_TEXT = 0
    const val DOCTYPE_PRESENTATION = 2
}
