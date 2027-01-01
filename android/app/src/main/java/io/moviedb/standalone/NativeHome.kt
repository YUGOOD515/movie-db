package io.moviedb.standalone

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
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
import androidx.compose.ui.layout.onGloballyPositioned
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
        val animate = motionEnabled() && !logo
        val request = remember(file, animate) {
            coil.request.ImageRequest.Builder(context).data(file).crossfade(if (animate) 140 else 0).build()
        }
        AsyncImage(request, null, modifier, alignment = align, contentScale = if (logo) ContentScale.Fit else ContentScale.Crop)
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
internal fun EmptyLibrary(short: Boolean, start: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.radialGradient(listOf(Color(0xff819acc).copy(.20f), Color.Transparent),
                Offset(size.width * .5f, size.height * .37f), size.minDimension * .76f))
        }
        MenuButton(Modifier.align(Alignment.TopEnd).topSafePadding().padding(12.dp))
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = LocalListBottom.current)
            .padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (!short) {
                Landscape(Modifier.widthIn(max = 360.dp).fillMaxWidth(.84f).aspectRatio(1.62f)
                    .clip(RoundedCornerShape(26.dp)))
                Spacer(Modifier.height(32.dp))
            }
            Text("媒体库还是空的", fontSize = 30.sp, lineHeight = 36.sp,
                letterSpacing = (-0.4).sp, fontWeight = FontWeight.Bold, color = ink)
            Spacer(Modifier.height(10.dp))
            Text("匹配明确的作品会自动入库。可前往片源与网盘选择目录或核对其他作品。",
                color = ink.copy(.72f), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            Spacer(Modifier.height(28.dp))
            Button(start, Modifier.height(52.dp).widthIn(min = 184.dp),
                colors = ButtonDefaults.buttonColors(containerColor = ink, contentColor = background)) {
                Text("前往片源与网盘", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(10.dp))
                Glyph("next", background, Modifier.size(17.dp))
            }
        }
    }
}

