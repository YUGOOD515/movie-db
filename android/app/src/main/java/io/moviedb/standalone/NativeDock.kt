package io.moviedb.standalone

import androidx.compose.foundation.Canvas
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
    "play" to "M6 3L21 12L6 21Z",
    "next" to "M9 5L16 12L9 19"
)

@Composable
internal fun Glyph(name: String, tint: Color, modifier: Modifier = Modifier.size(21.dp)) {
    val outline = remember(name) { symbols[name]?.let { PathParser().parsePathString(it).toPath() } }
    Canvas(modifier) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            if (outline == null) listOf(4f, 12f, 20f).forEach { drawCircle(tint, 2f, Offset(it, 12f)) }
            else drawPath(outline, tint, style = if (name == "play") Fill else
                Stroke(1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
internal fun NativeDock(
    modifier: Modifier, path: String, wide: Boolean, short: Boolean, light: Boolean, menu: Boolean,
    show: (Boolean) -> Unit, open: (String) -> Unit, toggleTheme: () -> Unit
) {
    val tabs = if (wide) primaryTabs else primaryTabs.take(2)
    val active = if (path.startsWith("/title/")) HOME else path
    val bg = if (light) Color(0xfff1f2f5) else Color(0xff282b30)
    val ink = MaterialTheme.colorScheme.onSurface
    val height = if (short) 50.dp else 64.dp
    Row(modifier.padding(horizontal = 12.dp, vertical = if (short) 5.dp else 10.dp)
        .widthIn(max = if (wide) 660.dp else 324.dp).fillMaxWidth().height(height),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(Modifier.weight(1f).fillMaxHeight(), shape = CircleShape, color = bg, shadowElevation = 8.dp) {
            Row(Modifier.padding(4.dp)) {
                tabs.forEach { tab ->
                    val selected = active == tab
                    val bgColor = if (selected) ink.copy(alpha = .13f) else Color.Transparent
                    val weight = if (selected) FontWeight.Bold else FontWeight.Medium
                    Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape).background(bgColor)
                        .selectable(selected, role = Role.Tab, onClick = { open(tab) }), Alignment.Center) {
                        if (wide || short) Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Glyph(tab, ink)
                            Text(labels.getValue(tab), color = ink, fontSize = 15.sp, fontWeight = weight)
                        } else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Glyph(tab, ink)
                            Text(labels.getValue(tab), color = ink, fontSize = 12.sp, lineHeight = 18.sp, fontWeight = weight)
                        }
                    }
                }
            }
        }
        Box {
            val invert = menu || active !in tabs
            Surface(Modifier.size(height), color = if (invert) ink else bg, shape = CircleShape, shadowElevation = 8.dp) {
                Box(Modifier.semantics { contentDescription = "更多" }.clickable(role = Role.Button) { show(!menu) },
                    Alignment.Center) { Glyph("more", if (invert) bg else ink) }
            }
            DropdownMenu(menu, { show(false) }, containerColor = bg, shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp)) {
                labels.filterKeys { it !in tabs }.forEach { (route, title) ->
                    DropdownMenuItem(text = { Text(title, color = ink) }, onClick = { show(false); open(route) })
                }
                HorizontalDivider(color = ink.copy(alpha = .12f))
                DropdownMenuItem(text = { Text(if (light) "切换深色" else "切换浅色", color = ink) },
                    onClick = { show(false); toggleTheme() })
            }
        }
    }
}
