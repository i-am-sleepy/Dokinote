package app.dokinote.data

import android.content.Context

/**
 * Process-wide state. Several activities can exist at once (documents opened from other apps), and they must
 * share one copy of the settings, recents, file index and cover threads.
 */
class Stores private constructor(context: Context) {
    val prefs = Prefs(context)
    val recents = Recents(context)
    val index = FileIndex(context)
    val covers = Thumbnails(context)
    val bookmarks = BookmarkStore(context)

    companion object {
        private var instance: Stores? = null

        /** Main thread only. */
        fun get(context: Context): Stores =
            instance ?: Stores(context.applicationContext).also { instance = it }
    }
}
