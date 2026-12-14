package app.dokinote.office.ui.kit

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/** Which edge the vertical ribbon sits on (left-handed users). */
enum class RibbonSide { RIGHT, LEFT }

/**
 * Settings of the editing screen only (the look of the whole app, theme / accent / wallpaper colours, is the home
 * screen's `Prefs`, so both screens always match). Each property is Compose state and is saved on write.
 */
class EditorPrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("office-editor", Context.MODE_PRIVATE)

    private val side = mutableStateOf(runCatching { RibbonSide.valueOf(sp.getString("ribbonSide", "RIGHT")!!) }.getOrDefault(RibbonSide.RIGHT))
    var ribbonSide: RibbonSide
        get() = side.value
        set(v) { side.value = v; sp.edit().putString("ribbonSide", v.name).apply() }

    private val stats = mutableStateOf(sp.getBoolean("showStats", false))
    /** Draws the zoom / tile statistics over the page (for finding rendering problems). */
    var showStats: Boolean
        get() = stats.value
        set(v) { stats.value = v; sp.edit().putBoolean("showStats", v).apply() }

    private val fonts = mutableStateOf(sp.getString("recentFonts", "") ?: "")

    /** Fonts the user picked lately (names, newest first, separated by '|' in storage). */
    var recentFonts: List<String>
        get() = fonts.value.split('|').filter { it.isNotBlank() }
        set(v) { fonts.value = v.joinToString("|"); sp.edit().putString("recentFonts", fonts.value).apply() }

    fun addRecentFont(name: String) {
        recentFonts = (listOf(name) + recentFonts.filter { !it.equals(name, true) }).take(8)
    }

    private val recent = mutableStateOf(sp.getString("recentColors", "") ?: "")
    private val fav = mutableStateOf(sp.getString("favoriteColors", "") ?: "")

    /** Colours (#rrggbb) used lately / kept as favourites; comma separated in storage. */
    var recentColors: List<String>
        get() = recent.value.split(',').filter { it.isNotBlank() }
        set(v) { recent.value = v.joinToString(","); sp.edit().putString("recentColors", recent.value).apply() }
    var favoriteColors: List<String>
        get() = fav.value.split(',').filter { it.isNotBlank() }
        set(v) { fav.value = v.joinToString(","); sp.edit().putString("favoriteColors", fav.value).apply() }

    fun addRecent(hex: String) {
        recentColors = (listOf(hex.lowercase()) + recentColors.filter { !it.equals(hex, true) }).take(14)
    }

    fun toggleFavorite(hex: String) {
        val h = hex.lowercase()
        favoriteColors = if (favoriteColors.any { it.equals(h, true) }) favoriteColors.filter { !it.equals(h, true) } else (favoriteColors + h).take(14)
    }
}
