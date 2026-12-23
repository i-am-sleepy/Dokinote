package app.dokinote.office.ui.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The tabs of the editing ribbon: each one shows its own vertical ribbon of tools. */
enum class EditTab(val label: String) { TEXT("Text"), PARAGRAPH("Paragraph"), EDIT("Edit") }

/**
 * Everything the editor screen shows, kept as Compose state. The activity writes it, the screen only reads it.
 * (Claude A owns the editing tabs; Claude B plugs search, page strips and similar into [EditorScreen]'s extension slots.)
 */
class EditorState {
    var title by mutableStateOf("")
    var subtitle by mutableStateOf("")
    /** A short message card at the top of the page (tap to dismiss); null = none. */
    var status by mutableStateOf<String?>(null)
    /** Opening, preparing, saving: shows a thin progress bar. */
    var busy by mutableStateOf(true)
    var opened by mutableStateOf(false)
    /** A word-processor document: the only kind that can be edited for now. */
    var isText by mutableStateOf(false)
    var editing by mutableStateOf(false)
    var preparing by mutableStateOf(false)
    var saving by mutableStateOf(false)
    var hasReport by mutableStateOf(false)
    /** Something is going on (opening, preparing to edit, saving): shows a thin progress bar. */
    val working: Boolean get() = busy || preparing || saving
    var problems by mutableIntStateOf(0)

    var tab by mutableStateOf(EditTab.TEXT)
    var minimized by mutableStateOf(false)

    // State of the formatting at the caret / selection, as the engine reports it (best effort).
    var bold by mutableStateOf(false)
    var italic by mutableStateOf(false)
    var underline by mutableStateOf(false)
    var strike by mutableStateOf(false)
    var superscript by mutableStateOf(false)
    var subscript by mutableStateOf(false)
    /** 0 left, 1 center, 2 right, 3 justified, -1 unknown. */
    var align by mutableIntStateOf(-1)
    var fontSize by mutableFloatStateOf(0f)

    /** The font at the caret (name as LibreOffice reports it) and the fonts the document uses. */
    var fontName by mutableStateOf("")
    var docFonts by mutableStateOf<List<String>>(emptyList())

    /** On / off of the other character commands ("SmallCaps", "Shadowed", "UnderlineDouble" ...), from the engine. */
    val flags = mutableStateMapOf<String, Boolean>()

    /** The colours last used, shown on the ribbon buttons. */
    var textColor by mutableStateOf("#d32f2f")
    var highlightColor by mutableStateOf("#ffd600")
    var shadeColor by mutableStateOf("#c9daf8")
}

/** What the screen can ask the activity to do. */
interface EditorActions {
    fun back()
    fun toggleEdit()
    /** A LibreOffice UNO command with an optional JSON argument. */
    fun uno(cmd: String, args: String = "")
    fun save()
    fun showReport()
    fun copy(cut: Boolean)
    fun paste()
    fun dismissStatus()

    /** Diagnostic: asks LibreOffice for its Bullets and Numbering dialog and reports what it sends back. */
    fun probeDialogs()

    /** The installed font families (name as spelled, file for a preview); empty until the font scan has run. */
    fun fontFamilies(): List<Pair<String, String>>
}

/** JSON argument of a UNO command that takes one colour (RGB as a long; -1 = automatic / none). */
fun colorArg(param: String, rgb: Int) = "{\"$param\":{\"type\":\"long\",\"value\":\"$rgb\"}}"

fun fontNameArg(name: String) =
    "{\"CharFontName.FamilyName\":{\"type\":\"string\",\"value\":\"${name.replace("\\", "\\\\").replace("\"", "\\\"")}\"}," +
        "\"CharFontName.StyleName\":{\"type\":\"string\",\"value\":\"\"},\"CharFontName.Pitch\":{\"type\":\"long\",\"value\":\"0\"}," +
        "\"CharFontName.CharSet\":{\"type\":\"long\",\"value\":\"-1\"},\"CharFontName.Family\":{\"type\":\"long\",\"value\":\"0\"}}"

/** Character spacing in 1/100 mm (LibreOffice's unit): negative = condensed. */
fun spacingArg(hundredthsMm: Int) = "{\"Spacing\":{\"type\":\"short\",\"value\":\"$hundredthsMm\"}}"

fun fontHeightArg(points: Float) = "{\"FontHeight.Height\":{\"type\":\"float\",\"value\":\"$points\"}}"
