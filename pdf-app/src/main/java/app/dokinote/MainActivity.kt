package app.dokinote

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import app.dokinote.data.DocRef
import app.dokinote.ui.AppRoot
import app.dokinote.ui.theme.DokinoteTheme

class MainActivity : ComponentActivity() {
    private lateinit var vm: AppViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        vm = ViewModelProvider(this)[AppViewModel::class.java]
        if (!vm.started) {
            vm.started = true
            if (!openFrom(intent)) restore(savedInstanceState)
        }
        setContent {
            DokinoteTheme(vm.prefs) { AppRoot(vm, onExit = { finish() }) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openFrom(intent)
    }

    private fun openFrom(intent: Intent?): Boolean {
        val uri = intent?.data
        if (intent?.action != Intent.ACTION_VIEW || uri == null) return false
        if (uri.scheme == "dokinote") vm.openNoteLink(uri) else vm.openExternal(uri)
        return true
    }

    /** Reopens the document that was on screen if Android killed the process in the background. */
    private fun restore(state: Bundle?) {
        val name = state?.getString(KEY_NAME) ?: return
        val path = state.getString(KEY_PATH)
        val uri = state.getString(KEY_URI)
        if (path != null || uri != null) vm.open(DocRef(name, path, uri))
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
    }

    override fun onStop() {
        vm.currentDocument?.let { vm.savePosition(it) }
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val ref = vm.currentDocument?.let { it.stored ?: it.ref } ?: return
        outState.putString(KEY_NAME, ref.name)
        outState.putString(KEY_PATH, ref.path)
        outState.putString(KEY_URI, ref.uri)
    }

    private companion object {
        const val KEY_NAME = "doc.name"
        const val KEY_PATH = "doc.path"
        const val KEY_URI = "doc.uri"
    }
}
