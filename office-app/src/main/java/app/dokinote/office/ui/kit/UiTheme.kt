package app.dokinote.office.ui.kit

import android.app.Activity
import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Which edge the vertical ribbon sits on (left-handed users). */
enum class RibbonSide { RIGHT, LEFT }

/**
 * Look and feel settings of the Office app, shared by every screen (same options as the Dokinote PDF app). Backed by
 * SharedPreferences "office-ui"; each property is Compose state, so changing one re-themes the screen at once.
 */
class UiPrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("office-ui", Context.MODE_PRIVATE)

    private val mode = mutableStateOf(runCatching { ThemeMode.valueOf(sp.getString("themeMode", "SYSTEM")!!) }.getOrDefault(ThemeMode.SYSTEM))
    var themeMode: ThemeMode
        get() = mode.value
        set(v) { mode.value = v; sp.edit().putString("themeMode", v.name).apply() }

    private val black = mutableStateOf(sp.getBoolean("trueBlack", false))
    var trueBlack: Boolean
        get() = black.value
        set(v) { black.value = v; sp.edit().putBoolean("trueBlack", v).apply() }

    private val wall = mutableStateOf(sp.getBoolean("wallpaperColors", Build.VERSION.SDK_INT >= 31))
    /** Material You colours from the wallpaper (Android 12+); otherwise [accentHue]. */
    var wallpaperColors: Boolean
        get() = wall.value
        set(v) { wall.value = v; sp.edit().putBoolean("wallpaperColors", v).apply() }

    private val hue = mutableStateOf(sp.getFloat("accentHue", 285f))
    var accentHue: Float
        get() = hue.value
        set(v) { hue.value = v; sp.edit().putFloat("accentHue", v).apply() }

    private val side = mutableStateOf(runCatching { RibbonSide.valueOf(sp.getString("ribbonSide", "RIGHT")!!) }.getOrDefault(RibbonSide.RIGHT))
    var ribbonSide: RibbonSide
        get() = side.value
        set(v) { side.value = v; sp.edit().putString("ribbonSide", v.name).apply() }

    private val recent = mutableStateOf(sp.getString("recentColors", "") ?: "")
    private val fav = mutableStateOf(sp.getString("favoriteColors", "") ?: "")
    /** Colours (#rrggbb) the user chose lately and kept as favourites, comma separated in storage. */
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

@Composable
fun isDark(prefs: UiPrefs): Boolean = when (prefs.themeMode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

/** Material 3 theme: wallpaper colours or a custom accent hue, light / dark / true black. */
@Composable
fun OfficeTheme(prefs: UiPrefs, content: @Composable () -> Unit) {
    val dark = isDark(prefs)
    val context = LocalContext.current
    val base: ColorScheme = if (prefs.wallpaperColors && Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        val hue = prefs.accentHue
        remember(hue, dark) { accentScheme(hue, dark) }
    }
    val scheme = if (dark && prefs.trueBlack) base.trueBlack() else base

    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        val bars = WindowCompat.getInsetsController(window, view)
        bars.isAppearanceLightStatusBars = !dark
        bars.isAppearanceLightNavigationBars = !dark
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

private fun ColorScheme.trueBlack(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF080808),
    surfaceContainer = Color(0xFF0D0D0D),
    surfaceContainerHigh = Color(0xFF151515),
    surfaceContainerHighest = Color(0xFF1E1E1E),
    surfaceBright = Color(0xFF262626),
)

/** A colour of the given LCh hue / chroma at lightness [tone] (0..100), chroma reduced until it fits sRGB. */
fun toneColor(hue: Float, chroma: Double, tone: Double): Color {
    val angle = Math.toRadians(hue.toDouble())
    var c = chroma
    val lab = DoubleArray(3)
    while (true) {
        val a = c * cos(angle)
        val b = c * sin(angle)
        val argb = ColorUtils.LABToColor(tone, a, b)
        ColorUtils.colorToLAB(argb, lab)
        if (c < 2.0 || hypot(lab[1] - a, lab[2] - b) < 3.0) return Color(argb)
        c *= 0.9
    }
}

private fun accentScheme(hue: Float, dark: Boolean): ColorScheme {
    fun p(t: Int) = toneColor(hue, 48.0, t.toDouble())
    fun s(t: Int) = toneColor(hue, 16.0, t.toDouble())
    fun r(t: Int) = toneColor((hue + 60f) % 360f, 28.0, t.toDouble())
    fun n(t: Int) = toneColor(hue, 3.0, t.toDouble())
    fun v(t: Int) = toneColor(hue, 8.0, t.toDouble())
    return if (dark) darkColorScheme(
        primary = p(80), onPrimary = p(20), primaryContainer = p(30), onPrimaryContainer = p(90),
        secondary = s(80), onSecondary = s(20), secondaryContainer = s(30), onSecondaryContainer = s(90),
        tertiary = r(80), onTertiary = r(20), tertiaryContainer = r(30), onTertiaryContainer = r(90),
        background = n(6), onBackground = n(90), surface = n(6), onSurface = n(90),
        surfaceVariant = v(30), onSurfaceVariant = v(80), outline = v(60), outlineVariant = v(30),
        surfaceDim = n(6), surfaceBright = n(24), surfaceContainerLowest = n(4), surfaceContainerLow = n(10),
        surfaceContainer = n(12), surfaceContainerHigh = n(17), surfaceContainerHighest = n(22),
        inverseSurface = n(90), inverseOnSurface = n(20), inversePrimary = p(40), surfaceTint = p(80),
    ) else lightColorScheme(
        primary = p(40), onPrimary = p(100), primaryContainer = p(90), onPrimaryContainer = p(20),
        secondary = s(40), onSecondary = s(100), secondaryContainer = s(90), onSecondaryContainer = s(20),
        tertiary = r(40), onTertiary = r(100), tertiaryContainer = r(90), onTertiaryContainer = r(20),
        background = n(98), onBackground = n(10), surface = n(98), onSurface = n(10),
        surfaceVariant = v(90), onSurfaceVariant = v(30), outline = v(50), outlineVariant = v(80),
        surfaceDim = n(87), surfaceBright = n(98), surfaceContainerLowest = n(100), surfaceContainerLow = n(96),
        surfaceContainer = n(94), surfaceContainerHigh = n(92), surfaceContainerHighest = n(90),
        inverseSurface = n(20), inverseOnSurface = n(95), inversePrimary = p(80), surfaceTint = p(40),
    )
}
