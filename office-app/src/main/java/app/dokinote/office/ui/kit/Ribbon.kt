package app.dokinote.office.ui.kit

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay

/**
 * Icons for the four text marks: a letter A carrying the mark. Drawn here from plain strokes (not copied from any app);
 * the other ribbon icons are Material Symbols in [app.dokinote.ui.Icons].
 */
object MarkIcons {
    private val ink = SolidColor(Color.Black)

    private fun build(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(block).build()

    private fun ImageVector.Builder.letter(crossbar: Boolean) {
        path(stroke = ink, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(6.5f, 16.5f)
            lineTo(12f, 5f)
            lineTo(17.5f, 16.5f)
            if (crossbar) {
                moveTo(8.5f, 12.2f)
                lineTo(15.5f, 12.2f)
            }
        }
    }

    val Highlight: ImageVector by lazy {
        build("MarkHighlight") {
            path(fill = ink, fillAlpha = 0.35f) {
                moveTo(3f, 3.5f)
                lineTo(21f, 3.5f)
                lineTo(21f, 19.5f)
                lineTo(3f, 19.5f)
                close()
            }
            letter(crossbar = true)
        }
    }

    val Underline: ImageVector by lazy {
        build("MarkUnderline") {
            letter(crossbar = true)
            path(stroke = ink, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
                moveTo(4f, 20.5f)
                lineTo(20f, 20.5f)
            }
        }
    }

    val Squiggly: ImageVector by lazy {
        build("MarkSquiggly") {
            letter(crossbar = true)
            path(stroke = ink, strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 20.5f)
                quadTo(5.5f, 18.4f, 7f, 20.5f)
                reflectiveQuadTo(10f, 20.5f)
                reflectiveQuadTo(13f, 20.5f)
                reflectiveQuadTo(16f, 20.5f)
                reflectiveQuadTo(19f, 20.5f)
            }
        }
    }

    val Strike: ImageVector by lazy {
        build("MarkStrike") {
            letter(crossbar = false)
            path(stroke = ink, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
                moveTo(3.5f, 12.5f)
                lineTo(20.5f, 12.5f)
            }
        }
    }
}

/** Where a long-press hint appears relative to its button. */
enum class HintSide { ABOVE, LEFT, RIGHT }

private class HintPosition(private val side: HintSide, private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ): IntOffset {
        val x: Int
        val y: Int
        if (side == HintSide.ABOVE) {
            x = anchorBounds.center.x - popupContentSize.width / 2
            y = anchorBounds.top - popupContentSize.height - gap
        } else if (side == HintSide.RIGHT) {
            x = anchorBounds.right + gap
            y = anchorBounds.center.y - popupContentSize.height / 2
        } else {
            x = anchorBounds.left - popupContentSize.width - gap
            y = anchorBounds.center.y - popupContentSize.height / 2
        }
        return IntOffset(
            x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
        )
    }
}

/**
 * A nested window opens to the left of its button, vertically centred on it, or above it ([HintSide.ABOVE], horizontally
 * centred), and is kept on screen.
 */
private class WindowPosition(private val side: HintSide, private val gap: Int, private val margin: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin)
        val maxY = (windowSize.height - popupContentSize.height - margin).coerceAtLeast(margin)
        if (side == HintSide.ABOVE) {
            return IntOffset(
                (anchorBounds.center.x - popupContentSize.width / 2).coerceIn(margin, maxX),
                (anchorBounds.top - popupContentSize.height - gap).coerceIn(margin, maxY),
            )
        }
        val y = (anchorBounds.center.y - popupContentSize.height / 2).coerceIn(margin, maxY)
        if (side == HintSide.RIGHT) return IntOffset((anchorBounds.right + gap).coerceAtMost(maxX), y)
        val x = (anchorBounds.left - popupContentSize.width - gap).coerceAtLeast(margin)
        return IntOffset(x, y)
    }
}

@Composable
private fun HintPopup(text: String, side: HintSide, onDone: () -> Unit) {
    val gap = with(LocalDensity.current) { 10.dp.roundToPx() }
    LaunchedEffect(Unit) {
        delay(1600)
        onDone()
    }
    Popup(
        popupPositionProvider = remember(side, gap) { HintPosition(side, gap) },
        properties = PopupProperties(focusable = false, clippingEnabled = false),
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            shadowElevation = 4.dp,
        ) {
            Text(text, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/**
 * A ribbon button: a tap does [onClick], a long press shows [label] next to the button (the name of the tool).
 * [content] may also hold a nested window anchored to this button (see [SideWindow]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RibbonButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    hint: HintSide = HintSide.ABOVE,
    shape: Shape = RoundedCornerShape(12.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    var showHint by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val fg = when {
        !enabled -> scheme.onSurface.copy(alpha = 0.38f)
        selected -> scheme.onPrimaryContainer
        else -> scheme.onSurface
    }
    Box(
        modifier
            .defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
            .clip(shape)
            .background(if (selected) scheme.primaryContainer else Color.Transparent)
            .combinedClickable(
                enabled = enabled,
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    showHint = true
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides fg) { content() }
        if (showHint) {
            HintPopup(label, hint) { showHint = false }
        }
    }
}

/** A window that opens next to the ribbon button it is called from; a tap outside or Back closes it. */
@Composable
fun SideWindow(onDismiss: () -> Unit, side: HintSide = HintSide.LEFT, content: @Composable () -> Unit) {
    val gap = with(LocalDensity.current) { 12.dp.roundToPx() }
    val margin = with(LocalDensity.current) { 8.dp.roundToPx() }
    Popup(
        popupPositionProvider = remember(side, gap, margin) { WindowPosition(side, gap, margin) },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        val maxH = (LocalConfiguration.current.screenHeightDp - 48).dp
        val maxW = (LocalConfiguration.current.screenWidthDp - 72).dp
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
            shadowElevation = 8.dp,
            modifier = Modifier.widthIn(max = maxW).heightIn(max = maxH),
        ) {
            // a window never grows past the screen; if its content is taller it scrolls
            Box(Modifier.verticalScroll(rememberScrollState())) { content() }
        }
    }
}

/** A ribbon button that opens a [SideWindow]; [window] gets a function that closes it. */
@Composable
fun WindowButton(
    label: String,
    modifier: Modifier = Modifier,
    hint: HintSide = HintSide.LEFT,
    icon: @Composable BoxScope.() -> Unit,
    window: @Composable (() -> Unit) -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    RibbonButton(label = label, onClick = { shown = true }, modifier = modifier, selected = shown, hint = hint) {
        icon()
        if (shown) {
            // The window opens on the side the hint uses: left of a button on the right edge, above one at the bottom.
            SideWindow(onDismiss = { shown = false }, side = hint) { window { shown = false } }
        }
    }
}

/** A ribbon divider line (vertical ribbons use a short horizontal one, the bottom ribbon a short vertical one). */
@Composable
fun RibbonDivider(width: Dp, height: Dp) {
    Box(Modifier.size(width, height).background(MaterialTheme.colorScheme.outlineVariant))
}
