package io.moviedb.standalone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight

private val labels = linkedMapOf(
    HOME to "媒体库", SOURCES to "源数据", "/media" to "个性化", "/catalog" to "分类",
    "/favorites" to "收藏", "/recent" to "最近添加", "/unwatched" to "未观看",
    "/top" to "最受好评", "/settings" to "设置"
)
private val symbols = mapOf(
    HOME to "M5 3H19Q21 3 21 5V19Q21 21 19 21H5Q3 21 3 19V5Q3 3 5 3ZM7 3V21M17 3V21M3 8H7M3 16H7M17 8H21M17 16H21M7 12H17",
    SOURCES to "M3 6C3 1 21 1 21 6C21 11 3 11 3 6V18C3 23 21 23 21 18V6M3 12C3 17 21 17 21 12",
    "/media" to "M13 21C8 22 2 18 2 12C2 6 7 2 12 2C18 2 22 6 22 11C22 15 19 16 16 16H14Q12 16 13 18Q15 21 13 21ZM7 12H7.5M9 7.8H9.5M14 7H14.5M17 11H17.5",
    "/catalog" to "M3 3H10V10H3ZM14 3H21V10H14ZM3 14H10V21H3ZM14 14H21V21H14Z",
    "/favorites" to "M5 21V5Q5 3 7 3H17Q19 3 19 5V21L12 16Z",
    "back" to "M15 4L7 12L15 20",
    "sidebar" to "M5 3H19Q22 3 22 6V18Q22 21 19 21H5Q2 21 2 18V6Q2 3 5 3ZM9 3V21M5 8H6M5 12H6",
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
    val outline = remember(name) { symbols[name]?.let { PathParser().parsePathString(it).toPath() } }
    Canvas(modifier.size(21.dp)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            if (outline == null) listOf(4f, 12f, 20f).forEach { drawCircle(tint, 2f, Offset(it, 12f)) }
            else drawPath(outline, tint, style = if (name == "play") Fill else
                Stroke(1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

private val destinations = listOf(HOME, "/catalog", "/favorites")

@Composable
internal fun NativeDock(
    modifier: Modifier, path: String, compact: Boolean, light: Boolean,
    toggle: () -> Unit, open: (String) -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val surface = if (light) Color(0xfffafafa) else Color(0xff232427)
    val active = when {
        path.startsWith("/title/") || path in listOf("/recent", "/unwatched", "/top") -> HOME
        path.startsWith("/collection") -> "/favorites"
        else -> path
    }
    val height = if (compact) 54.dp else 62.dp
    val border = BorderStroke(1.dp, ink.copy(.09f))
    Row(modifier.padding(horizontal = 10.dp, vertical = if (compact) 4.dp else 9.dp)
        .widthIn(max = 438.dp).fillMaxWidth().height(height),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(onClick = toggle, modifier = Modifier.size(height).semantics {
            contentDescription = "打开侧栏"
        }, color = if (active !in destinations) ink else surface, shape = CircleShape,
            border = border, shadowElevation = 6.dp) {
            Box(contentAlignment = Alignment.Center) {
                Glyph("sidebar", if (active !in destinations) surface else ink, Modifier.size(23.dp))
            }
        }
        Surface(Modifier.weight(1f).fillMaxHeight(), shape = CircleShape, color = surface,
            border = border, shadowElevation = 6.dp) {
            BoxWithConstraints(Modifier.padding(4.dp)) {
                val stack = maxWidth < 308.dp
                Row {
                    destinations.forEach { tab ->
                        val selected = active == tab
                        val color = if (selected) ink else ink.copy(.74f)
                        Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                            .background(if (selected) ink.copy(.13f) else Color.Transparent)
                            .selectable(selected, role = Role.Tab, onClick = { open(tab) }), Alignment.Center) {
                            if (stack) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Glyph(tab, color, Modifier.size(19.dp))
                                Text(labels.getValue(tab), color = color, fontSize = 11.sp, lineHeight = 16.sp)
                            } else Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                Glyph(tab, color)
                                Text(labels.getValue(tab), color = color, fontSize = 15.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibrarySidebar(
    modifier: Modifier, path: String, light: Boolean, collections: List<Pair<String, String>>,
    close: () -> Unit, open: (String) -> Unit, toggleTheme: () -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val surface = if (light) Color(0xfff0f1f4) else Color(0xff1b1c1f)
    @Composable fun section(title: String) {
        Text(title, Modifier.padding(start = 15.dp, top = 12.dp, bottom = 5.dp),
            color = ink.copy(.55f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
    @Composable fun entry(route: String, title: String = labels.getValue(route), symbol: String = route) {
        val selected = route == path || (route == HOME && path.startsWith("/title/"))
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(15.dp))
            .background(if (selected) ink.copy(.12f) else Color.Transparent)
            .selectable(selected, role = Role.Tab) { open(route) }.padding(horizontal = 15.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            Glyph(symbol, ink.copy(.86f), Modifier.size(20.dp))
            Text(title, color = ink, fontSize = 16.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Surface(modifier, shape = RoundedCornerShape(25.dp), color = surface, border = BorderStroke(1.dp, ink.copy(.06f))) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("MovieDB", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 23.sp,
                    letterSpacing = (-.8).sp, color = ink)
                IconButton(close, Modifier.semantics { contentDescription = "收起侧栏" }) { Glyph("sidebar", ink) }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                section("媒体库")
                entry(HOME, "首页")
                entry("/catalog")
                entry("/favorites")
                section("浏览")
                entry("/recent")
                entry("/unwatched")
                entry("/top")
                section("管理")
                entry(SOURCES)
                entry("/media")
                entry("/tasks", "任务中心")
                entry("/settings")
                if (collections.isNotEmpty()) {
                    section("收藏夹")
                    collections.forEach { (route, name) -> entry(route, name, "folder") }
                }
            }
            HorizontalDivider(color = ink.copy(.09f))
            Row(Modifier.fillMaxWidth().height(52.dp).clip(CircleShape).clickable(onClick = toggleTheme)
                .padding(horizontal = 15.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                Glyph("theme", ink, Modifier.size(20.dp))
                Text(if (light) "切换深色" else "切换浅色", color = ink, fontSize = 15.sp)
            }
        }
    }
}
