package app.dokinote.office.home.ui

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dokinote.office.home.data.Cover
import app.dokinote.office.home.data.DocFile
import app.dokinote.office.home.data.Kind
import app.dokinote.office.home.data.SortKey
import app.dokinote.office.home.data.Thumbnails
import kotlinx.coroutines.delay

fun formatSize(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

fun formatDate(millis: Long): String =
    DateUtils.getRelativeTimeSpanString(millis, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString()

/** Natural direction per key: newest first, A-Z, largest first. */
fun sortFiles(files: List<DocFile>, key: SortKey, reversed: Boolean): List<DocFile> {
    val sorted = when (key) {
        SortKey.DATE -> files.sortedByDescending { it.modified }
        SortKey.NAME -> files.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        SortKey.SIZE -> files.sortedByDescending { it.size }
    }
    return if (reversed) sorted.asReversed() else sorted
}

/** Colour of a document type (Word blue, Slides orange, Sheets green, PDF red), the same in light and dark. */
fun kindColor(kind: Kind): Color = when (kind) {
    Kind.WORD -> Color(0xFF2B6CB0)
    Kind.SLIDES -> Color(0xFFD2691E)
    Kind.SHEETS -> Color(0xFF2E8B57)
    Kind.PDF -> Color(0xFFC0392B)
}

/**
 * Preview of a document; [path] is null when there is no readable file. Previews already in memory appear at
 * once; others wait a moment before any work starts (items flying past during a fast scroll cost nothing), then
 * fade in. Without a preview the type is shown as a coloured tile.
 */
@Composable
fun CoverThumb(covers: Thumbnails, path: String?, stamp: Long, kind: Kind, modifier: Modifier = Modifier) {
    val version = covers.version
    var cover by remember(path, stamp, version) { mutableStateOf<Cover?>(path?.let { covers.cached(it, stamp) }) }
    val fade = remember(path, stamp, version) { Animatable(if (cover == null) 0f else 1f) }
    LaunchedEffect(path, stamp, version) {
        if (cover == null && path != null) {
            delay(LOAD_DELAY_MS)
            cover = covers.load(path, stamp)
            fade.animateTo(1f, tween(160))
        }
    }
    val tint = kindColor(kind)
    Box(
        modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val c = cover
        if (c is Cover.Image) {
            // Wide pictures (slides) are shown whole; tall ones (pages) fill the tile from the top.
            val wide = c.bitmap.width > c.bitmap.height * 1.2f
            Image(
                c.bitmap, contentDescription = null,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = fade.value },
                contentScale = if (wide) ContentScale.Fit else ContentScale.Crop,
                alignment = if (wide) Alignment.Center else Alignment.TopCenter,
            )
            Box(
                Modifier.align(Alignment.BottomStart).padding(4.dp).clip(RoundedCornerShape(4.dp)).background(tint)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            ) { Text(kind.tag, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Medium) }
        } else if (c == Cover.Locked) {
            Icon(Icons.Lock, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Box(Modifier.fillMaxSize().background(tint.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Text(kind.tag, color = tint, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

private const val LOAD_DELAY_MS = 90L

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier = modifier,
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
    )
}

/** Centered icon + message used for empty and error states. */
@Composable
fun Message(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    action: @Composable () -> Unit = {},
) {
    Column(
        modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (detail != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                detail, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(16.dp))
        action()
    }
}
