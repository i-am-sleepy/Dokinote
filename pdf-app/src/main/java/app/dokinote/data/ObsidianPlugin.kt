package app.dokinote.data

import android.content.Context
import java.io.File

/**
 * The Obsidian plugin (obsidian-plugin/, built in CI and bundled into this app's assets) is copied into the vault's
 * `.obsidian/plugins/dokinote-pdf/`. It is never switched on from here: the person does that once in Obsidian
 * (Settings > Community plugins), so Obsidian stays in charge of its own plugin list and settings.
 */
object ObsidianPlugin {
    const val ID = "dokinote-pdf"
    private const val ASSET_DIR = "obsidian-plugin"
    private val FILES = listOf("main.js", "manifest.json", "styles.css")

    enum class State { NOT_BUNDLED, NOT_A_VAULT, NOT_INSTALLED, OUTDATED, UP_TO_DATE }

    fun dirIn(vault: File) = File(vault, ".obsidian/plugins/$ID")

    private fun bundled(context: Context, name: String): ByteArray? =
        try {
            context.assets.open("$ASSET_DIR/$name").use { it.readBytes() }
        } catch (_: Exception) {
            null
        }

    fun state(context: Context, vault: File): State {
        val have = FILES.map { bundled(context, it) }
        if (have.any { it == null }) return State.NOT_BUNDLED
        if (!File(vault, ".obsidian").isDirectory) return State.NOT_A_VAULT
        val dir = dirIn(vault)
        if (!File(dir, "main.js").isFile) return State.NOT_INSTALLED
        val same = FILES.indices.all { i ->
            val f = File(dir, FILES[i])
            f.isFile && f.readBytes().contentEquals(have[i])
        }
        return if (same) State.UP_TO_DATE else State.OUTDATED
    }

    /** Copies the bundled files (install or update). Returns null on success, else a short reason. */
    fun install(context: Context, vault: File): String? {
        val st = state(context, vault)
        if (st == State.NOT_BUNDLED) return "This build does not contain the plugin"
        if (st == State.NOT_A_VAULT) return "This folder has no .obsidian folder yet. Open it once in Obsidian first."
        return try {
            val dir = dirIn(vault)
            dir.mkdirs()
            for (name in FILES) {
                val bytes = bundled(context, name) ?: return "Missing $name in this build"
                val tmp = File(dir, "$name.tmp")
                tmp.writeBytes(bytes)
                val dest = File(dir, name)
                if (!tmp.renameTo(dest)) {
                    dest.delete()
                    if (!tmp.renameTo(dest)) return "Could not write $name"
                }
            }
            null
        } catch (e: Exception) {
            "Could not write to the vault: ${e.message}"
        }
    }
}
