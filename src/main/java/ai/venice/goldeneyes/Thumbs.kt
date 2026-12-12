package ai.venice.goldeneyes

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

/** Launcher icons, decoded once and kept, so the list does not re-decode on every redraw. */
object Thumbs {
    private val cache = HashMap<String, ImageBitmap?>()

    fun of(ctx: Context, pkg: String): ImageBitmap? = cache.getOrPut(pkg) {
        runCatching {
            val pm = ctx.packageManager
            pm.getApplicationInfo(pkg, 0).loadIcon(pm).toBitmap(96, 96).asImageBitmap()
        }.getOrNull()
    }

    fun drop(pkg: String) { cache.remove(pkg) }
}
