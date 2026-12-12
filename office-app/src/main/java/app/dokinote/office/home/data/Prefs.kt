package app.dokinote.office.home.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.reflect.KProperty

/** Home screen settings. Every property is Compose state and is saved on write (same pattern as the PDF app). */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("home-settings", Context.MODE_PRIVATE)

    class Pref<T>(initial: T, private val sp: SharedPreferences, private val save: SharedPreferences.Editor.(T) -> Unit) {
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

    var themeMode: ThemeMode by choice("themeMode", ThemeMode.SYSTEM) { ThemeMode.valueOf(it) }
    /** Material You colours from the wallpaper (Android 12+); otherwise [accentHue]. */
    var wallpaperColors: Boolean by bool("wallpaperColors", Build.VERSION.SDK_INT >= 31)
    var accentHue: Float by Pref(sp.getFloat("accentHue", 255f), sp) { putFloat("accentHue", it) }

    var gridView: Boolean by bool("gridView", false)
    var sortKey: SortKey by choice("sortKey", SortKey.DATE) { SortKey.valueOf(it) }
    var sortReversed: Boolean by bool("sortReversed", false)
}

/** Starred documents, by path. Main thread only. */
class Stars(context: Context) {
    private val sp = context.getSharedPreferences("home-stars", Context.MODE_PRIVATE)
    var paths by mutableStateOf<Set<String>>(sp.getStringSet("paths", emptySet())?.toSet() ?: emptySet())
        private set

    fun has(path: String) = path in paths

    fun toggle(path: String) = set(if (path in paths) paths - path else paths + path)

    fun renamed(old: String, new: String) {
        if (old in paths) set(paths - old + new)
    }

    fun remove(path: String) {
        if (path in paths) set(paths - path)
    }

    private fun set(next: Set<String>) {
        paths = next
        sp.edit().putStringSet("paths", HashSet(next)).apply()
    }
}

/** One instance of everything the home screen shares. */
class Stores private constructor(ctx: Context) {
    val prefs = Prefs(ctx)
    val recents = Recents(ctx)
    val index = FileIndex(ctx)
    val covers = Thumbnails(ctx)
    val stars = Stars(ctx)

    companion object {
        @Volatile private var inst: Stores? = null
        fun get(ctx: Context): Stores = inst ?: synchronized(this) {
            inst ?: Stores(ctx.applicationContext).also { inst = it }
        }
    }
}
