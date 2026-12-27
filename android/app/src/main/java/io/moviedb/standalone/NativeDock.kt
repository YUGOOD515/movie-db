package io.moviedb.standalone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight

private val labels = linkedMapOf(
    HOME to "媒体库", SOURCES to "元数据", "/media" to "个性化", "/catalog" to "分类",
    "/favorites" to "收藏", "/recent" to "最近添加", "/unwatched" to "未观看",
    "/top" to "最受好评", "/tasks" to "任务中心", "/settings" to "设置"
)
private val symbols = mapOf(
    HOME to "M5 3H19Q21 3 21 5V19Q21 21 19 21H5Q3 21 3 19V5Q3 3 5 3ZM7 3V21M17 3V21M3 8H7M3 16H7M17 8H21M17 16H21M7 12H17",
    SOURCES to "M3 6C3 1 21 1 21 6C21 11 3 11 3 6V18C3 23 21 23 21 18V6M3 12C3 17 21 17 21 12",
    "/media" to "M13 21C8 22 2 18 2 12C2 6 7 2 12 2C18 2 22 6 22 11C22 15 19 16 16 16H14Q12 16 13 18Q15 21 13 21ZM7 12H7.5M9 7.8H9.5M14 7H14.5M17 11H17.5",
    "/catalog" to "M3 3H10V10H3ZM14 3H21V10H14ZM3 14H10V21H3ZM14 14H21V21H14Z",
    "/favorites" to "M5 21V5Q5 3 7 3H17Q19 3 19 5V21L12 16Z",
    "back" to "M15 4L7 12L15 20",
    "list" to "M4 5H5M9 5H21M4 12H5M9 12H21M4 19H5M9 19H21",
    "refresh" to "M20 10A8 8 0 1 0 19 17M20 4V10H14",
    "external" to "M14 3H21V10M21 3L11 13M9 5H4V20H19V15",
    "menu" to "M4 12h.2M12 12h.2M20 12h.2",
    "close" to "M6 6L18 18M6 18L18 6",
    "check" to "M4 12L10 18L20 6",
    "search" to "M18 10.5A7.5 7.5 0 1 1 3 10.5A7.5 7.5 0 1 1 18 10.5ZM16 16L21 21",
    "pencil" to "M4 16L16 4Q18 2 20 4Q22 6 20 8L8 20L3 21ZM14 6L18 10",
    "plug" to "M8 3V8M16 3V8M5 8H19V11Q19 17 12 17Q5 17 5 11ZM12 17V22",
    "library" to "M4 3V21M8 7V21M12 4V21M16 5L21 20",
    "sparkles" to "M10 3Q11 12 20 13Q11 14 10 23Q9 14 1 13Q9 12 10 3ZM19 2V8M16 5H22",
    "trash-2" to "M3 6H21M9 6V3H15V6M5 6L6 21H18L19 6M10 10V17M14 10V17",
    "cloud-upload" to "M6 17C-1 15 2 5 9 5Q14 4 16 9C22 8 24 16 18 17M12 21V11M8 15L12 11L16 15",
    "chart-column" to "M3 3V21H21M8 16V12M13 16V5M18 16V9",
    "image" to "M5 3H19Q21 3 21 5V19Q21 21 19 21H5Q3 21 3 19V5Q3 3 5 3ZM5 21L15 11L21 17M11 9A2 2 0 1 1 7 9A2 2 0 1 1 11 9Z",
    "/recent" to "M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12ZM12 7V12L16 14",
    "/unwatched" to "M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12ZM10 8L16 12L10 16Z",
    "/top" to "M12 2L15 8L22 9L17 14L18 21L12 18L6 21L7 14L2 9L9 8Z",
    "/settings" to "M3 7H6M12 7H21M3 17H12M18 17H21M12 7A3 3 0 1 1 6 7A3 3 0 1 1 12 7M18 17A3 3 0 1 1 12 17A3 3 0 1 1 18 17",
    "/tasks" to "M4 6L6 8L10 4M13 6H21M4 14L6 16L10 12M13 14H21M4 21H21",
    "theme" to "M22 12A10 10 0 1 1 12 2Q8 16 22 12Z",
    "folder" to "M2 6Q2 4 4 4H9L12 7H20Q22 7 22 9V18Q22 20 20 20H4Q2 20 2 18Z",
    "play" to "M6 3L21 12L6 21Z",
    "next" to "M9 5L16 12L9 19"
)

