package io.moviedb.standalone

import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val PERIOD_OPTIONS = listOf("day" to "每日", "week" to "每周")

@Composable
internal fun HomeTvChartsSection(
    trending: JSONObject,
    width: Dp,
    margin: Dp,
    posterWidth: Dp,
    open: (String) -> Unit,
    onPreview: (JSONObject) -> Unit
) {
    val service = LocalRecService.current
    val initialPeriod = remember(trending) { trending.text("active_period").ifBlank { "day" } }
    var period by rememberSaveable(initialPeriod) { mutableStateOf(initialPeriod) }
    val seedCharts = remember(trending) {
        val obj = trending.optJSONObject("charts")
        val map = mutableMapOf<String, JSONObject>()
        if (obj != null) {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                obj.optJSONObject(k)?.let { map[k] = it }
            }
        }
        map
    }
    val liveCharts = remember(trending) { mutableStateMapOf<String, JSONObject>() }
    val key = "global_$period"
    val active = liveCharts[key] ?: seedCharts[key] ?: trending.optJSONObject("active")

    LaunchedEffect(period, service, trending) {
        val current = liveCharts[key] ?: seedCharts[key]
        val itemsEmpty = current == null || current.rows("items").isEmpty()
        if (itemsEmpty && service != null) {
            try {
                val res = service.request("/api/tv/charts?period=$period")
                res.optJSONObject("chart")?.let { liveCharts[key] = it }
            } catch (_: Exception) {
                // Keep snapshot fallback when offline.
            }
        }
    }

    val top3 = remember(active) { active?.rows("top3").orEmpty() }
    val rail = remember(active) { active?.rows("rail").orEmpty() }
    val updatedLabel = active?.text("updated_label").orEmpty()
    val inLibCount = active?.optInt("in_library_count", 0) ?: 0
    val stale = active?.optBoolean("stale", false) ?: false
    val metaText = buildList {
        if (inLibCount > 0) add("库内有 $inLibCount 部")
        if (updatedLabel.isNotBlank()) add(if (stale) "$updatedLabel · 离线缓存" else updatedLabel)
    }.joinToString(" · ")
    val wide = width >= MovieLayout.wide
    val ink = MaterialTheme.colorScheme.onSurface
    val allUrl = "/tv/charts?period=$period"

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (wide) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = margin)
                    .padding(top = 7.dp)
                    .heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("剧集热度", color = ink, style = MaterialTheme.typography.titleMedium)
                if (metaText.isNotBlank()) {
                    Text(
                        metaText,
                        Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall.tabular,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                SegmentedTabs(PERIOD_OPTIONS, period, { period = it })
                TextButton({ open(allUrl) }) {
                    Text("查看全部", color = ink.copy(.75f), style = MaterialTheme.typography.labelMedium)
                    Glyph("next", ink, Modifier.size(14.dp))
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = margin)
                        .padding(top = 7.dp)
                        .heightIn(min = 44.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("剧集热度", Modifier.weight(1f), color = ink, style = MaterialTheme.typography.titleMedium)
                    TextButton({ open(allUrl) }) {
                        Text("查看全部", color = ink.copy(.75f), style = MaterialTheme.typography.labelMedium)
                        Glyph("next", ink, Modifier.size(14.dp))
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = margin),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SegmentedTabs(PERIOD_OPTIONS, period, { period = it })
                    if (metaText.isNotBlank()) {
                        Text(
                            metaText,
                            Modifier.padding(start = 4.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall.tabular,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        if (top3.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(horizontal = margin, vertical = 12.dp)) {
                Text(
                    "暂时未能获取到当前维度的热度榜单。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            return
        }

        if (wide) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = margin),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                top3.forEachIndexed { idx, item ->
                    Box(Modifier.weight(1f)) {
                        RankedTvCard(item, idx + 1) { openTvItem(item, open, onPreview) }
                    }
                }
            }
        } else {
            val featureWidth = ((width - margin * 2) * .86f).coerceIn(248.dp, 360.dp)
            key(key) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = margin),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(top3.size, key = { idx -> "${key}_top_$idx" }) { idx ->
                        val item = top3[idx]
                        Box(Modifier.width(featureWidth)) {
                            RankedTvCard(item, idx + 1) { openTvItem(item, open, onPreview) }
                        }
                    }
                }
            }
        }

        if (rail.isNotEmpty()) {
            key("${key}_rail") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = margin),
                    horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)
                ) {
                    items(rail) { item ->
                        TvChartPosterCard(
                            item = item,
                            modifier = Modifier.width(posterWidth),
                            showRank = true,
                            onClick = { openTvItem(item, open, onPreview) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChartFilter(options: List<JSONObject>, label: String, value: String, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        val current = options.find { it.text("key") == value }?.text("label")
        MovieFilter(current != null, current ?: label, dropdown = true) { expanded = true }
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem({ Text(label) }, onClick = { expanded = false; select("") })
            options.forEach { option ->
                DropdownMenuItem({ Text(option.text("label")) }, onClick = {
                    expanded = false
                    select(option.text("key"))
                })
            }
        }
    }
}

@Composable
internal fun TvChartsPage(
    initialPage: JSONObject,
    open: (String) -> Unit,
    back: (() -> Unit)?,
    toast: (String) -> Unit,
    showHeader: Boolean = true
) {
    var page by remember(initialPage) { mutableStateOf(initialPage) }
    val period = page.text("period").ifBlank { "day" }
    val chart = remember(page) { page.optJSONObject("chart") ?: JSONObject() }
    val genre = chart.text("genre").removeSuffix(".0").takeUnless { it == "0" }.orEmpty()
    val country = chart.text("country")
    val tabs = remember(page) { page.rows("period_tabs") }
    val top3 = remember(chart) { chart.rows("top3") }
    var rail by remember(chart) { mutableStateOf(chart.rows("rail")) }
    var nextUrl by remember(page) { mutableStateOf(page.text("next_url")) }
    var pending by remember(initialPage) { mutableStateOf("") }
    var request by remember(initialPage) { mutableStateOf<Job?>(null) }
    var appendFailed by remember(chart) { mutableStateOf(false) }
    val loading = pending.isNotEmpty()
    val activePeriod = tabs.find { it.text("href") == pending }?.text("key") ?: period
    var preview by remember { mutableStateOf<JSONObject?>(null) }
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()

    fun load(url: String, append: Boolean = false) {
        if (url.isBlank() || url == pending) return
        request?.cancel()
        if (append) appendFailed = false
        pending = url
        request = scope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    JSONObject(nativeCall("browse", url).toString())
                }
                val result = loaded.getJSONObject("chart")
                if (append) {
                    if (result.optBoolean("unavailable")) {
                        appendFailed = true
                        toast("加载失败，请重试")
                        return@launch
                    }
                    val seen = (top3 + rail).mapTo(mutableSetOf()) { it.text("tmdb_id") }
                    rail = rail + result.rows("rail").filter { seen.add(it.text("tmdb_id")) }
                    nextUrl = loaded.text("next_url")
                } else {
                    page = loaded
                    grid.scrollToItem(0)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (append) appendFailed = true else toast("切换榜单失败")
            } finally {
                if (request == coroutineContext[Job]) pending = ""
            }
        }
    }

    val total = top3.size + rail.size
    val inLib = remember(top3, rail) { (top3 + rail).count { it.optBoolean("in_library") } }
    val updated = chart.text("updated_label")
    val stale = chart.optBoolean("stale", false)
    val edge = LocalPageEdge.current

    Column(Modifier.fillMaxSize()) {
        if (showHeader) PageHeader(page.text("title").ifBlank { "剧集热度" }, back = back)
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val wide = maxWidth >= 740.dp && LocalDensity.current.fontScale <= 1.3f
            val columns = if (wide) 6 else if (maxWidth >= 480.dp) 3 else 2
            val gap = if (maxWidth >= 992.dp) 20.dp else 14.dp
            val active = LocalPageActive.current
            val nearEnd by remember(grid, columns) {
                derivedStateOf {
                    val layout = grid.layoutInfo
                    grid.isScrollInProgress && (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >=
                        layout.totalItemsCount - 1 - columns * 2
                }
            }
            LaunchedEffect(nearEnd, nextUrl, active) {
                if (nearEnd && active && !loading && !appendFailed && nextUrl.isNotBlank()) load(nextUrl, append = true)
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = grid,
                modifier = Modifier.widthIn(max = 1320.dp).fillMaxSize(),
                contentPadding = PaddingValues(edge, 4.dp, edge, LocalListBottom.current + 20.dp),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(gap)
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(Modifier.heightIn(min = 48.dp).horizontalScroll(rememberScrollState()),
                                contentAlignment = Alignment.CenterStart) {
                                SegmentedTabs(tabs.map { it.text("key") to it.text("label") }, activePeriod, { key ->
                                    load(tabs.first { it.text("key") == key }.text("href"))
                                })
                            }
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ChartFilter(page.rows("genres"), "全部类型", genre) {
                                    load("/tv/charts?period=$period&genre=$it&country=$country")
                                }
                                ChartFilter(page.rows("countries"), "全部地区", country) {
                                    load("/tv/charts?period=$period&genre=$genre&country=$it")
                                }
                                if (loading) CircularProgressIndicator(Modifier.size(18.dp))
                            }
                        }
                        val meta = buildList {
                            val chartTotal = chart.optInt("total", total)
                            add(if (page.optBoolean("discover")) "已加载 $total 部剧集" else "共 $chartTotal 部剧集")
                            val owned = if (page.optBoolean("discover")) inLib else chart.optInt("in_library_count", inLib)
                            if (owned > 0) add("库内已有 $owned 部")
                            if (page.text("hint").isNotBlank()) add(page.text("hint"))
                            if (updated.isNotBlank()) add(if (stale) "$updated（离线缓存）" else updated)
                        }.joinToString(" · ")
                        Text(
                            meta,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall.tabular
                        )
                    }
                }
                if (total == 0) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        if (chart.optBoolean("unavailable")) {
                            TextButton({ load(page.text("all_url")) }, enabled = !loading) {
                                Text("暂时无法获取榜单，点击重试")
                            }
                        } else {
                            Text("当前榜单中没有符合条件的剧集。", Modifier.padding(vertical = 24.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    itemsIndexed(top3, span = { _, _ -> GridItemSpan(if (wide) 2 else maxLineSpan) }) { idx, item ->
                        RankedTvCard(item, item.optInt("rank", idx + 1), page.optBoolean("filtered_trend")) {
                            openTvItem(item, open) { preview = it }
                        }
                    }
                    items(rail, key = { it.text("tmdb_id") }, contentType = { "poster" }) { item ->
                        TvChartPosterCard(
                            item = item,
                            modifier = Modifier.padding(top = if (wide) 10.dp else 0.dp),
                            showRank = true,
                            onClick = { openTvItem(item, open) { preview = it } }
                        )
                    }
                    if (nextUrl.isNotBlank() && pending == nextUrl) {
                        items(columns + (columns - rail.size % columns) % columns, contentType = { "placeholder" }) {
                            val tone = MaterialTheme.colorScheme.surfaceContainer
                            Column(Modifier.padding(top = if (wide) 10.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(tone, MaterialTheme.shapes.small))
                                Box(Modifier.fillMaxWidth(.8f).height(14.dp).background(tone, MaterialTheme.shapes.small))
                                Box(Modifier.fillMaxWidth(.5f).height(12.dp).background(tone, MaterialTheme.shapes.small))
                            }
                        }
                    } else if (nextUrl.isNotBlank()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                OutlinedButton({ load(nextUrl, append = true) }, enabled = !loading) {
                                    Text(if (appendFailed) "加载失败，点击重试" else "加载更多", color = MaterialTheme.colorScheme.onSurface)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    preview?.let { payload ->
        TvPreviewDialog(payload, open, toast) { preview = null }
    }
}

@Composable
internal fun RankedTvCard(item: JSONObject, rank: Int, compactRank: Boolean = false, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface.copy(.42f)
    val outline = remember(ink) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink.toArgb()
            style = Paint.Style.STROKE
            textAlign = Paint.Align.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
    }
    val title = item.text("title")
    val logoUrl = item.text("logo_url")
    val inLibrary = item.optBoolean("in_library")
    var logoReady by remember(logoUrl) { mutableStateOf(false) }

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "第${rank}名，$title" }
            .pressable(onClick = onClick)
    ) {
        val cardWidth = maxWidth
        val offset = if (compactRank) 0.dp else (cardWidth * .15f).coerceAtMost(56.dp)
        Box(
            Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (compactRank) return@drawBehind
                    outline.textSize = offset.toPx() * 3.1f
                    outline.strokeWidth = 1.6.dp.toPx()
                    drawIntoCanvas {
                        it.nativeCanvas.drawText(
                            rank.toString(),
                            offset.toPx(),
                            (size.height - outline.ascent() - outline.descent()) / 2f,
                            outline
                        )
                    }
                }
                .padding(start = offset)
                .aspectRatio(16f / 9f)
                .clip(MaterialTheme.shapes.small)
                .border(.7.dp, MaterialTheme.colorScheme.onSurface.copy(.12f), MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceContainer)
        ) {
            TvBackdropBox(
                backdropUrl = item.text("backdrop_url"),
                posterUrl = item.text("poster_url"),
                isPortraitBackdrop = item.optBoolean("is_portrait_backdrop"),
                modifier = Modifier.fillMaxSize()
            )
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(listOf(Color.Black.copy(.06f), Color.Black.copy(.84f)))
                )
            )
            if (compactRank) {
                Text("#$rank", Modifier.padding(8.dp).clip(MaterialTheme.shapes.extraSmall)
                    .background(Color.Black.copy(.72f)).padding(horizontal = 7.dp, vertical = 3.dp),
                    color = Color.White, style = MaterialTheme.typography.labelMedium.tabular)
            }
            if (inLibrary) {
                InLibraryBadge(Modifier.align(Alignment.TopEnd).padding(8.dp))
            }
            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(if (cardWidth < 300.dp) 10.dp else 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.BottomStart) {
                    if (!logoReady) {
                        Text(
                            title,
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (logoUrl.isNotBlank()) {
                        TvMediaImage(
                            url = logoUrl,
                            modifier = Modifier.fillMaxWidth().height((cardWidth * .16f).coerceIn(32.dp, 58.dp)),
                            alignment = Alignment.BottomStart,
                            logo = true,
                            lifted = item.optBoolean("logo_lifted"),
                            onLoaded = { ok -> logoReady = ok }
                        )
                    }
                }
                TvScoreLine(item, featured = true)
            }
        }
    }
}

