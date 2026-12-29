package io.moviedb.standalone

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun GlobalSearchOverlay(
    visible: Boolean,
    wide: Boolean,
    light: Boolean,
    backdrop: GraphicsLayer?,
    open: (String) -> Unit,
    close: () -> Unit
) {
    val progress = rememberPanelProgress(visible, false, close)
    val exiting by remember { derivedStateOf { progress.value > 0f } }
    if (!visible && !exiting) return

    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("all") }
    var items by remember { mutableStateOf<List<JSONObject>?>(null) }
    var failed by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val ink = MaterialTheme.colorScheme.onSurface

    LaunchedEffect(Unit) {
        try {
            items = withContext(Dispatchers.IO) {
                JSONObject(nativeCall("browse", "/search").toString()).rows("items")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            failed = true
        }
    }

    LaunchedEffect(visible) {
        if (!visible) {
            keyboard?.hide()
            return@LaunchedEffect
        }
        snapshotFlow { progress.value }.first { it >= .5f }
        runCatching {
            focus.requestFocus()
            keyboard?.show()
        }
    }

    val allItems = items.orEmpty()
    val results = remember(allItems, query, filter) {
        val term = query.trim()
        allItems.filter { item ->
            val typeOk = filter == "all" || item.text("type") == filter
            if (!typeOk) return@filter false
            if (term.isEmpty()) return@filter true
            item.text("title").contains(term, true) ||
                item.text("original_title").contains(term, true) ||
                item.text("title_id").contains(term, true) ||
                item.text("year").contains(term, true) ||
                item.strings("genres").any { it.contains(term, true) }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(Color.Black.copy((if (light) .14f else .42f) * progress.value)) }
            .clickable(remember { MutableInteractionSource() }, null) {
                keyboard?.hide()
                close()
            },
        contentAlignment = Alignment.TopCenter
    ) {
        Box(Modifier.graphicsLayer {
            val p = progress.value
            alpha = p
            if (wide) translationY = (1f - p) * 8.dp.toPx()
            else {
                transformOrigin = TransformOrigin(.88f, .04f)
                scaleX = .88f + .12f * p
                scaleY = scaleX
            }
        }) {
            BoxWithConstraints(
                Modifier
                    .topSafePadding()
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                val maxPanelHeight = (maxHeight * .86f).coerceIn(260.dp, 640.dp)
                FrostedSurface(
                    light = light,
                    backdrop = backdrop,
                    shape = MaterialTheme.shapes.extraLarge,
                    elevation = 16.dp,
                    surfaceAlpha = if (backdrop == null) .96f else if (light) .74f else .78f,
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        .heightIn(max = maxPanelHeight)
                        .clickable(remember { MutableInteractionSource() }, null) { }
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SearchField(query, "搜索片名、原名、年份或 IMDb 编号",
                                Modifier.weight(1f).focusRequester(focus)) { query = it }
                            TextButton(
                                onClick = { keyboard?.hide(); close() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.semantics { contentDescription = "关闭搜索" }
                            ) {
                                Text("取消", color = ink, style = MaterialTheme.typography.labelLarge)
                            }
                        }

                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf("all" to "全部", "movie" to "电影", "series" to "剧集").forEach { (key, label) ->
                                MovieFilter(filter == key, label) { filter = key }
                            }
                            if (items != null) {
                                Spacer(Modifier.weight(1f))
                                Text(
                                    if (query.isBlank()) "共 ${results.size} 部" else "${results.size} 条结果",
                                    style = MaterialTheme.typography.bodySmall.tabular,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        HorizontalDivider(thickness = Dp.Hairline, color = ink.copy(.1f))

                        when {
                            failed -> Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                                Text("读取片库索引失败", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                            }
                            items == null -> Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
                            }
                            else -> {
                                val shown = if (query.isBlank()) results.take(6) else results
                                LazyColumn(
                                    modifier = Modifier.weight(1f, fill = false),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (query.isBlank()) {
                                        item("shortcuts") {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                listOf(
                                                    Triple("/catalog", "分类浏览", "/catalog"),
                                                    Triple("/recent", "最近添加", "/recent")
                                                ).forEach { (route, label, icon) ->
                                                    Row(
                                                        Modifier
                                                            .weight(1f)
                                                            .clip(MaterialTheme.shapes.small)
                                                            .background(ink.copy(if (light) .065f else .08f))
                                                            .clickable {
                                                                keyboard?.hide()
                                                                close()
                                                                open(route)
                                                            }
                                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                    ) {
                                                        Glyph(icon, ink, Modifier.size(17.dp))
                                                        Text(label, style = MaterialTheme.typography.labelMedium)
                                                        Spacer(Modifier.weight(1f))
                                                        Glyph("next", ink.copy(.5f), Modifier.size(14.dp))
                                                    }
                                                }
                                            }
                                            if (shown.isNotEmpty()) {
                                                Text(
                                                    "快速直达",
                                                    Modifier.padding(top = 10.dp, bottom = 2.dp, start = 4.dp),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Medium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                    if (shown.isEmpty()) {
                                        item("empty") {
                                            Column(
                                                Modifier.fillMaxWidth().padding(vertical = 26.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text("没有找到匹配的作品", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                                                TextButton({
                                                    keyboard?.hide()
                                                    close()
                                                    open("/catalog")
                                                }) { Text("前往分类筛选") }
                                            }
                                        }
                                    } else {
                                        items(shown, key = { it.text("title_id") }) { item ->
                                            SearchResultRow(item, light) {
                                                keyboard?.hide()
                                                close()
                                                open(item.text("detail_url"))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(item: JSONObject, light: Boolean, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val meta = buildList {
        add(item.text("type_label"))
        if (item.text("year").isNotBlank()) add(item.text("year"))
        val genres = item.strings("genres").take(2).joinToString(" / ")
        if (genres.isNotBlank()) add(genres)
    }.joinToString(" · ")
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            Modifier.size(44.dp, 66.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(ink.copy(if (light) .08f else .12f)),
            contentAlignment = Alignment.Center
        ) {
            if (item.text("poster").isBlank()) Glyph(HOME, ink.copy(.4f), Modifier.size(18.dp))
            else Artwork(item.text("poster"), Modifier.fillMaxSize())
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(item.text("title"), style = listTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val original = item.text("original_title")
            if (original.isNotBlank() && !original.equals(item.text("title"), ignoreCase = true)) {
                Text(original, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (item.text("rating").isNotBlank()) {
            Text(
                item.text("rating"),
                style = MaterialTheme.typography.titleSmall.tabular,
                color = ink.copy(.85f)
            )
        }
        Glyph("next", ink.copy(.48f), Modifier.size(15.dp))
    }
}
