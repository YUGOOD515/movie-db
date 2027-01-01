package io.moviedb.standalone

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val labels = linkedMapOf(
    HOME to "媒体库", DISCOVER to "发现", SOURCES to "片源与网盘", "/media" to "个性化", "/catalog" to "分类",
    "/favorites" to "收藏", "/tv/charts" to "剧集热度", "/tv/awards" to "权威获奖",
    "/tasks" to "任务中心", "/settings" to "设置"
)
internal val mainTabs = listOf(HOME, DISCOVER, "/favorites", "/media", "/settings")
internal val LocalListBottom = compositionLocalOf { 0.dp }
internal val LocalRootPosition = compositionLocalOf { Offset.Zero }

internal data class MenuAction(val label: String, val icon: String, val section: String = "", val run: () -> Unit)

@Composable
internal fun FrostedSurface(
    light: Boolean,
    backdrop: GraphicsLayer?,
    shape: Shape,
    modifier: Modifier = Modifier,
    elevation: Dp = 9.dp,
    borderAlpha: Float = if (light) .14f else .18f,
    blurRadius: Dp = 24.dp,
    surfaceAlpha: Float = if (backdrop == null) .95f else if (light) .76f else .82f,
    content: @Composable BoxScope.() -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val tint = if (light) Color(0xffffffff) else Color(0xff2b3035)
    val borderColor = if (light && backdrop != null) Color.White.copy(.65f) else ink.copy(borderAlpha)
    val rootPos = LocalRootPosition.current
    var position by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier
            .onGloballyPositioned { coords -> position = coords.positionInRoot() }
            .shadow(elevation, shape)
            .clip(shape)
    ) {
        if (backdrop != null && backdrop.size.width > 0 && backdrop.size.height > 0) {
            val dx = position.x - rootPos.x
            val dy = position.y - rootPos.y
            Box(Modifier.matchParentSize().graphicsLayer {
                val radius = blurRadius.toPx()
                renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
            }.drawBehind {
                translate(-dx, -dy) { drawLayer(backdrop) }
            })
        }
        Box(
            Modifier
                .matchParentSize()
                .background(tint.copy(surfaceAlpha))
                .border(.8.dp, borderColor, shape)
        )
        Box(content = content)
    }
}

@Composable
internal fun MenuButton(modifier: Modifier = Modifier, overImage: Boolean = false, actions: List<MenuAction> = emptyList(),
                        onExpanded: (Boolean) -> Unit = {}) {
    if (actions.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    if (expanded) DisposableEffect(Unit) {
        onExpanded(true)
        onDispose { onExpanded(false) }
    }
    Box(modifier) {
        CircleAction("menu", "打开菜单", overImage) { expanded = true }
        DropdownMenu(expanded, { expanded = false }, Modifier.widthIn(min = 200.dp, max = 300.dp),
            shape = MaterialTheme.shapes.large, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            val color = MaterialTheme.colorScheme.onSurface
            actions.forEachIndexed { index, action ->
                if (action.section.isNotBlank()) {
                    if (index > 0) HorizontalDivider(thickness = Dp.Hairline, color = color.copy(.12f))
                    Text(action.section, Modifier.padding(start = 16.dp, top = 8.dp),
                        color = color.copy(.6f), style = MaterialTheme.typography.bodySmall)
                }
                DropdownMenuItem(text = { Text(action.label, style = MaterialTheme.typography.bodyMedium) },
                    leadingIcon = { Glyph(action.icon, color, Modifier.size(18.dp)) },
                    onClick = { expanded = false; action.run() })
            }
        }
    }
}

@Composable
internal fun NativeDock(
    path: String, wide: Boolean, maxWidth: Dp, light: Boolean, height: Dp, bottom: Dp,
    backdrop: GraphicsLayer?, hasSearchFab: Boolean, open: (String) -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val active = if (path.startsWith("/collection/")) "/favorites" else path
    val fontScale = LocalDensity.current.fontScale
    val stacked = !wide || fontScale > 1.15f
    val dockMax = if (wide && hasSearchFab) {
        minOf(498.dp, (maxWidth - (height + 20.dp + 12.dp) * 2).coerceAtLeast(280.dp))
    } else if (wide) 498.dp else 420.dp
    val surfaceModifier = Modifier
        .padding(bottom = bottom)
        .padding(horizontal = 20.dp)
        .widthIn(max = dockMax)
        .fillMaxWidth()
        .height(height)
    FrostedSurface(light, backdrop, CircleShape, surfaceModifier) {
        val index by animateFloatAsState(mainTabs.indexOf(active).coerceAtLeast(0).toFloat(),
            tween(180), label = "dock")
        Box(Modifier.fillMaxSize().padding(4.dp).drawBehind {
            val width = size.width / mainTabs.size
            drawRoundRect(ink.copy(if (light) .13f else .22f), Offset(index * width, 0f),
                androidx.compose.ui.geometry.Size(width, size.height),
                androidx.compose.ui.geometry.CornerRadius(size.height / 2))
        })
        Row(Modifier.fillMaxSize().padding(4.dp).selectableGroup()) {
            mainTabs.forEach { tab ->
                val selected = active == tab
                val color = ink.copy(if (selected) 1f else .87f)
                val label = labels.getValue(tab)
                Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                    .selectable(selected, role = Role.Tab) { open(tab) }
                    .semantics { if (fontScale > 1.6f) contentDescription = label },
                    contentAlignment = Alignment.Center) {
                    if (fontScale > 1.6f) {
                        Glyph(tab, color, Modifier.size(24.dp))
                    } else if (stacked) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Glyph(tab, color, Modifier.size(23.dp))
                            Text(label, color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                        }
                    } else Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Glyph(tab, color, Modifier.size(20.dp))
                        Text(label, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SearchFab(
    light: Boolean, height: Dp, bottom: Dp, backdrop: GraphicsLayer?, onClick: () -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    FrostedSurface(
        light = light,
        backdrop = backdrop,
        shape = CircleShape,
        modifier = Modifier
            .padding(end = LocalPageEdge.current, bottom = bottom)
            .size(height)
    ) {
        Box(
            Modifier.size(height)
                .pressable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = "全局搜索" },
            contentAlignment = Alignment.Center
        ) {
            Glyph("search", ink, Modifier.size(22.dp))
        }
    }
}
