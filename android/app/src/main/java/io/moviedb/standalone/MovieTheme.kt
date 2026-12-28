package io.moviedb.standalone

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object MovieLayout {
    val wide = 600.dp
    val inlineSearch = 740.dp
    val splitWidth = 760.dp
    val splitHeight = 410.dp
    val sidebar = 284.dp
    val compactEdge = 16.dp
    val wideEdge = 20.dp
    val gap = 12.dp
    val controlGap = 8.dp
    val panelInset = 16.dp
    val panelWidth = 890.dp
    val touch = 48.dp
    val circle = 44.dp
    val headerHeight = 56.dp
    val headerInset = 4.dp
    val touchInset = (touch - circle) / 2
    val actionTop = headerInset + (headerHeight - touch) / 2
    val circleTop = actionTop + touchInset
    val islandSlot = circle + gap
}

internal val LocalPageEdge = staticCompositionLocalOf { MovieLayout.compactEdge }
internal enum class IslandSlot { None, Leading, AfterBack }
internal val LocalIslandSlot = compositionLocalOf { IslandSlot.None }

private val movieShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

internal val listTitleStyle = type(15, 21, FontWeight.SemiBold)

private val movieType = Typography(
    headlineSmall = type(27, 38, FontWeight.Bold),
    titleLarge = type(22, 28, FontWeight.Bold),
    titleMedium = type(17, 24, FontWeight.Bold),
    titleSmall = type(13, 18, FontWeight.SemiBold),
    bodyLarge = type(16, 24),
    bodyMedium = type(14, 21),
    bodySmall = type(12, 17),
    labelLarge = type(14, 20, FontWeight.Medium),
    labelMedium = type(13, 18, FontWeight.Medium),
    labelSmall = type(10, 13, FontWeight.Medium)
)

internal fun toneColor(tone: String, light: Boolean, default: Color): Color = when (tone) {
    "success" -> if (light) Color(0xff059669) else Color(0xff34d399)
    "warning" -> if (light) Color(0xffd97706) else Color(0xfffbbf24)
    "danger" -> if (light) Color(0xffdc2626) else Color(0xfff87171)
    else -> default
}

private fun movieColors(light: Boolean): ColorScheme {
    val background = if (light) Color(0xfffafafa) else Color(0xff101113)
    val ink = if (light) Color(0xff181b20) else Color.White
    val panel = if (light) Color(0xffefeff0) else Color(0xff222326)
    val base = if (light) lightColorScheme() else darkColorScheme()
    return base.copy(
        error = toneColor("danger", light, base.error),
        background = background, onBackground = ink, surface = background, onSurface = ink,
        primary = ink, onPrimary = background, primaryContainer = panel, onPrimaryContainer = ink,
        secondary = ink, onSecondary = background, secondaryContainer = ink, onSecondaryContainer = background,
        tertiary = ink, onTertiary = background, tertiaryContainer = panel, onTertiaryContainer = ink,
        surfaceContainerLow = panel, surfaceContainer = panel, surfaceContainerHigh = panel,
        surfaceContainerHighest = panel, surfaceVariant = panel, onSurfaceVariant = ink.copy(.72f),
        outline = ink.copy(.36f), outlineVariant = ink.copy(.15f), surfaceTint = Color.Transparent
    )
}

@Composable
internal fun MovieTheme(light: Boolean, content: @Composable () -> Unit) {
    val colors = remember(light) { movieColors(light) }
    MaterialTheme(colorScheme = colors, typography = movieType, shapes = movieShapes) {
        val selection = remember(colors) { TextSelectionColors(colors.onSurface, colors.onSurface.copy(.24f)) }
        CompositionLocalProvider(LocalContentColor provides colors.onSurface,
            LocalTextSelectionColors provides selection, content = content)
    }
}
