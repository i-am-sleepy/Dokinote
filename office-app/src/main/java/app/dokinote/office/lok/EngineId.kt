package app.dokinote.office.lok

import android.content.Context

/** Identity of the engine files packed into this APK (written by tools/fetch_lok_apk.sh), so data unpacked for another engine is redone. */
object EngineId {
    fun read(ctx: Context): String =
        try {
            ctx.assets.open("engine-id.txt").bufferedReader().readText().trim()
        } catch (e: Exception) {
            "none"
        }
}
