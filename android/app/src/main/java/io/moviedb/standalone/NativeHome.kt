package io.moviedb.standalone

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.tween
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import org.json.JSONObject
import java.io.File

internal fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name)
internal fun JSONObject.rows(name: String) = optJSONArray(name)?.let { list ->
    List(list.length()) { list.getJSONObject(it) }
}.orEmpty()

@Composable
internal fun Artwork(path: String, modifier: Modifier, logo: Boolean = false, align: Alignment = Alignment.Center) {
    val context = LocalContext.current
    if (!path.startsWith("images/") || ".." in path || '\\' in path) return
    val file = remember(path) { File(context.filesDir, "library/static/$path") }
    if (!logo || align != Alignment.CenterStart) {
        AsyncImage(file, null, modifier, alignment = align, contentScale = if (logo) ContentScale.Fit else ContentScale.Crop)
        return
    }
    // Only brighten dark lettering on the shaded hero. Keep artwork previews and exports unchanged.
    val request = remember(file) { coil.request.ImageRequest.Builder(context).data(file).allowHardware(false).build() }
    var filter by remember(file) { mutableStateOf<ColorFilter?>(null) }
    AsyncImage(request, null, modifier, alignment = align, contentScale = ContentScale.Fit, colorFilter = filter,
        onSuccess = { state ->
            val image = (state.result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return@AsyncImage
            var brightness = 0L
            var samples = 0
            for (y in 0 until image.height step maxOf(1, image.height / 24)) {
                for (x in 0 until image.width step maxOf(1, image.width / 48)) {
                    val pixel = image.getPixel(x, y)
                    if (pixel ushr 24 < 128) continue
                    brightness += ((pixel shr 16) and 255) * 3 + ((pixel shr 8) and 255) * 6 + (pixel and 255)
                    samples++
                }
            }
            if (brightness < samples * 950L) {
                val lift = if (brightness < samples * 250L) 205f else 54f
                filter = ColorFilter.colorMatrix(ColorMatrix().apply {
                    for (i in 0..2) { this[i, i] = 1.25f; this[i, 4] = lift }
                })
            }
        })
}

@Composable
internal fun Landscape(modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(Brush.verticalGradient(listOf(Color(0xff1c2a54), Color(0xff935d7e), Color(0xffffb977))))
        drawCircle(Color(0xffffd8a0), h * .205f, Offset(w * .73f, h * .45f))
        repeat(3) { layer ->
            val ridge = Path().apply {
                moveTo(0f, h)
                for (x in 0..140) {
                    val v = x / 140f
                    val y = .55 + .13 * layer + .104 * kotlin.math.sin(v * 6.2 + layer * 2.2 - 1.2) +
                        .035 * kotlin.math.sin(v * 18 + layer.toDouble()) + .009 * kotlin.math.sin(v * 90.0)
                    lineTo(w * v, h * y.toFloat())
                }
                lineTo(w, h)
                close()
            }
            drawPath(ridge, listOf(Color(0xff6a516c), Color(0xff363558), Color(0xff161e35))[layer])
        }
        repeat(20) {
            drawCircle(Color.White.copy(.64f), .85.dp.toPx(),
                Offset(w * ((it * 37 + 7) % 101) / 101, h * ((it * 13 + 2) % 33) / 100))
        }
    }
}

