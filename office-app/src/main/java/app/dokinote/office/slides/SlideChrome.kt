package app.dokinote.office.slides

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.dokinote.office.home.ui.Icons

private val Accent = Color(0xFF8AB4F8)
private val Panel = Color(0xF2121418)

private fun classic(name: String, d: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(PathParser().parsePathString(d).toNodes(), fill = SolidColor(Color.Black))
        .build()

private object SlideIcons {
    val Play by lazy { classic("Play", "M8,5v14l11,-7z") }
    val Notes by lazy { classic("Notes", "M14,17H4v2h10v-2zM20,9H4v2h16V9zM4,15h16v-2H4v2zM4,5v2h16V5H4z") }
    val FullscreenExit by lazy {
        classic(
            "FullscreenExit",
            "M5,16h3v3h2v-5H5v2zM8,8H5v2h5V5H8v3zM14,19h2v-3h3v-2h-5v5zM16,8V5h-2v5h5V8h-3z",
        )
    }
}

@Composable
internal fun SlideTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Accent), content = content)
}

/** Title bar: back, slide title and position, and the buttons for all slides, notes, present and document info. */
@Composable
internal fun TopChrome(ui: SlideUi, s: SlideState) {
    AnimatedVisibility(
        visible = s.chrome && !s.slideshow && !s.overview,
        enter = fadeIn() + slideInVertically { -it / 2 },
        exit = fadeOut() + slideOutVertically { -it / 2 },
    ) {
        Row(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color(0xE6000000), Color.Transparent)))
                .statusBarsPadding().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { ui.close() }) { Icon(Icons.ArrowBack, "Back", tint = Color.White) }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    s.titleOf(s.index), color = Color.White, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val hidden = if (s.slide(s.index)?.hidden == true) " · hidden slide" else ""
                Text(
                    "${s.index + 1} / ${s.count}$hidden · ${s.fileTitle}", color = Color(0xB3FFFFFF),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { ui.openOverview() }) { Icon(Icons.GridView, "All slides", tint = Color.White) }
            IconButton(onClick = { ui.toggleNotes() }) {
                Icon(SlideIcons.Notes, "Speaker notes", tint = if (s.notes) Accent else Color.White)
            }
            IconButton(onClick = { ui.enterSlideshow() }) { Icon(SlideIcons.Play, "Present", tint = Color.White) }
            IconButton(onClick = { ui.showInfo() }) { Icon(Icons.Info, "What this document needs", tint = Color.White) }
        }
    }
}

/** Message line, speaker notes and the thumbnail strip, stacked at the bottom. */
@Composable
internal fun BottomChrome(ui: SlideUi, s: SlideState) {
    val portrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    Column(Modifier.fillMaxWidth()) {
        val banner = s.banner
        if (banner != null && !s.slideshow) {
            Surface(
                color = Color(0xE6202124), shape = RoundedCornerShape(12.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp).clickable { ui.dismissBanner() },
            ) {
                Text(
                    banner, color = Color.White, style = MaterialTheme.typography.bodySmall,
                    maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(12.dp),
                )
            }
        }
        AnimatedVisibility(
            visible = s.notes && !s.slideshow && !s.overview,
            enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 },
        ) { NotesPanel(ui, s) }
        AnimatedVisibility(
            visible = s.chrome && !s.slideshow && !s.overview && portrait,
            enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 },
        ) { Filmstrip(ui, s) }
    }
}

@Composable
private fun NotesPanel(ui: SlideUi, s: SlideState) {
    Surface(color = Panel, shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.heightIn(max = 280.dp).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Speaker notes · slide ${s.index + 1}", color = Accent,
                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { ui.setNotes(false) }) { Icon(Icons.Close, "Close notes", tint = Color.White) }
            }
            key(s.index) {
                val text = when {
                    s.meta == null -> "Speaker notes can be shown for .pptx presentations."
                    s.slide(s.index)?.notes.isNullOrEmpty() -> "No speaker notes for this slide."
                    else -> s.slide(s.index)?.notes.orEmpty()
                }
                Box(Modifier.verticalScroll(rememberScrollState())) {
                    Text(text, color = Color(0xE6FFFFFF), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun Filmstrip(ui: SlideUi, s: SlideState) {
    val list = rememberLazyListState()
    LaunchedEffect(s.index) { list.animateScrollToItem(maxOf(0, s.index - 1)) }
    Box(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
            .navigationBarsPadding().padding(top = 20.dp, bottom = 10.dp),
    ) {
        LazyRow(
            state = list, contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(s.count, key = { it }) { i ->
                ThumbCell(ui, s, i, i == s.index, false, Modifier.width(112.dp).clickable { ui.pick(i) })
            }
        }
    }
}

/** Every slide as a picture; tap one to go there. */
@Composable
internal fun OverviewScreen(ui: SlideUi, s: SlideState) {
    val grid = rememberLazyGridState()
    LaunchedEffect(s.overview) { if (s.overview) grid.scrollToItem(maxOf(0, s.index - 1)) }
    Column(Modifier.fillMaxSize().background(Color(0xFF0E1013))) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { ui.setOverview(false) }) { Icon(Icons.Close, "Close", tint = Color.White) }
            Text("All slides (${s.count})", color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(150.dp), state = grid,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        ) {
            items(s.count, key = { it }) { i ->
                ThumbCell(ui, s, i, i == s.index, true, Modifier.clickable { ui.pick(i) })
            }
        }
    }
}

@Composable
private fun ThumbCell(ui: SlideUi, s: SlideState, i: Int, selected: Boolean, showTitle: Boolean, modifier: Modifier) {
    val r = ui.renderer
    val version = r.thumbVersion
    val bmp = remember(version, i) { r.thumb(i)?.asImageBitmap() }
    DisposableEffect(i) {
        r.wantThumb(i)
        onDispose { r.dropThumb(i) }
    }
    val hidden = s.slide(i)?.hidden == true
    val shape = RoundedCornerShape(6.dp)
    Column(modifier) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(r.aspect).clip(shape).background(Color(0xFF1B1D21))
                .border(if (selected) 2.dp else 0.5.dp, if (selected) Accent else Color(0x33FFFFFF), shape),
        ) {
            if (bmp != null) {
                Image(
                    bmp, contentDescription = null, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().alpha(if (hidden) 0.4f else 1f),
                )
            }
            Text(
                "${i + 1}", color = Color.White, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.BottomStart).padding(4.dp)
                    .background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
            )
            if (hidden) {
                Text(
                    "Hidden", color = Color.White, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.Center)
                        .background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        if (showTitle) {
            Spacer(Modifier.padding(top = 4.dp))
            Text(
                s.titleOf(i), color = Color(0xCCFFFFFF), style = MaterialTheme.typography.labelMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Shown for a moment on long-press during a show: position and a way out. */
@Composable
internal fun Hud(ui: SlideUi, s: SlideState) {
    AnimatedVisibility(visible = s.hud && s.slideshow, enter = fadeIn(), exit = fadeOut()) {
        Row(
            Modifier.statusBarsPadding().padding(12.dp)
                .background(Color(0xCC000000), RoundedCornerShape(24.dp)).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${s.index + 1} / ${s.count}", color = Color.White, style = MaterialTheme.typography.labelLarge)
            // Temporary, until the animation bug is fixed (anim/AnimTrace.kt).
            androidx.compose.material3.TextButton(onClick = { ui.copyAnimationLog() }) {
                Text("Copy log", color = Color.White)
            }
            IconButton(onClick = { ui.exitSlideshow() }) {
                Icon(SlideIcons.FullscreenExit, "Leave full screen", tint = Color.White)
            }
        }
    }
}