@Composable
internal fun LibraryHome(
    home: JSONObject, scroll: ScrollState, width: Dp, height: Dp, bottom: Dp, autoPlay: () -> Boolean,
    service: LocalService, open: (String) -> Unit, play: (String) -> Unit, toast: (String) -> Unit,
    openArtwork: (String, ArtworkOrigin?) -> Unit,
    onSearch: () -> Unit, onRefresh: () -> Unit, onOpenIsland: () -> Unit, onOpenShowcase: () -> Unit
) {
    val homeScope = rememberCoroutineScope()
    var menuOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val spotlight = remember(home) { home.rows("featured") }
    val homeMenu = remember(service, homeScope, onSearch, onRefresh, onOpenIsland, onOpenShowcase, spotlight.isNotEmpty()) {
        buildList {
            add(MenuAction("搜索影片", "search", run = onSearch))
            if (spotlight.isNotEmpty()) add(MenuAction("沉浸式海报墙", "maximize", run = onOpenShowcase))
            add(MenuAction("刷新媒体库", "refresh", run = onRefresh))
            add(MenuAction("刷新评分", "star") {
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
            })
            add(MenuAction("AI 导入助手", "sparkles", run = onOpenIsland))
        }
    }
    val wide = width >= MovieLayout.wide
    val margin = LocalPageEdge.current
    val gap = MovieLayout.gap
    val continueWatching = remember(home) { home.rows("recent_watch") }
    val posterWidth = MovieLayout.homePosterWidth(width)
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
    val ink = MaterialTheme.colorScheme.onSurface
    val heroHeightPx = with(androidx.compose.ui.platform.LocalDensity.current) { heroHeight.roundToPx() }
    val extension = coverExtension(height, wide)
    val heroInteractions = remember { MutableInteractionSource() }
    val heroPressed by heroInteractions.collectIsPressedAsState()
    val heroCount = spotlight.size
    val heroStart = if (heroCount > 1) heroCount * 500 else 0
    val heroPager = key(heroCount) {
        rememberPagerState(initialPage = heroStart) { if (heroCount > 1) heroCount * 1001 else 1 }
    }
    val heroDragged by heroPager.interactionSource.collectIsDraggedAsState()
    val canPlay by rememberUpdatedState(autoPlay)
    LaunchedEffect(heroPager, menuOpen, heroPressed, heroDragged, heroHeightPx, heroPager.settledPage) {
        if (heroCount <= 1 || menuOpen || heroPressed || heroDragged) return@LaunchedEffect
        snapshotFlow { canPlay() && !scroll.isScrollInProgress && scroll.value < heroHeightPx }.collectLatest { visible ->
            if (!visible) return@collectLatest
            delay(6000)
            if (!heroPager.isScrollInProgress) {
                if (heroPager.currentPage == heroPager.pageCount - 1) heroPager.scrollToPage(heroStart + heroCount - 1)
                heroPager.animateScrollToPage(heroPager.currentPage + 1, animationSpec = tween(650))
            }
        }
    }
    // 首页仅有固定几组片单。纵向整体移动，避免反复创建整行海报和重新查询分类。
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = bottom + 28.dp)) {
        if (spotlight.isNotEmpty()) {
            Box {
                HeroBackdropLayer(
                    items = spotlight,
                    state = heroPager,
                    width = width,
                    height = heroHeight,
                    wide = wide,
                    extension = extension,
                    active = { canPlay() && !menuOpen && !heroPressed && !heroDragged && !scroll.isScrollInProgress && scroll.value < heroHeightPx }
                )
                HeroForeground(spotlight, heroPager, heroInteractions, heroHeight, wide, openArtwork, play)
                Row(
                    Modifier.align(Alignment.TopEnd).topSafePadding()
                        .padding(end = margin - MovieLayout.touchInset, top = MovieLayout.actionTop),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CircleAction("maximize", "沉浸式海报墙", overImage = true, onClick = onOpenShowcase)
                    if (!wide) CircleAction("search", "全局搜索", overImage = true, onClick = onSearch)
                    MenuButton(overImage = true, actions = homeMenu, onExpanded = { menuOpen = it })
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().topSafePadding().padding(horizontal = margin - MovieLayout.touchInset, vertical = MovieLayout.actionTop)
                .heightIn(min = MovieLayout.touch), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                if (!wide) CircleAction("search", "全局搜索", onClick = onSearch)
                MenuButton(actions = homeMenu)
            }
        }
        if (continueWatching.isNotEmpty()) {
            Heading("继续观看", margin)
            key(continueWatching.first().text("play_url")) {
                LazyRow(contentPadding = PaddingValues(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    items(continueWatching) { entry ->
                        WatchCard(entry, watchWidth, openArtwork, play)
                    }
                }
            }
        }
        val collections = home.rows("collections")
        if (collections.isNotEmpty()) {
            Heading("收藏夹", margin) { open("/favorites") }
            LazyRow(contentPadding = PaddingValues(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(gap)) {
                items(collections) { entry ->
                    Surface(onClick = { open(entry.text("detail_url")) }, shape = CircleShape, color = ink.copy(.09f)) {
                        Text(entry.text("name") + "  " + entry.text("item_count"), Modifier.padding(15.dp, 10.dp), color = ink, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        val recentAdded = home.rows("recent_added")
        if (recentAdded.isNotEmpty()) {
            key("recent_added") {
                Heading("最近添加", margin)
                LazyRow(contentPadding = PaddingValues(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    items(recentAdded) { entry ->
                        PosterCard(entry.text("poster"), entry.text("title"),
                            listOf(entry.text("year"), entry.text("rating")).filter(String::isNotEmpty).joinToString(" · "),
                            Modifier.width(posterWidth)) { open(entry.text("detail_url")) }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        HomeShelves(home, margin, posterWidth, open)
        val unwatched = home.rows("unwatched")
        if (unwatched.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            key("unwatched") {
                Heading("未观看", margin)
                LazyRow(contentPadding = PaddingValues(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    items(unwatched) { entry ->
                        PosterCard(entry.text("poster"), entry.text("title"),
                            listOf(entry.text("year"), entry.text("rating")).filter(String::isNotEmpty).joinToString(" · "),
                            Modifier.width(posterWidth)) { open(entry.text("detail_url")) }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeShelves(home: JSONObject, margin: Dp, posterWidth: Dp, open: (String) -> Unit) {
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
        rows.forEach { ShelfRow(it, margin, posterWidth, open) }
    }
}

@Composable
private fun Heading(title: String, margin: Dp, open: (() -> Unit)? = null) {
    val ink = MaterialTheme.colorScheme.onSurface
    Row(Modifier.fillMaxWidth().padding(horizontal = margin).padding(top = 7.dp, bottom = 2.dp)
        .heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = ink, style = MaterialTheme.typography.titleMedium)
        if (open != null) TextButton(open) { Text("查看全部", color = ink.copy(.75f), style = MaterialTheme.typography.labelMedium); Glyph("next", ink, Modifier.size(14.dp)) }
    }
}

@Composable
private fun WatchCard(entry: JSONObject, width: Dp, open: (String, ArtworkOrigin?) -> Unit, play: (String) -> Unit) {
    val progress = entry.optJSONObject("progress")
    val (measure, show) = rememberArtworkClick(entry, open)
    Column(Modifier.width(width).pressable(onClick = show)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).onGloballyPositioned(measure).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainer)) {
            if (entry.text("backdrop").isEmpty()) Landscape(Modifier.fillMaxSize())
            else Artwork(entry.text("backdrop"), Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.Center).size(MovieLayout.touch).clip(CircleShape)
                .semantics { contentDescription = "播放" + entry.text("title") }
                .clickable { play(entry.text("play_url")) }, Alignment.Center) {
                Box(Modifier.size(34.dp).background(Color.Black.copy(.52f), CircleShape)
                    .border(.8.dp, Color.White.copy(.32f), CircleShape), Alignment.Center) {
                    Glyph("play", Color.White, Modifier.size(16.dp).offset(x = 1.dp))
                }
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
        MediaCaption(entry.text("title"),
            listOf(entry.text("subtitle"), progress?.text("position_label").orEmpty()).filter(String::isNotBlank).joinToString(" · "))
    }
}

private val HeroDriftEasing = CubicBezierEasing(0f, 0f, 0.58f, 1f)

@Composable
private fun HeroBackdropLayer(
    items: List<JSONObject>,
    state: PagerState,
    width: Dp,
    height: Dp,
    wide: Boolean,
    extension: Dp,
    active: () -> Boolean
) {
    val count = items.size
    val background = MaterialTheme.colorScheme.background
    val light = background.luminance() > 0.5f
    val motion = motionEnabled()
    val isActive by rememberUpdatedState(active)
    // 翻过完整一页后再准备下一张，避免动画中途同时解码主图和延伸色。
    val center by remember(state) {
        derivedStateOf {
            val settled = state.settledPage
            settled + (state.currentPage - settled + state.currentPageOffsetFraction).toInt()
        }
    }
    Box(Modifier.fillMaxWidth().height(height)) {
        Box(Modifier.matchParentSize().background(Color.Black).clip(RectangleShape)) {
            for (page in maxOf(0, center - 1)..minOf(state.pageCount - 1, center + 1)) key(page) {
                // 每张幻灯片在各自的裁切视口内做居中缩放（1.09 -> 1.00，16s ease-out），
                // 避免相邻页放大后溢出盖住当前页右侧，且保持画面水平居中不左偏。
                val drift = remember { Animatable(0f) }
                LaunchedEffect(page, motion) {
                    if (!motion) {
                        drift.snapTo(1f)
                        return@LaunchedEffect
                    }
                    snapshotFlow { isActive() && state.settledPage == page }.collectLatest { run ->
                        if (!run || drift.value >= 1f) return@collectLatest
                        val remaining = ((1f - drift.value) * 16_000f).toInt().coerceAtLeast(1)
                        drift.animateTo(1f, tween(remaining, easing = HeroDriftEasing))
                    }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationX = (page - state.currentPage - state.currentPageOffsetFraction) * size.width
                            clip = true
                            shape = RectangleShape
                        }
                ) {
                    Artwork(
                        items[page % count].text("backdrop"),
                        Modifier.fillMaxSize().graphicsLayer {
                            val p = if (motion) drift.value else 1f
                            val scale = 1.09f - 0.09f * p
                            transformOrigin = TransformOrigin(0.50f, 0.38f)
                            scaleX = scale
                            scaleY = scale
                        },
                        align = if (wide) androidx.compose.ui.BiasAlignment(0f, -.5f) else Alignment.Center
                    )
                }
            }
        }
        val paths = remember(items) { items.map { it.text("backdrop") } }
        HeroAmbient(paths, width, height, extension, wide, state, center, cropTop = if (wide) .25f else .5f)
        // 标题遮罩在下缘前淡出，避免与延伸色形成横线。
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            if (wide) {
                val cx = w * .22f
                val cy = h * .60f
                val rx = maxOf(w * .46f, 440.dp.toPx())
                val ry = h * .39f
                drawContext.canvas.save()
                drawContext.canvas.translate(cx, cy)
                drawContext.canvas.scale(1f, ry / rx)
                drawCircle(
                    brush = Brush.radialGradient(
                        0f to Color.Black.copy(if (light) .48f else .56f),
                        .58f to Color.Black.copy(if (light) .24f else .30f),
                        1f to Color.Transparent,
                        center = Offset.Zero,
                        radius = rx
                    ),
                    radius = rx,
                    center = Offset.Zero
                )
                drawContext.canvas.restore()
            } else {
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(.04f),
                        .32f to Color.Transparent,
                        .68f to Color.Black.copy(if (light) .42f else .52f),
                        .86f to Color.Black.copy(if (light) .20f else .32f),
                        .98f to Color.Transparent,
                        1f to Color.Transparent
                    )
                )
            }
        }
    }
}

@Composable
private fun HeroForeground(
    items: List<JSONObject>,
    state: PagerState,
    interactions: MutableInteractionSource,
    height: Dp,
    wide: Boolean,
    open: (String, ArtworkOrigin?) -> Unit,
    play: (String) -> Unit
) {
    val count = items.size
    val scope = rememberCoroutineScope()
    val compact = height < 360.dp
    val light = MaterialTheme.colorScheme.background.luminance() > 0.5f
    Box(Modifier.fillMaxWidth().height(height)) {
        HorizontalPager(state, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
            val item = items[page % count]
            val title = item.text("title")
            val (measure, show) = rememberArtworkClick(item, open)
            Box(Modifier.fillMaxSize().onGloballyPositioned(measure).clickable(interactions, null, onClick = show)) {
                Column(Modifier.align(Alignment.BottomStart).padding(horizontal = LocalPageEdge.current)
                    .padding(bottom = if (items.size > 1) 42.dp else 28.dp)
                    .widthIn(max = 532.dp).fillMaxWidth(), horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally) {
                    if (item.text("logo").isNotBlank()) {
                        Artwork(item.text("logo"), Modifier.widthIn(max = if (wide) 288.dp else 340.dp).fillMaxWidth(if (wide) 1f else .72f).height((height * .17f).coerceAtMost(88.dp))
                            .semantics { contentDescription = title }, logo = true, align = if (wide) Alignment.CenterStart else Alignment.Center)
                    } else Text(title, color = Color.White, style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val facts = listOf(item.text("year"), item.text("type_label"), item.text("runtime").takeIf { !compact && height > 450.dp },
                        item.text("rating").takeIf { it.isNotEmpty() }?.let { "IMDb $it" },
                        item.text("douban_rating").takeIf { it.isNotEmpty() }?.let { "豆瓣 $it" })
                        .filterNotNull().filter(String::isNotBlank).joinToString(" · ")
                    Text(facts, Modifier.padding(top = 9.dp), color = Color.White,
                        style = (if (wide) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall).tabular,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (height > 392.dp && item.text("overview").isNotBlank()) Text(item.text("overview"),
                        Modifier.padding(top = 7.dp), color = Color.White.copy(.85f), style = MaterialTheme.typography.bodySmall,
                        maxLines = if (height > 500.dp) 3 else 2,
                        textAlign = TextAlign.Start, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val target = item.text("play_url")
                        if (target.isNotEmpty()) Button({ play(target) }, Modifier.heightIn(min = if (wide) 40.dp else 46.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) {
                            Glyph("play", Color.Black, Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            val label = if (item.text("play_label") == "继续播放") "继续观看" else "播放"
                            Text(label, style = if (wide) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        }
                        Button(show, Modifier.heightIn(min = if (wide) 40.dp else 46.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(.19f), contentColor = Color.White)) {
                            Text("详情", style = if (wide) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        if (count > 1 && wide) Row(Modifier.align(Alignment.BottomEnd).padding(end = LocalPageEdge.current, bottom = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (step in listOf(-1, 1)) {
                CircleAction(if (step < 0) "back" else "next", if (step < 0) "上一张" else "下一张", overImage = true) {
                    scope.launch {
                        val next = state.currentPage + step
                        state.animateScrollToPage(next.coerceIn(0, state.pageCount - 1), animationSpec = tween(420))
                    }
                }
            }
        }
        if (items.size > 1) Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 11.dp)
                .clip(CircleShape)
                .background(if (light) Color.Black.copy(.18f) else Color.Transparent)
                .padding(horizontal = if (light) 9.dp else 0.dp, vertical = if (light) 4.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            repeat(items.size) { index ->
                val selected = index == state.currentPage % count
                val dotWidth by animateDpAsState(if (selected) 18.dp else 6.dp, tween(170), label = "hero-dot")
                Box(Modifier.size(dotWidth, 6.dp).clip(CircleShape)
                    .background(Color.White.copy(if (selected) 1f else .56f)))
            }
        }
    }
}