@Composable
internal fun TvChartPosterCard(
    item: JSONObject,
    modifier: Modifier = Modifier,
    showRank: Boolean = true,
    onClick: () -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val rank = item.optInt("rank", 0)
    val inLibrary = item.optBoolean("in_library")

    Column(modifier.pressable(onClick = onClick)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(MaterialTheme.shapes.small)
                .border(.7.dp, ink.copy(.12f), MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center
        ) {
            Glyph("tv", ink.copy(.32f))
            TvMediaImage(item.text("poster_url"), Modifier.fillMaxSize())
            if (showRank && rank > 0) {
                Text(
                    "#$rank",
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(.68f))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    color = Color.White,
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelSmall.tabular
                )
            }
            if (inLibrary) {
                InLibraryBadge(Modifier.align(Alignment.TopEnd).padding(6.dp))
            }
        }
        Text(
            item.text("title"),
            Modifier.padding(top = 7.dp),
            style = MaterialTheme.typography.titleSmall,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        TvScoreLine(item, featured = false)
    }
}

@Composable
private fun TvScoreLine(item: JSONObject, featured: Boolean) {
    val gold = if (featured || MaterialTheme.colorScheme.background.luminance() < .5f) {
        Color(0xFFFFC107)
    } else {
        Color(0xFF906400)
    }
    val year = item.text("year")
    val rating = if (item.isNull("rating")) "" else {
        val raw = item.optDouble("rating", Double.NaN)
        if (raw.isNaN()) "" else String.format(java.util.Locale.US, "%.1f", raw)
    }
    val text = buildAnnotatedString {
        if (year.isNotBlank()) append(year)
        if (rating.isNotBlank()) {
            if (year.isNotBlank()) append("  ")
            withStyle(SpanStyle(color = gold)) { append("★ $rating") }
        }
    }
    if (text.isNotEmpty()) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall.tabular,
            color = if (featured) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
