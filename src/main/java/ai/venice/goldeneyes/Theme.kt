package ai.venice.goldeneyes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

data class Pal(
    val bg: Color,
    val panel: Color,
    val line: Color,
    val gold: Color,
    val ink: Color,
    val muted: Color,
    val bad: Color,
    val good: Color
)

data class Accent(val name: String, val dark: Color, val light: Color)

val ACCENTS = listOf(
    Accent("gold", Color(0xFFE8B44A), Color(0xFFA9791F)),
    Accent("ice", Color(0xFF5CC8FF), Color(0xFF0D6EA8)),
    Accent("jade", Color(0xFF78D98A), Color(0xFF2B7A3D)),
    Accent("rose", Color(0xFFF58BA6), Color(0xFFAD2A50)),
    Accent("violet", Color(0xFFB79CFF), Color(0xFF5B3BB5))
)

val DarkPal = Pal(
    bg = Color(0xFF0B0B0C),
    panel = Color(0xFF15151A),
    line = Color(0xFF26262C),
    gold = ACCENTS[0].dark,
    ink = Color(0xFFF4EFE4),
    muted = Color(0xFF8B8678),
    bad = Color(0xFFC1553F),
    good = Color(0xFF5FA36F)
)

val LightPal = Pal(
    bg = Color(0xFFF7F3EA),
    panel = Color(0xFFFFFDF7),
    line = Color(0xFFE2D9C6),
    gold = ACCENTS[0].light,
    ink = Color(0xFF1A1712),
    muted = Color(0xFF6E6759),
    bad = Color(0xFFA8452F),
    good = Color(0xFF3F7D4E)
)

val LocalPal = staticCompositionLocalOf { DarkPal }

@Composable
fun GeTheme(
    dark: Boolean,
    accent: Int = 0,
    textSize: Int = 0,
    content: @Composable () -> Unit
) {
    val base = LocalDensity.current
    val a = ACCENTS.getOrElse(accent) { ACCENTS[0] }
    val pal = (if (dark) DarkPal else LightPal).copy(gold = if (dark) a.dark else a.light)
    val scale = when (textSize) {
        1 -> 1.12f
        2 -> 1.25f
        else -> 1f
    }
    CompositionLocalProvider(
        LocalPal provides pal,
        LocalDensity provides Density(base.density, base.fontScale * scale),
        content = content
    )
}
