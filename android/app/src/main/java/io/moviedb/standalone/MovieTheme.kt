package io.moviedb.standalone

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object MovieLayout {
    val wide = 600.dp
    fun homePosterWidth(width: Dp) = if (width >= wide) 112.dp else width * .28f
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

@Composable
internal fun Modifier.topSafePadding(): Modifier =
    windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))

private val movieShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

private val defaultLineHeightStyle = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None
)
@Suppress("DEPRECATION")
private val defaultPlatformStyle = PlatformTextStyle(includeFontPadding = false)

private fun type(
    size: Int,
    line: Int,
    weight: FontWeight = FontWeight.Normal,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    lineBreak: LineBreak = LineBreak.Unspecified
) = TextStyle(
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight,
    letterSpacing = letterSpacing,
    lineBreak = lineBreak,
    platformStyle = defaultPlatformStyle,
    lineHeightStyle = defaultLineHeightStyle
)

internal val listTitleStyle = type(15, 21, FontWeight.SemiBold)
internal val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")
internal val TextStyle.mono: TextStyle get() = copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = "tnum")

private val movieType = Typography(
    headlineSmall = type(27, 34, FontWeight.Bold, letterSpacing = (-0.4).sp, lineBreak = LineBreak.Heading),
    titleLarge = type(22, 28, FontWeight.Bold, letterSpacing = (-0.3).sp, lineBreak = LineBreak.Heading),
    titleMedium = type(17, 24, FontWeight.Bold, letterSpacing = (-0.1).sp, lineBreak = LineBreak.Heading),
    titleSmall = type(13, 18, FontWeight.SemiBold),
    bodyLarge = type(16, 24, lineBreak = LineBreak.Paragraph),
    bodyMedium = type(14, 21, lineBreak = LineBreak.Paragraph),
    bodySmall = type(12, 17),
    labelLarge = type(14, 20, FontWeight.Medium),
    labelMedium = type(13, 18, FontWeight.Medium),
    labelSmall = type(10, 13, FontWeight.Medium, letterSpacing = 0.2.sp)
)

internal fun toneColor(tone: String, light: Boolean, default: Color): Color = when (tone) {
    "success" -> if (light) Color(0xff047857) else Color(0xff34d399)
    "warning" -> if (light) Color(0xff9a4706) else Color(0xfffbbf24)
    "danger" -> if (light) Color(0xffc81e1e) else Color(0xfff87171)
    else -> default
}

private fun movieColors(light: Boolean): ColorScheme {
    // 与 Web / 桌面端 Bootstrap 5.3 深浅色底色体系保持一致（#212529 / #ffffff）
    val background = if (light) Color(0xffffffff) else Color(0xff212529)
    val ink = if (light) Color(0xff212529) else Color(0xfff1f3f5)
    val low = if (light) Color(0xfff8f9fa) else Color(0xff262b30)
    val panel = if (light) Color(0xfff3f5f7) else Color(0xff2b3035)
    val high = if (light) Color(0xffe9ecef) else Color(0xff343a40)
    val highest = if (light) Color(0xffdee2e6) else Color(0xff3d434a)
    val base = if (light) lightColorScheme() else darkColorScheme()
    return base.copy(
        error = toneColor("danger", light, base.error),
        background = background, onBackground = ink, surface = background, onSurface = ink,
        primary = ink, onPrimary = background, primaryContainer = panel, onPrimaryContainer = ink,
        secondary = ink, onSecondary = background, secondaryContainer = ink, onSecondaryContainer = background,
        tertiary = ink, onTertiary = background, tertiaryContainer = panel, onTertiaryContainer = ink,
        surfaceContainerLow = low, surfaceContainer = panel, surfaceContainerHigh = high,
        surfaceContainerHighest = highest, surfaceVariant = panel, onSurfaceVariant = ink.copy(.72f),
        outline = ink.copy(.36f), outlineVariant = ink.copy(.15f), surfaceTint = Color.Transparent
    )
}

@Composable
internal fun MovieTheme(light: Boolean, content: @Composable () -> Unit) {
    val colors = remember(light) { movieColors(light) }
    MaterialTheme(colorScheme = colors, typography = movieType, shapes = movieShapes) {
        val selection = remember(colors) { TextSelectionColors(colors.onSurface, colors.onSurface.copy(.24f)) }
        CompositionLocalProvider(LocalContentColor provides colors.onSurface,
            LocalTextSelectionColors provides selection,
            LocalTextStyle provides movieType.bodyMedium, content = content)
    }
}
