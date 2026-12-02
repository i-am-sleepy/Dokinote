package app.dokinote.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import app.dokinote.AppViewModel
import app.dokinote.Screen
import app.dokinote.ui.home.FolderScreen
import app.dokinote.ui.home.HomeScreen
import app.dokinote.ui.viewer.ViewerScreen

@Composable
fun AppRoot(vm: AppViewModel, onExit: () -> Unit) {
    val saved = rememberSaveableStateHolder()
    val top = vm.stack.lastOrNull() ?: return
    // Registered before the screens, so a screen's own BackHandler (search, sheets) wins.
    BackHandler(enabled = vm.stack.size > 1) { vm.back() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        AnimatedContent(
            targetState = top,
            transitionSpec = {
                val direction = if (targetState.id >= initialState.id) 1 else -1
                (fadeIn(tween(220)) + slideInHorizontally(tween(260)) { direction * it / 10 }) togetherWith
                    fadeOut(tween(120))
            },
            contentKey = { it.id },
            label = "screen",
        ) { screen ->
            saved.SaveableStateProvider(screen.id) {
                when (screen) {
                    Screen.Home -> HomeScreen(vm)
                    is Screen.Folder -> FolderScreen(vm, screen.path)
                    is Screen.Settings -> SettingsScreen(vm.prefs, onBack = { vm.back() })
                    is Screen.Viewer -> ViewerScreen(vm, screen.model, onBack = { if (!vm.back()) onExit() })
                }
            }
        }
    }
}
