package io.moviedb.standalone

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun GlobalSearchOverlay(
    visible: Boolean,
    light: Boolean,
    backdrop: GraphicsLayer?,
    open: (String) -> Unit,
    close: () -> Unit
) {
    if (!visible) return
    BackHandler { close() }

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

    LaunchedEffect(Unit) {
        delay(80)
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
            .background(Color.Black.copy(if (light) .14f else .42f))
            .clickable(remember { MutableInteractionSource() }, null) {
                keyboard?.hide()
                close()
            },
        contentAlignment = Alignment.TopCenter
    ) {
        AnimatedVisibility(
            visible = true,
            enter = fadeIn(tween(140)) + scaleIn(
                initialScale = .95f,
                transformOrigin = TransformOrigin(.5f, .08f),
                animationSpec = spring(dampingRatio = .82f, stiffness = Spring.StiffnessMedium)
            ),
            exit = fadeOut(tween(100)) + scaleOut(targetScale = .96f)
        ) {
            BoxWithConstraints(
                Modifier
                    .statusBarsPadding()
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                val maxPanelHeight = (maxHeight * .86f).coerceIn(260.dp, 640.dp)
                FrostedSurface(
                    light = light,
                    backdrop = backdrop,
                    shape = RoundedCornerShape(24.dp),
                    elevation = 16.dp,
                    surfaceAlpha = if (backdrop == null) .96f else if (light) .74f else .78f,
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        .heightIn(max = maxPanelHeight)
                        .clickable(remember { MutableInteractionSource() }, null) { }
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it },
                                modifier = Modifier.weight(1f).focusRequester(focus),
                                singleLine = true,
                                shape = CircleShape,
                                leadingIcon = { Glyph("search", ink.copy(.65f), Modifier.size(18.dp)) },
                                trailingIcon = if (query.isEmpty()) null else {
                                    {
                                        IconButton(
                                            onClick = { query = "" },
                                            modifier = Modifier.semantics { contentDescription = "清空搜索" }
                                        ) { Glyph("close", ink.copy(.75f), Modifier.size(17.dp)) }
                                    }
                                },
                                placeholder = {
                                    Text("搜索片名、原名、年份或 IMDb 编号", fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = ink.copy(if (light) .07f else .09f),
                                    unfocusedContainerColor = ink.copy(if (light) .06f else .07f),
                                    focusedBorderColor = ink.copy(.22f),
                                    unfocusedBorderColor = Color.Transparent
                                )
                            )
                            TextButton(
                                onClick = { keyboard?.hide(); close() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.semantics { contentDescription = "关闭搜索" }
                            ) {
                                Text("取消", color = ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            }
                        }

                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf("all" to "全部", "movie" to "电影", "series" to "剧集").forEach { (key, label) ->
                                FilterChip(
                                    selected = filter == key,
                                    onClick = { filter = key },
                                    label = { Text(label, fontSize = 13.sp) },
                                    shape = CircleShape,
                                    border = null,
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = ink.copy(if (light) .07f else .09f),
                                        labelColor = ink.copy(.84f),
                                        selectedContainerColor = ink,
                                        selectedLabelColor = MaterialTheme.colorScheme.background
                                    )
                                )
                            }
                            if (items != null) {
                                Spacer(Modifier.weight(1f))
                                Text(
                                    if (query.isBlank()) "共 ${results.size} 部" else "${results.size} 条结果",
                                    fontSize = 12.sp,
                                    color = ink.copy(.6f)
                                )
                            }
                        }

                        HorizontalDivider(color = ink.copy(.1f))

                        when {
                            failed -> Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                                Text("读取片库索引失败", color = ink.copy(.68f), fontSize = 14.sp)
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
                                                            .clip(RoundedCornerShape(14.dp))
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
                                                        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                                        Spacer(Modifier.weight(1f))
                                                        Glyph("next", ink.copy(.5f), Modifier.size(14.dp))
                                                    }
                                                }
                                            }
                                            if (shown.isNotEmpty()) {
                                                Text(
                                                    "快速直达",
                                                    Modifier.padding(top = 10.dp, bottom = 2.dp, start = 4.dp),
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = ink.copy(.58f)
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
                                                Text("没有找到匹配的作品", color = ink.copy(.72f), fontSize = 14.sp)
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
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            Modifier.size(44.dp, 66.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(ink.copy(if (light) .08f else .12f)),
            contentAlignment = Alignment.Center
        ) {
            if (item.text("poster").isBlank()) Glyph(HOME, ink.copy(.4f), Modifier.size(18.dp))
            else Artwork(item.text("poster"), Modifier.fillMaxSize())
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(item.text("title"), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val original = item.text("original_title")
            if (original.isNotBlank() && !original.equals(item.text("title"), ignoreCase = true)) {
                Text(original, fontSize = 12.sp, color = ink.copy(.58f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(meta, fontSize = 12.sp, color = ink.copy(.66f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (item.text("rating").isNotBlank()) {
            Text(
                item.text("rating"),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = ink.copy(.85f)
            )
        }
        Glyph("next", ink.copy(.48f), Modifier.size(15.dp))
    }
}
