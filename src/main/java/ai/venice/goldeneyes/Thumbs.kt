package ai.venice.goldeneyes

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

/**
 * Launcher icons, decoded once off the main thread and kept. Misses are remembered
 * too, so a package with no icon is not retried on every redraw.
 */
object Thumbs {
    private val cache = HashMap<String, ImageBitmap>()
    private val missed = HashSet<String>()

    fun of(ctx: Context, pkg: String): ImageBitmap? {
        cache[pkg]?.let { return it }
        if (pkg in missed) return null
        val bmp = runCatching {
            val pm = ctx.packageManager
            pm.getApplicationInfo(pkg, 0).loadIcon(pm).toBitmap(96, 96).asImageBitmap()
        }.getOrNull()
        if (bmp == null) missed += pkg else cache[pkg] = bmp
        return bmp
    }

    fun preload(ctx: Context, pkgs: List<String>) {
        pkgs.forEach { of(ctx, it) }
    }
}
