package io.github.lamka02sk.deadlock.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.lamka02sk.deadlock.R

/** The canvas's colour tokens, same names as its CSS variables (`--warn-bg` is [warnBg]). */
@Immutable
data class DeadlockColors(
    val bg: Color,
    val panel: Color,
    val raise: Color,
    val line: Color,
    val line2: Color,
    val tx: Color,
    val tx2: Color,
    val tx3: Color,
    val hover: Color,
    val sel: Color,
    val cur: Color,
    val blue: Color,
    val link: Color,
    val warn: Color,
    val warnBg: Color,
    val warnLine: Color,
    val ok: Color,
    val danger: Color,
    val scrim: Color,
)

val LightColors = DeadlockColors(
    bg = Color(0xFFFFFFFF), panel = Color(0xFFFAFAFA), raise = Color(0xFFFFFFFF),
    line = Color(0xFFE8E8E8), line2 = Color(0xFFD4D4D4),
    tx = Color(0xFF0A0A0A), tx2 = Color(0xFF525252), tx3 = Color(0xFF6B6B6B),
    hover = Color(0xFFF0F0F0), sel = Color(0xFFE8F0FE), cur = Color(0xFFF5F5F5),
    blue = Color(0xFF2563EB), link = Color(0xFF1D4ED8),
    warn = Color(0xFFB45309), warnBg = Color(0xFFFFF7ED), warnLine = Color(0xFFFED7AA),
    ok = Color(0xFF15803D), danger = Color(0xFFB91C1C), scrim = Color(0x6B0A0A0A),
)

val DarkColors = DeadlockColors(
    bg = Color(0xFF0A0A0A), panel = Color(0xFF111111), raise = Color(0xFF171717),
    line = Color(0xFF262626), line2 = Color(0xFF3D3D3D),
    tx = Color(0xFFFAFAFA), tx2 = Color(0xFFA3A3A3), tx3 = Color(0xFF999999),
    hover = Color(0xFF1F1F1F), sel = Color(0xFF14264D), cur = Color(0xFF1A1A1A),
    blue = Color(0xFF2563EB), link = Color(0xFF7AB0FF),
    warn = Color(0xFFFB923C), warnBg = Color(0xFF1F1408), warnLine = Color(0xFF5C3511),
    ok = Color(0xFF4ADE80), danger = Color(0xFFF87171), scrim = Color(0x9E000000),
)

/** The destructive filled button is the same red in both themes. */
val DestructiveFill = Color(0xFFB91C1C)

val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)

val JetBrainsMono = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
)

/** The canvas's type sizes. `sp`, so they follow the system font size. */
object DeadlockType {
    private val ui = TextStyle(fontFamily = Inter, fontFeatureSettings = "tnum")
    val body = ui.copy(fontSize = 14.sp, lineHeight = 20.sp)
    val title = ui.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.01).em)
    val hero = ui.copy(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.02).em)
    val lead = ui.copy(fontSize = 16.sp, lineHeight = 24.sp)
    val dialogTitle = ui.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val sheetTitle = ui.copy(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val section = body.copy(fontWeight = FontWeight.SemiBold)
    val big = ui.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
    val small = ui.copy(fontSize = 12.sp, lineHeight = 16.sp)
    val label = small.copy(fontWeight = FontWeight.Medium)
    val pill = ui.copy(fontSize = 11.sp, lineHeight = 11.sp, fontWeight = FontWeight.Medium)
    val chip = ui.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    val button = body.copy(fontWeight = FontWeight.Medium)
    val buttonLarge = ui.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
    val input = ui.copy(fontSize = 15.sp, lineHeight = 20.sp)
    val band = ui.copy(fontSize = 13.sp, lineHeight = 18.sp)
    val navLabel = label

    private val code = TextStyle(fontFamily = JetBrainsMono)
    val mono = code.copy(fontSize = 13.sp, lineHeight = 18.sp)
    val monoSmall = code.copy(fontSize = 12.sp, lineHeight = 16.sp)
    val monoInput = code.copy(fontSize = 14.sp, lineHeight = 20.sp)

    /** `.gw` grid cells and the where field; `.sql` boxes use [codeBox]. */
    val grid = code.copy(fontSize = 12.5.sp, lineHeight = 16.sp)
    val gridHead = ui.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
    val codeBox = code.copy(fontSize = 12.5.sp, lineHeight = 20.sp)
    val searchInput = ui.copy(fontSize = 18.sp, lineHeight = 24.sp)
    val sheetMono = code.copy(fontSize = 15.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)
}

private val LocalColors = staticCompositionLocalOf { LightColors }

/** Short access to the tokens: `Dl.colors.tx`, `Dl.type.body`. */
object Dl {
    val colors: DeadlockColors @Composable get() = LocalColors.current
    val type = DeadlockType
}

/** Material 3 only supplies behaviour (ripple, text fields, menus); its colours are mapped from the tokens. */
@Composable
fun DeadlockTheme(dark: Boolean, content: @Composable () -> Unit) {
    val c = if (dark) DarkColors else LightColors
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c.blue, onPrimary = Color.White, background = c.bg, onBackground = c.tx,
        surface = c.raise, onSurface = c.tx, surfaceContainer = c.raise, onSurfaceVariant = c.tx2,
        outline = c.line2, outlineVariant = c.line, error = c.danger, scrim = c.scrim,
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalColors provides c,
            LocalContentColor provides c.tx,
            LocalTextSelectionColors provides TextSelectionColors(c.blue, Color(0xFFBFD4FE)),
            content = content,
        )
    }
}
