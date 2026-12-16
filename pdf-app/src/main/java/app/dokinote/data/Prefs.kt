package app.dokinote.data

import app.dokinote.annot.Marks
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.runtime.mutableStateOf
import kotlin.reflect.KProperty

enum class ThemeMode { SYSTEM, LIGHT, DARK }
enum class ScrollMode { CONTINUOUS, PAGED }
enum class PageTheme { WHITE, SEPIA, NIGHT }
enum class SortKey { DATE, NAME, SIZE }
/** How passages already extracted to the notes are marked on the page. */
enum class ExtractMark { WASH, BAR, CORNERS, BAR_CORNERS, DOTS }

/** All settings. Every property is Compose state and is saved on write. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    class Pref<T>(
        initial: T,
        private val sp: SharedPreferences,
        private val save: SharedPreferences.Editor.(T) -> Unit,
    ) {
        private val state = mutableStateOf(initial)
        operator fun getValue(owner: Any?, property: KProperty<*>): T = state.value
        operator fun setValue(owner: Any?, property: KProperty<*>, value: T) {
            state.value = value
            val editor = sp.edit()
            editor.save(value)
            editor.apply()
        }
    }

    private fun bool(key: String, default: Boolean) = Pref(sp.getBoolean(key, default), sp) { putBoolean(key, it) }

    private fun <E : Enum<E>> choice(key: String, default: E, parse: (String) -> E): Pref<E> {
        val stored = sp.getString(key, null)?.let { runCatching { parse(it) }.getOrNull() }
        return Pref(stored ?: default, sp) { putString(key, it.name) }
    }

    // Appearance
    var themeMode: ThemeMode by choice("themeMode", ThemeMode.SYSTEM) { ThemeMode.valueOf(it) }
    var trueBlack: Boolean by bool("trueBlack", false)
    /** Material You colours from the wallpaper (Android 12+); otherwise [accentHue]. */
    var wallpaperColors: Boolean by bool("wallpaperColors", Build.VERSION.SDK_INT >= 31)
    var accentHue: Float by Pref(sp.getFloat("accentHue", 285f), sp) { putFloat("accentHue", it) }

    // File browser
    var gridView: Boolean by bool("gridView", false)
    var sortKey: SortKey by choice("sortKey", SortKey.DATE) { SortKey.valueOf(it) }
    var sortReversed: Boolean by bool("sortReversed", false)

    // Viewer
    var scrollMode: ScrollMode by choice("scrollMode", ScrollMode.CONTINUOUS) { ScrollMode.valueOf(it) }
    var pageTheme: PageTheme by choice("pageTheme", PageTheme.WHITE) { PageTheme.valueOf(it) }
    var keepScreenOn: Boolean by bool("keepScreenOn", false)
    var sharpRendering: Boolean by bool("sharpRendering", false)

    // Notes (annotation track): the Obsidian vault folder; empty = not chosen yet.
    /** Dotted underline under passages already extracted to the notes. */
    var showMarks: Boolean by bool("showMarks", true)
    /** The look of that mark: a faint wash behind the text (default), a bar in the margin, corner brackets, both, or dots. */
    var extractMark: ExtractMark by choice("extractMark", ExtractMark.WASH) { ExtractMark.valueOf(it) }
    /** Strikethrough marks also get a ~~block~~ in the note (off: they live in the PDF and the vault only). */
    var strikeInNotes: Boolean by bool("strikeInNotes", false)
    /** Highlights, underlines, strikethroughs and squiggly underlines that other apps put into a PDF become Dokinote marks when it is opened. */
    var importExternal: Boolean by bool("importExternal", true)
    /** Such imported marks also get blocks in the notes (off: they are editable marks in the PDF and the vault only). */
    var importToNotes: Boolean by bool("importToNotes", false)
    /** Ask before deleting a single text (an extract or a row of a note). Whole lists and "delete all" always ask. */
    var confirmDelete: Boolean by bool("confirmDelete", true)
    /** A list as printed ("1. … 2. …", bullets) extracted as a list becomes one item per printed item. */
    var splitLists: Boolean by bool("splitLists", true)
    /** Colour and strength the annotate brushes were last used with, per mark type (see [Marks]). */
    fun markColor(type: String): String = sp.getString("markColor.$type", null) ?: Marks.defaultColor(type)
    fun markOpacity(type: String): Int = sp.getInt("markOpacity.$type", Marks.defaultOpacity(type))
    fun saveMark(type: String, color: String, opacity: Int) {
        sp.edit().putString("markColor.$type", color).putInt("markOpacity.$type", opacity).apply()
    }

    /** Colours of the colour window, `#rrggbb` separated by commas, newest first (recent) / in the order added (favourites). */
    var recentColors: String by Pref(sp.getString("recentColors", "") ?: "", sp) { putString("recentColors", it) }
    var favoriteColors: String by Pref(sp.getString("favoriteColors", "") ?: "", sp) { putString("favoriteColors", it) }

    /** The note the last extract of one PDF went into (kept per PDF, [key] is its path): a topic note id, or empty for the PDF's own note. */
    fun lastTopicOf(key: String): String = sp.getString("lastTopic:$key", "") ?: ""
    fun setLastTopic(key: String, id: String) {
        sp.edit().putString("lastTopic:$key", id).apply()
    }
    /** Mirrors the page, selection and extracted passages into the vault for the Obsidian plugin (see LiveMirror). */
    var liveObsidian: Boolean by bool("liveObsidian", false)
    var vaultPath: String by Pref(sp.getString("vaultPath", "") ?: "", sp) { putString("vaultPath", it) }

    /** Names this phone in revision records; created once. */
    val deviceId: String
        get() = sp.getString("deviceId", null) ?: app.dokinote.annot.Ids.newId().take(8).also { sp.edit().putString("deviceId", it).apply() }
}