@Composable
internal fun Welcome(ready: Boolean, short: Boolean, start: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.radialGradient(listOf(Color(0xff819acc).copy(.20f), Color.Transparent),
                Offset(size.width * .5f, size.height * .37f), size.minDimension * .76f))
        }
        MenuButton(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp))
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = LocalListBottom.current)
            .padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (!short) {
                Landscape(Modifier.widthIn(max = 360.dp).fillMaxWidth(.84f).aspectRatio(1.62f)
                    .clip(RoundedCornerShape(26.dp)))
                Spacer(Modifier.height(32.dp))
            }
            Text(if (ready) "媒体库还是空的" else "MovieDB", fontSize = if (ready) 30.sp else 43.sp,
                letterSpacing = if (ready) 0.sp else (-1.6).sp, fontWeight = FontWeight.Bold, color = ink)
            Spacer(Modifier.height(10.dp))
            Text(if (ready) "前往元数据，关联你的第一部作品。" else "连接网盘，建立你的电影和剧集库。",
                color = ink.copy(.72f), fontSize = 16.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(28.dp))
            Button(start, Modifier.height(52.dp).widthIn(min = 184.dp),
                colors = ButtonDefaults.buttonColors(containerColor = ink, contentColor = background)) {
                Text(if (ready) "前往元数据" else "添加片源", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Spacer(Modifier.width(10.dp))
                Glyph("next", background, Modifier.size(17.dp))
            }
        }
    }
}

