package app.dokinote.office.home

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.lifecycle.ViewModelProvider
import app.dokinote.office.home.ui.FolderScreen
import app.dokinote.office.home.ui.HomeScreen
import app.dokinote.office.home.ui.OfficeTheme
import app.dokinote.office.home.ui.SettingsScreen

/**
 * The app's front door (Claude B, viewer / app shell): recent documents, search, folders, file actions, new
 * document. Opens documents in `viewer.ViewerActivity`. The old engine spike screen is `MainActivity`, reached
 * from Settings > Developer tools.
 */
class HomeActivity : ComponentActivity() {
    private lateinit var vm: HomeModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        vm = ViewModelProvider(this)[HomeModel::class.java]
        setContent {
            OfficeTheme(vm.prefs) { HomeRoot(vm, onExit = { finish() }) }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
    }
}

@Composable
private fun HomeRoot(vm: HomeModel, onExit: () -> Unit) {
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
                    is Screen.Settings -> SettingsScreen(vm, onBack = { if (!vm.back()) onExit() })
                }
            }
        }
    }
}