@Composable
internal fun Glyph(name: String, tint: Color, modifier: Modifier = Modifier) {
    val key = when (name) {
        "film" -> HOME
        "circle-play" -> "/unwatched"
        "star" -> "/top"
        else -> name
    }
    val outline = remember(key) { symbols[key]?.let { PathParser().parsePathString(it).toPath() } }
    Canvas(modifier.size(21.dp)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            if (outline == null) listOf(4f, 12f, 20f).forEach { drawCircle(tint, 2f, Offset(it, 12f)) }
            else drawPath(outline, tint, style = if (name == "play") Fill else
                Stroke(if (name == "menu") 3.8f else 1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

internal val mainTabs = listOf(HOME, SOURCES, "/media", "/catalog", "/favorites")
internal val LocalListBottom = compositionLocalOf { 0.dp }
internal val LocalOpenMenu = compositionLocalOf<(() -> Unit)?> { null }

internal data class MenuAction(val label: String, val icon: String, val section: String = "", val run: () -> Unit)

@Composable
internal fun MenuButton(modifier: Modifier = Modifier, overImage: Boolean = false, actions: List<MenuAction> = emptyList()) {
    val library = LocalOpenMenu.current
    if (library == null && actions.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    val show: () -> Unit = { if (actions.isEmpty()) library?.invoke() else expanded = true }
    val ink = if (overImage) Color.White else MaterialTheme.colorScheme.onSurface
    val surface = if (overImage) Color.Black.copy(.44f) else ink.copy(.08f)
    Box(modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(surface)
            .clickable(role = Role.Button, onClick = show)
            .semantics { contentDescription = "打开菜单" }
            .border(.7.dp, ink.copy(.12f), CircleShape), contentAlignment = Alignment.Center) {
            Glyph("menu", ink, Modifier.size(20.dp))
        }
        if (expanded) DropdownMenu(true, { expanded = false }, Modifier.widthIn(min = 200.dp, max = 300.dp),
            shape = RoundedCornerShape(21.dp), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            val color = MaterialTheme.colorScheme.onSurface
            actions.forEachIndexed { index, action ->
                if (action.section.isNotBlank()) {
                    if (index > 0) HorizontalDivider(color = color.copy(.12f))
                    Text(action.section, Modifier.padding(start = 16.dp, top = 8.dp),
                        color = color.copy(.6f), fontSize = 12.sp, lineHeight = 16.sp)
                }
                DropdownMenuItem(text = { Text(action.label, fontSize = 14.sp) },
                    leadingIcon = { Glyph(action.icon, color, Modifier.size(18.dp)) },
                    onClick = { expanded = false; action.run() })
            }
            if (library != null) {
                HorizontalDivider(color = color.copy(.12f))
                DropdownMenuItem(text = { Text("媒体库菜单", fontSize = 14.sp) },
                    leadingIcon = { Glyph(HOME, color, Modifier.size(18.dp)) },
                    onClick = { expanded = false; library() })
            }
        }
    }
}

@Composable
internal fun NativeDock(
    path: String, wide: Boolean, light: Boolean, height: Dp, bottom: Dp,
    backdrop: GraphicsLayer?, open: (String) -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val tint = if (light) Color(0xfff6f6f7) else Color(0xff28282b)
    val active = if (path.startsWith("/collection/")) "/favorites" else path
    val fontScale = LocalDensity.current.fontScale
    val stacked = !wide || fontScale > 1.15f
    val surface = Modifier.padding(bottom = bottom).padding(horizontal = if (wide) 24.dp else 20.dp)
        .widthIn(max = if (wide) 498.dp else 420.dp).fillMaxWidth().height(height)
        .shadow(9.dp, CircleShape).clip(CircleShape)
    Box(surface) {
        // Reuse the page display list. Only the area inside the capsule is blurred.
        if (backdrop != null) {
            Box(Modifier.matchParentSize().graphicsLayer {
                val radius = 14.dp.toPx()
                renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
            }.drawBehind {
                translate((size.width - backdrop.size.width) / 2f,
                    size.height + bottom.toPx() - backdrop.size.height) { drawLayer(backdrop) }
            })
        }
        Row(Modifier.fillMaxSize().background(tint.copy(if (backdrop == null) .94f else .70f))
            .border(.8.dp, ink.copy(.17f), CircleShape).padding(4.dp).selectableGroup()) {
            mainTabs.forEach { tab ->
                val selected = active == tab
                val color = ink.copy(if (selected) 1f else .87f)
                val label = labels.getValue(tab)
                val fill = if (selected) ink.copy(if (light) .10f else .16f) else Color.Transparent
                Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape).background(fill)
                    .selectable(selected, role = Role.Tab) { open(tab) }
                    .semantics { if (fontScale > 1.6f) contentDescription = label },
                    contentAlignment = Alignment.Center) {
                    if (fontScale > 1.6f) {
                        Glyph(tab, color, Modifier.size(24.dp))
                    } else if (stacked) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Glyph(tab, color, Modifier.size(23.dp))
                            Text(label, color = color, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                        }
                    } else Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Glyph(tab, color, Modifier.size(20.dp))
                        Text(label, color = color, fontSize = 13.sp, maxLines = 1,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibraryMenu(
    path: String, light: Boolean, collections: List<Pair<String, String>>,
    close: () -> Unit, open: (String) -> Unit, toggleTheme: () -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val routes = listOf("/recent", "/unwatched", "/top", "/tasks", "/settings", "theme")
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(16.dp).widthIn(max = 508.dp).fillMaxWidth().heightIn(max = 576.dp),
            shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("MovieDB", Modifier.weight(1f).padding(start = 8.dp), fontWeight = FontWeight.Bold,
                        fontSize = 24.sp, letterSpacing = (-.8).sp)
                    IconButton(close, Modifier.semantics { contentDescription = "关闭菜单" }) { Glyph("close", ink) }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    routes.chunked(3).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { route ->
                                val theme = route == "theme"
                                val label = if (theme) (if (light) "切换深色" else "切换浅色") else labels.getValue(route)
                                Column(Modifier.weight(1f).clip(RoundedCornerShape(17.dp))
                                    .background(ink.copy(if (path == route) .17f else .055f))
                                    .clickable { if (theme) toggleTheme() else open(route) }
                                    .padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Glyph(route, ink, Modifier.size(23.dp))
                                    Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    if (collections.isNotEmpty()) {
                        Text("收藏夹", Modifier.padding(start = 8.dp, top = 10.dp), color = ink.copy(.62f), fontSize = 14.sp)
                        collections.forEach { (route, name) ->
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .clickable { open(route) }.heightIn(min = 48.dp).padding(horizontal = 9.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Glyph("folder", ink)
                                Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Glyph("next", ink.copy(.55f), Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