@Composable
internal fun LibraryHome(
    home: JSONObject, scroll: LazyListState, width: Dp, height: Dp, bottom: Dp, autoPlay: Boolean,
    service: LocalService, open: (String) -> Unit, play: (String) -> Unit,
    onSearch: () -> Unit, onRefresh: () -> Unit, onOpenIsland: () -> Unit
) {
    val homeScope = rememberCoroutineScope()
    val context = LocalContext.current
    val homeMenu = remember(service, homeScope, onSearch, onRefresh, onOpenIsland) {
        listOf(
            MenuAction("搜索影片", "search", run = onSearch),
            MenuAction("刷新媒体库", "refresh", run = onRefresh),
            MenuAction("刷新评分", "star") {
                homeScope.launch {
                    try {
                        service.request("/manager/ratings/refresh", JSONObject())
                        onOpenIsland()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        android.widget.Toast.makeText(
                            context,
                            if (e is ServiceError) e.message.orEmpty() else "刷新评分失败",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            },
            MenuAction("任务中心", "/tasks", run = onOpenIsland)
        )
    }
    val featured = remember(home) { home.rows("featured") }
    val wide = width >= 600.dp
    val margin = if (wide) 20.dp else 16.dp
    val gap = 12.dp
    val recent = remember(home) { home.rows("recent_watch") }
    val spotlight = featured.ifEmpty { recent.take(1) }
    val continueWatching = if (featured.isEmpty()) recent.drop(1) else recent
    val posterWidth = if (wide) 112.dp else width * .28f
    val watchWidth = if (wide) (width * .205f).coerceIn(192.dp, 236.dp) else (width * .53f).coerceAtLeast(176.dp)
    val heroHeight = when {
        height < 480.dp -> height.coerceAtLeast(232.dp)
        wide && width > height -> (height * .53f).coerceIn(300.dp, 488.dp)
        wide -> (width * .70f).coerceAtMost(height * .56f)
        continueWatching.isEmpty() -> (height * .67f).coerceIn(320.dp, 600.dp)
        // Leave the first row's title and progress above the floating navigation on launch.
        else -> minOf(height * .655f, height - bottom - watchWidth * (9f / 16f) - 110.dp)
            .coerceIn(320.dp, 600.dp)
    }
    val atTop by remember(scroll) { derivedStateOf { scroll.firstVisibleItemIndex == 0 && !scroll.isScrollInProgress } }
    val ink = MaterialTheme.colorScheme.onSurface
    LazyColumn(state = scroll, modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottom + 28.dp)) {
        if (spotlight.isNotEmpty()) item("hero") {
            key(spotlight.size) {
                Box {
                    Hero(spotlight, heroHeight, wide, autoPlay && atTop, open, play)
                    Row(
                        Modifier.align(Alignment.TopEnd).statusBarsPadding()
                            .padding(end = margin - 2.dp, top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (!wide) {
                            Surface(
                                onClick = onSearch,
                                shape = CircleShape,
                                color = Color.Black.copy(.44f),
                                modifier = Modifier.size(44.dp).border(.7.dp, Color.White.copy(.16f), CircleShape)
                                    .semantics { contentDescription = "搜索" }
                            ) {
                                Box(contentAlignment = Alignment.Center) { Glyph("search", Color.White, Modifier.size(19.dp)) }
                            }
                        }
                        MenuButton(overImage = true, actions = homeMenu)
                    }
                }
            }
        }
        else item("heading") {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = margin, vertical = 8.dp)
                .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                if (!wide) {
                    Surface(
                        onClick = onSearch,
                        shape = CircleShape,
                        color = ink.copy(.08f),
                        modifier = Modifier.padding(end = 6.dp).size(44.dp).border(.7.dp, ink.copy(.12f), CircleShape)
                            .semantics { contentDescription = "搜索" }
                    ) {
                        Box(contentAlignment = Alignment.Center) { Glyph("search", ink, Modifier.size(19.dp)) }
                    }
                }
                MenuButton(actions = homeMenu)
            }
        }
        if (continueWatching.isNotEmpty()) item("watch") {
            Heading("继续观看", margin)
            key(continueWatching.first().text("play_url")) {
                LazyRow(contentPadding = PaddingValues(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    items(continueWatching) { entry ->
                        WatchCard(entry, watchWidth, open, play)
                    }
                }
            }
        }
        for ((key, name, route) in listOf(Triple("recent_added", "最近添加", "/recent"),
            Triple("unwatched", "未观看", "/unwatched"), Triple("top_movies", "最受好评的电影", "/top"))) {
            val entries = home.rows(key)
            if (entries.isEmpty()) continue
            item(key) {
                Heading(name, margin) { open(route) }
                LazyRow(contentPadding = PaddingValues(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    items(entries) { entry ->
                        Column(Modifier.width(posterWidth)
                            .clickable { open(entry.text("detail_url")) }) {
                            Box(Modifier.fillMaxWidth().aspectRatio(2f / 3).clip(RoundedCornerShape(if (wide) 10.dp else 12.dp))
                                .background(ink.copy(.08f)), Alignment.Center) {
                                if (entry.text("poster").isEmpty()) {
                                    val hue = 205 + ((entry.text("detail_url").hashCode() and 0xffff) % 65)
                                    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(
                                        Color.hsl(hue.toFloat(), .36f, .45f), Color(0xff161927)
                                    ))).padding(14.dp), Alignment.BottomStart) {
                                        Text(entry.text("title").replace(" · ", "\n"), color = Color.White, fontSize = 19.sp,
                                            lineHeight = 24.sp, fontWeight = FontWeight.Bold, maxLines = 4,
                                            overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Artwork(entry.text("poster"), Modifier.fillMaxSize())
                            }
                            Text(entry.text("title"), Modifier.padding(top = 7.dp), color = ink, fontSize = 13.sp, lineHeight = 18.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(entry.text("year"), entry.text("rating")).filter(String::isNotEmpty).joinToString(" · "),
                                color = ink.copy(.65f), fontSize = 12.sp, lineHeight = 16.sp)
                        }
                    }
                }
            }
        }
        val collections = home.rows("collections")
        if (collections.isNotEmpty()) item("collections") {
            Heading("收藏夹", margin) { open("/favorites") }
            LazyRow(contentPadding = PaddingValues(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(gap)) {
                items(collections) { entry ->
                    Surface(onClick = { open(entry.text("detail_url")) }, shape = CircleShape, color = ink.copy(.09f)) {
                        Text(entry.text("name") + "  " + entry.text("item_count"), Modifier.padding(15.dp, 10.dp), color = ink, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                }
            }
        }
        item("shelves") {
            val rows by produceState(emptyList<JSONObject>(), home) {
                try {
                    value = withContext(Dispatchers.IO) {
                        JSONObject(nativeCall("browse", "/shelves").toString()).rows("shelves")
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    android.util.Log.w("MovieDB", "无法读取分类海报", e)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                rows.forEach { ShelfRow(it, margin, open) }
            }
        }
    }
}

@Composable
private fun Heading(title: String, margin: Dp, open: (() -> Unit)? = null) {
    val ink = MaterialTheme.colorScheme.onSurface
    Row(Modifier.fillMaxWidth().padding(horizontal = margin).padding(top = 7.dp, bottom = 2.dp)
        .heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        if (open != null) TextButton(open) { Text("查看全部", color = ink.copy(.75f), fontSize = 13.sp); Glyph("next", ink, Modifier.size(14.dp)) }
    }
}

@Composable
private fun WatchCard(entry: JSONObject, width: Dp, open: (String) -> Unit, play: (String) -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val progress = entry.optJSONObject("progress")
    Column(Modifier.width(width).clickable { open(entry.text("detail_url")) }) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(12.dp)).background(Color(0xff313742))) {
            if (entry.text("backdrop").isEmpty()) Landscape(Modifier.fillMaxSize())
            else Artwork(entry.text("backdrop"), Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.Center).size(34.dp).clip(CircleShape)
                .background(Color.Black.copy(.52f))
                .border(.8.dp, Color.White.copy(.32f), CircleShape)
                .semantics { contentDescription = "播放" + entry.text("title") }
                .clickable { play(entry.text("play_url")) }, Alignment.Center) {
                Glyph("play", Color.White, Modifier.size(16.dp).offset(x = 1.dp))
            }
            val ratio = (progress?.optDouble("ratio", 0.0)?.toFloat() ?: 0f).coerceIn(0f, 1f)
            if (ratio > 0f) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp).height(3.dp)
                    .clip(CircleShape).background(Color.Black.copy(.42f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(ratio.coerceAtLeast(.03f))
                        .background(Color.White, CircleShape))
                }
            }
        }
        Text(entry.text("title"), Modifier.padding(top = 7.dp), color = ink, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOf(entry.text("subtitle"), progress?.text("position_label").orEmpty()).filter(String::isNotBlank).joinToString(" · "),
            color = ink.copy(.66f), fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Hero(items: List<JSONObject>, height: Dp, wide: Boolean, autoPlay: Boolean,
                 open: (String) -> Unit, play: (String) -> Unit) {
    val count = items.size
    // Extra cycles keep the last-to-first transition a single swipe in either direction.
    val start = if (count > 1) count * 500 else 0
    val state = rememberPagerState(initialPage = start) { if (count > 1) count * 1001 else 1 }
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val dragged by state.interactionSource.collectIsDraggedAsState()
    val scope = rememberCoroutineScope()
    val compact = height < 360.dp
    val background = MaterialTheme.colorScheme.background
    LaunchedEffect(count, autoPlay, pressed, dragged, state.settledPage) {
        if (count <= 1 || !autoPlay || pressed || dragged) return@LaunchedEffect
        delay(6000)
        if (!state.isScrollInProgress) {
            if (state.currentPage == state.pageCount - 1) state.scrollToPage(start + count - 1)
            state.animateScrollToPage(state.currentPage + 1, animationSpec = tween(650))
        }
    }
    Box(Modifier.fillMaxWidth().height(height)) {
        HorizontalPager(state, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
            val item = items[page % count]
            val title = item.text("title")
            val local = item.text("backdrop").ifEmpty { item.text("poster") }
            Box(Modifier.fillMaxSize().background(Color.Black).clickable(interactions, null) { open(item.text("detail_url")) }) {
                if (local.isEmpty()) Landscape(Modifier.fillMaxSize())
                else Artwork(local, Modifier.fillMaxSize(), align = if (wide) androidx.compose.ui.BiasAlignment(0f, -.5f) else Alignment.Center)
                if (wide) Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                    listOf(Color.Black.copy(.64f), Color.Transparent))))
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    0f to Color.Black.copy(.03f), .33f to Color.Transparent, .78f to Color.Black.copy(.67f), .88f to Color.Black.copy(.8f),
                    1f to background)))
                val progress = item.optJSONObject("progress")
                if (progress != null) {
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Color.White.copy(.23f))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(progress.optDouble("ratio", 0.0).toFloat().coerceIn(0f, 1f)).background(Color.White))
                    }
                }
                Column(Modifier.align(Alignment.BottomStart).padding(horizontal = if (wide) 24.dp else 20.dp)
                    .padding(bottom = if (items.size > 1) 42.dp else 28.dp)
                    .widthIn(max = 532.dp).fillMaxWidth(), horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally) {
                    if (item.text("logo").isNotBlank() && item.text("backdrop").isNotBlank()) {
                        Artwork(item.text("logo"), Modifier.widthIn(max = if (wide) 288.dp else 340.dp).fillMaxWidth(if (wide) 1f else .72f).height((height * .17f).coerceAtMost(88.dp))
                            .semantics { contentDescription = title }, logo = true, align = if (wide) Alignment.CenterStart else Alignment.Center)
                    } else Text(title, color = Color.White, fontSize = if (compact) 22.sp else 27.sp, lineHeight = if (compact) 28.sp else 38.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val facts = listOf(item.text("subtitle"), progress?.text("position_label")?.let { "已观看 $it" }, item.text("year"), item.text("type_label"), item.text("runtime").takeIf { !compact && height > 450.dp },
                        item.text("rating").takeIf { it.isNotEmpty() }?.let { "IMDb $it" },
                        item.text("douban_rating").takeIf { it.isNotEmpty() }?.let { "豆瓣 $it" })
                        .filterNotNull().filter(String::isNotBlank).joinToString("  ·  ")
                    Text(facts, Modifier.padding(top = 9.dp), color = Color.White, fontSize = if (wide) 13.sp else 12.sp, lineHeight = 17.sp,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (height > 392.dp && item.text("overview").isNotBlank()) Text(item.text("overview"),
                        Modifier.padding(top = 7.dp), color = Color.White.copy(.85f), fontSize = 12.sp,
                        lineHeight = 17.sp, maxLines = if (height > 500.dp) 3 else 2,
                        textAlign = TextAlign.Start, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val target = item.text("play_url")
                        if (target.isNotEmpty()) Button({ play(target) }, Modifier.height(if (wide) 40.dp else 46.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) {
                            Glyph("play", Color.Black, Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            val label = when {
                                progress?.optBoolean("completed") == true -> "播放"
                                progress != null || item.text("play_label") == "继续播放" -> "继续观看"
                                else -> "播放"
                            }
                            Text(label, fontWeight = FontWeight.Bold, fontSize = if (wide) 13.sp else 14.sp)
                        }
                        Button({ open(item.text("detail_url")) }, Modifier.height(if (wide) 40.dp else 46.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(.19f), contentColor = Color.White)) {
                            Text("详情", fontSize = if (wide) 13.sp else 14.sp)
                        }
                    }
                }
            }
        }
        if (count > 1 && wide) Row(Modifier.align(Alignment.BottomEnd).padding(end = 26.dp, bottom = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (step in listOf(-1, 1)) {
                Surface(onClick = {
                    scope.launch {
                        val next = state.currentPage + step
                        state.animateScrollToPage(next.coerceIn(0, state.pageCount - 1), animationSpec = tween(420))
                    }
                }, shape = CircleShape, color = Color.Black.copy(.48f),
                    modifier = Modifier.size(40.dp).semantics { contentDescription = if (step < 0) "上一张" else "下一张" }) {
                    Box(contentAlignment = Alignment.Center) { Glyph(if (step < 0) "back" else "next", Color.White) }
                }
            }
        }
        if (items.size > 1) Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(items.size) { index ->
                val selected = index == state.currentPage % count
                Box(Modifier.size(if (selected) 18.dp else 6.dp, 6.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(if (selected) 1f else .45f)))
            }
        }
    }
}
