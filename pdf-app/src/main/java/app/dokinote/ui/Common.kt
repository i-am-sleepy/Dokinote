package app.dokinote.ui

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.animation.Crossfade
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.dokinote.data.Cover
import app.dokinote.data.PdfFile
import app.dokinote.data.SortKey
import app.dokinote.data.Thumbnails

fun formatSize(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

fun formatDate(millis: Long): String =
    DateUtils.getRelativeTimeSpanString(millis, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString()

/** Natural direction per key: newest first, A-Z, largest first. */
fun sortFiles(files: List<PdfFile>, key: SortKey, reversed: Boolean): List<PdfFile> {
    val sorted = when (key) {
        SortKey.DATE -> files.sortedByDescending { it.modified }
        SortKey.NAME -> files.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        SortKey.SIZE -> files.sortedByDescending { it.size }
    }
    return if (reversed) sorted.asReversed() else sorted
}

/** First-page preview of a file; [path] is null when there is no readable file. */
@Composable
fun CoverThumb(covers: Thumbnails, path: String?, stamp: Long, modifier: Modifier = Modifier) {
    var cover by remember(path, stamp) { mutableStateOf(path?.let { covers.cached(it, stamp) }) }
    LaunchedEffect(path, stamp) {
        if (cover == null && path != null) cover = covers.load(path, stamp)
    }
    Box(
        modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(targetState = cover, animationSpec = tween(180), label = "cover") { c ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (c is Cover.Image) {
                    Image(
                        c.bitmap, contentDescription = null, modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop, alignment = Alignment.TopCenter,
                    )
                } else {
                    Icon(
                        if (c == Cover.Locked) Icons.Lock else Icons.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

/** Centered icon + message used for empty, error and locked states. */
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
