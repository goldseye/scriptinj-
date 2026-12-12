package ai.venice.goldeneyes

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

data class Pal(
    val bg: Color,
    val panel: Color,
    val line: Color,
    val gold: Color,
    val ink: Color,
    val muted: Color,
    val bad: Color,
    val good: Color,
    val dark: Boolean
)

val DarkPal = Pal(
    bg = Color(0xFF0B0B0C),
    panel = Color(0xFF15151A),
    line = Color(0xFF26262C),
    gold = Color(0xFFE8B44A),
    ink = Color(0xFFF4EFE4),
    muted = Color(0xFF8B8678),
    bad = Color(0xFFC1553F),
    good = Color(0xFF5FA36F),
    dark = true
)

val LightPal = Pal(
    bg = Color(0xFFF7F3EA),
    panel = Color(0xFFFFFDF7),
    line = Color(0xFFE2D9C6),
    gold = Color(0xFFA9791F),
    ink = Color(0xFF1A1712),
    muted = Color(0xFF6E6759),
    bad = Color(0xFFA8452F),
    good = Color(0xFF3F7D4E),
    dark = false
)

val LocalPal = staticCompositionLocalOf { LightPal }

@Composable
fun GeTheme(dark: Boolean, content: @Composable () -> Unit) {
    val pal = if (dark) DarkPal else LightPal
    val scheme = if (dark) {
        darkColorScheme(
            primary = pal.gold,
            onPrimary = pal.bg,
            secondary = pal.good,
            onSecondary = pal.bg,
            background = pal.bg,
            onBackground = pal.ink,
            surface = pal.panel,
            onSurface = pal.ink,
            surfaceVariant = pal.panel,
            onSurfaceVariant = pal.muted,
            outline = pal.line,
            error = pal.bad,
            onError = pal.bg
        )
    } else {
        lightColorScheme(
            primary = pal.gold,
            onPrimary = pal.ink,
            secondary = pal.good,
            onSecondary = pal.ink,
            background = pal.bg,
            onBackground = pal.ink,
            surface = pal.panel,
            onSurface = pal.ink,
            surfaceVariant = pal.panel,
            onSurfaceVariant = pal.muted,
            outline = pal.line,
            error = pal.bad,
            onError = Color.White
        )
    }

    CompositionLocalProvider(LocalPal provides pal) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
