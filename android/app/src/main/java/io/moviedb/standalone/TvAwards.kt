package io.moviedb.standalone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private fun emblemFraction(shape: String): Pair<Float, Float> = when (shape) {
    "tall" -> 0.72f to 1.0f
    "mask" -> 0.88f to 0.90f
    "round" -> 0.86f to 0.86f
    "wordmark" -> 1.0f to 0.62f
    else -> 0.84f to 0.92f
}

@Composable
internal fun SizedAwardEmblem(
    logoUrl: String,
    logoShape: String,
    tint: Color,
    boxWidth: Dp,
    boxHeight: Dp,
    contentDescription: String? = null
) {
    val (wf, hf) = emblemFraction(logoShape)
    Box(Modifier.size(boxWidth, boxHeight), contentAlignment = Alignment.Center) {
        AwardEmblem(
            logoUrl = logoUrl,
            tint = tint,
            modifier = Modifier.size(boxWidth * wf, boxHeight * hf),
            contentDescription = contentDescription
        )
    }
}

@Composable
internal fun HomeAwardsWall(
    awardsWall: JSONObject,
    width: Dp,
    margin: Dp,
    posterWidth: Dp,
    open: (String) -> Unit,
    onPreview: (JSONObject) -> Unit,
    onPerson: (JSONObject) -> Unit = onPreview
) {
    val rows = remember(awardsWall) { awardsWall.rows("rows") }
    if (rows.isEmpty()) return
    val ink = MaterialTheme.colorScheme.onSurface
    val horizontalRow = width >= 840.dp

    Column(verticalArrangement = Arrangement.spacedBy(if (horizontalRow) 28.dp else 24.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = margin)
                .padding(top = 7.dp)
                .heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("权威获奖剧集", color = ink, style = MaterialTheme.typography.titleMedium)
        }

        rows.forEach { award ->
            key(award.text("id")) {
                if (horizontalRow) {
                    TabletAwardRow(award, margin, posterWidth, open, onPreview, onPerson)
                } else {
                    CompactAwardRow(award, margin, posterWidth, open, onPreview, onPerson)
                }
            }
        }
    }
}

@Composable
private fun TabletAwardRow(
    award: JSONObject,
    margin: Dp,
    posterWidth: Dp,
    open: (String) -> Unit,
    onPreview: (JSONObject) -> Unit,
    onPerson: (JSONObject) -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val shows = remember(award) { award.rows("shows") }
    val people = remember(award) { award.rows("people") }
    val posterHeight = posterWidth * 1.5f

    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = margin),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Row(
            Modifier
                .width(336.dp)
                .heightIn(min = posterHeight)
                .clip(MaterialTheme.shapes.small)
                .clickable { open(award.text("href")) }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SizedAwardEmblem(
                logoUrl = award.text("logo_url"),
                logoShape = award.text("logo_shape"),
                tint = ink,
                boxWidth = 88.dp,
                boxHeight = 76.dp,
                contentDescription = award.text("name")
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    award.text("name"),
                    style = MaterialTheme.typography.titleMedium,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    award.text("english_name"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val intro = award.text("introduction")
                if (intro.isNotBlank()) {
                    Text(
                        intro,
                        Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        LazyRow(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(end = margin),
            horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap),
            verticalAlignment = Alignment.Top
        ) {
            if (shows.isNotEmpty()) {
                item("shows") {
                    AwardShowStack(shows, posterWidth, open, onPreview)
                }
            }
            items(people, key = { it.text("portrait_url") + it.text("original_name") }) { person ->
                AwardPersonCard(person, posterWidth) { onPerson(person) }
            }
        }
    }
}

@Composable
private fun CompactAwardRow(
    award: JSONObject,
    margin: Dp,
    posterWidth: Dp,
    open: (String) -> Unit,
    onPreview: (JSONObject) -> Unit,
    onPerson: (JSONObject) -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val shows = remember(award) { award.rows("shows") }
    val people = remember(award) { award.rows("people") }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = margin)
                .clip(MaterialTheme.shapes.small)
                .clickable { open(award.text("href")) }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SizedAwardEmblem(
                logoUrl = award.text("logo_url"),
                logoShape = award.text("logo_shape"),
                tint = ink,
                boxWidth = 52.dp,
                boxHeight = 52.dp,
                contentDescription = award.text("name")
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        award.text("name"),
                        style = MaterialTheme.typography.titleMedium,
                        color = ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        award.text("english_name"),
                        Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val intro = award.text("introduction")
                if (intro.isNotBlank()) {
                    Text(
                        intro,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Glyph("next", ink.copy(.48f), Modifier.size(16.dp))
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = margin),
            horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap),
            verticalAlignment = Alignment.Top
        ) {
            if (shows.isNotEmpty()) {
                item("shows") {
                    AwardShowStack(shows, posterWidth, open, onPreview)
                }
            }
            items(people, key = { it.text("portrait_url") + it.text("original_name") }) { person ->
                AwardPersonCard(person, posterWidth) { onPerson(person) }
            }
        }
    }
}

@Composable
private fun AwardShowStack(
    shows: List<JSONObject>,
    posterWidth: Dp,
    open: (String) -> Unit,
    onPreview: (JSONObject) -> Unit
) {
    val posterHeight = posterWidth * 1.5f
    val step = posterWidth * .50f
    val count = shows.size.coerceAtMost(3)
    val totalWidth = posterWidth + step * (count - 1).coerceAtLeast(0)
    val ink = MaterialTheme.colorScheme.onSurface
    val shape = MaterialTheme.shapes.small

    Box(Modifier.size(totalWidth, posterHeight)) {
        // 最左第一张置顶，后两张依次错开并轻微退后形成合集层次。
        for (i in (count - 1) downTo 0) {
            val item = shows[i]
            val scale = when (i) {
                0 -> 1.0f
                1 -> 0.96f
                else -> 0.92f
            }
            val itemHeight = posterHeight * scale
            val itemWidth = posterWidth * scale
            val offsetX = step * i
            val offsetY = (posterHeight - itemHeight) / 2f
            Box(
                Modifier
                    .offset(x = offsetX, y = offsetY)
                    .zIndex((count - i).toFloat())
                    .size(itemWidth, itemHeight)
                    .shadow(if (i == 0) 6.dp else 3.dp, shape)
                    .clip(shape)
                    .border(.7.dp, ink.copy(.14f), shape)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .semantics { contentDescription = item.text("cover_label").ifBlank { item.text("title") } }
                    .pressable { openTvItem(item, open, onPreview) },
                contentAlignment = Alignment.Center
            ) {
                Glyph("tv", ink.copy(.32f))
                TvMediaImage(item.text("poster_url"), Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun AwardPersonCard(
    person: JSONObject,
    posterWidth: Dp,
    onClick: () -> Unit
) {
    val posterHeight = posterWidth * 1.5f
    val ink = MaterialTheme.colorScheme.onSurface
    val shape = MaterialTheme.shapes.small
    val originalName = person.text("original_name").ifBlank { person.text("winner_name") }
    val secondaryName = person.text("secondary_name")
    val portraitUrl = person.text("portrait_url")

    // 总高度严格对齐左侧 2:3 作品海报，肖像较正方形纵向延长约 15%，下方紧排单行双语姓名。
    Column(
        Modifier
            .size(posterWidth, posterHeight)
            .semantics { contentDescription = person.text("cover_label").ifBlank { originalName } }
            .pressable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(shape)
                .border(.7.dp, ink.copy(.14f), shape)
                .background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center
        ) {
            Text(
                person.text("winner_initials").ifBlank { originalName.take(1) },
                color = ink.copy(.42f),
                style = MaterialTheme.typography.titleMedium
            )
            TvMediaImage(
                url = portraitUrl,
                modifier = Modifier.fillMaxSize(),
                alignment = BiasAlignment(0f, -0.35f)
            )
        }
        Spacer(Modifier.height(4.dp))
        Column(
            Modifier.fillMaxWidth().height(31.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            AutoShrinkSingleLineText(
                text = originalName,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 11.5.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = ink,
                modifier = Modifier.fillMaxWidth(),
                minFontSize = 8.5.sp
            )
            if (secondaryName.isNotBlank()) {
                AutoShrinkSingleLineText(
                    text = secondaryName,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 10.sp,
                        lineHeight = 13.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                    minFontSize = 8.sp
                )
            }
        }
    }
}

@Composable
internal fun TvAwardsPage(
    initialPage: JSONObject,
    open: (String) -> Unit,
    back: (() -> Unit)?,
    toast: (String) -> Unit,
    showBack: Boolean = true
) {
    var page by remember(initialPage) { mutableStateOf(initialPage) }
    var loading by remember { mutableStateOf(false) }
    var previewShow by remember { mutableStateOf<JSONObject?>(null) }
    var previewPerson by remember { mutableStateOf<JSONObject?>(null) }
    val scroll = rememberLazyGridState()
    val scope = rememberCoroutineScope()

    fun navigateInHall(href: String) {
        if (href.isBlank() || loading) return
        loading = true
        scope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    JSONObject(nativeCall("browse", href).toString())
                }
                page = loaded
                scroll.scrollToItem(0)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                toast("切换奖项失败")
            } finally {
                loading = false
            }
        }
    }

    val awardTabs = remember(page) { page.rows("award_tabs") }
    val editionTabs = remember(page) { page.rows("edition_tabs") }
    val award = remember(page) { page.optJSONObject("award") }
    val flagship = remember(page) { page.rows("flagship") }
    val chapters = remember(page) { page.rows("chapters") }
    val ink = MaterialTheme.colorScheme.onSurface
    val edge = LocalPageEdge.current
    val inset = MovieLayout.touchInset
    val slot = LocalIslandSlot.current

    Column(Modifier.fillMaxSize()) {
        // 顶栏：5 大奖项标签（仅用字重与颜色区分选中，不画任何横线）
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = if (showBack) MovieLayout.headerInset else 2.dp)
                .heightIn(min = if (showBack) MovieLayout.headerHeight else 40.dp)
                .padding(start = if (showBack && back != null) edge - inset else edge, end = edge),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showBack && back != null) {
                CircleAction("back", "返回", onClick = back)
                Spacer(Modifier.width(MovieLayout.gap - inset))
                if (slot == IslandSlot.AfterBack) Spacer(Modifier.width(MovieLayout.islandSlot))
            }
            Row(
                Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                awardTabs.forEach { tab ->
                    val active = tab.optBoolean("active")
                    Text(
                        tab.text("label"),
                        Modifier
                            .clip(MaterialTheme.shapes.extraSmall)
                            .clickable { if (!active) navigateInHall(tab.text("href")) }
                            .padding(vertical = 8.dp, horizontal = 2.dp),
                        color = if (active) ink else ink.copy(.48f),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 15.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                        ),
                        maxLines = 1
                    )
                }
            }
            if (loading) {
                Text("更新中…", style = MaterialTheme.typography.bodySmall, color = ink.copy(.6f))
            }
        }

        if (award == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂未找到权威获奖剧集档案。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                val wide = maxWidth >= 700.dp
                val portraitCols = when {
                    maxWidth >= 960.dp -> 6
                    maxWidth >= 640.dp -> 4
                    maxWidth >= 340.dp -> 3
                    else -> 2
                }
                val gap = if (maxWidth >= 900.dp) 18.dp else 12.dp

                LazyVerticalGrid(
                    columns = GridCells.Fixed(portraitCols),
                    state = scroll,
                    modifier = Modifier.widthIn(max = 1320.dp).fillMaxSize(),
                    contentPadding = PaddingValues(edge, 8.dp, edge, LocalListBottom.current + 28.dp),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    item(key = "award", span = { GridItemSpan(maxLineSpan) }, contentType = "award") {
                        // 奖项头图：主题色大徽标 + 中英文名 + 届次切换（无横线）
                        if (wide) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(18.dp)
                            ) {
                                SizedAwardEmblem(
                                    logoUrl = award.text("logo_url"),
                                    logoShape = award.text("logo_shape"),
                                    tint = ink,
                                    boxWidth = 72.dp,
                                    boxHeight = 68.dp,
                                    contentDescription = award.text("name")
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(award.text("name"), style = MaterialTheme.typography.headlineSmall, color = ink)
                                    Text(
                                        award.text("english_name"),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                EditionRow(editionTabs, ink, ::navigateInHall)
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    SizedAwardEmblem(
                                        logoUrl = award.text("logo_url"),
                                        logoShape = award.text("logo_shape"),
                                        tint = ink,
                                        boxWidth = 56.dp,
                                        boxHeight = 56.dp,
                                        contentDescription = award.text("name")
                                    )
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(award.text("name"), style = MaterialTheme.typography.titleLarge, color = ink)
                                        Text(
                                            award.text("english_name"),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                EditionRow(editionTabs, ink, ::navigateInHall)
                            }
                        }
                    }
                    if (flagship.isNotEmpty()) {
                        item(key = "flagship", span = { GridItemSpan(maxLineSpan) }, contentType = "flagship") {
                            Box(Modifier.padding(top = 28.dp)) {
                                if (wide) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(gap)
                                    ) {
                                        flagship.forEach { item ->
                                            Box(Modifier.weight(1f)) {
                                                FlagshipStillCard(item) { openTvItem(item, open) { previewShow = it } }
                                            }
                                        }
                                    }
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                        flagship.forEach { item ->
                                            FlagshipStillCard(item) { openTvItem(item, open) { previewShow = it } }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    chapters.forEachIndexed { section, chapter ->
                        val entries = chapter.rows("entries")
                        if (entries.isEmpty()) return@forEachIndexed
                        item(key = "section-$section", span = { GridItemSpan(maxLineSpan) }, contentType = "title") {
                            Text(chapter.text("title"), Modifier.padding(top = 28.dp, bottom = 14.dp),
                                style = MaterialTheme.typography.titleMedium, color = ink)
                        }
                        itemsIndexed(entries, key = { index, person ->
                            "portrait-$section-$index-${person.text("winner_name")}"
                        }, contentType = { _, _ -> "portrait" }) { index, person ->
                            Box(Modifier.padding(top = if (index >= portraitCols) gap + 4.dp else 0.dp)) {
                                AwardWinnerPortraitCard(person) { previewPerson = personPreviewSeed(person) }
                            }
                        }
                    }
                }
            }
        }
    }

    if (previewPerson != null || previewShow != null) {
        DiscoverPreviewDialog(
            personSeed = previewPerson,
            initialShow = previewShow,
            open = open,
            toast = toast
        ) {
            previewPerson = null
            previewShow = null
        }
    }
}

@Composable
private fun EditionRow(
    editionTabs: List<JSONObject>,
    ink: Color,
    onSelect: (String) -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
        editionTabs.forEach { tab ->
            val active = tab.optBoolean("active")
            Text(
                tab.text("label"),
                Modifier
                    .clip(MaterialTheme.shapes.extraSmall)
                    .clickable { if (!active) onSelect(tab.text("href")) }
                    .padding(vertical = 4.dp, horizontal = 2.dp),
                color = if (active) ink else ink.copy(.46f),
                style = MaterialTheme.typography.titleSmall.tabular.copy(
                    fontSize = 15.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                )
            )
        }
    }
}

@Composable
private fun FlagshipStillCard(item: JSONObject, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val logoUrl = item.text("logo_url")
    val inLibrary = item.optBoolean("in_library")
    val shape = MaterialTheme.shapes.small

    Column(
        Modifier.fillMaxWidth().pressable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(shape)
                .border(.7.dp, ink.copy(.12f), shape)
                .background(MaterialTheme.colorScheme.surfaceContainer)
        ) {
            TvBackdropBox(
                backdropUrl = item.text("backdrop_url"),
                posterUrl = item.text("poster_url"),
                isPortraitBackdrop = item.optBoolean("is_portrait_backdrop"),
                modifier = Modifier.fillMaxSize()
            )
            if (logoUrl.isNotBlank()) {
                var logoReady by remember(logoUrl) { mutableStateOf(false) }
                if (logoReady) Box(
                    Modifier.matchParentSize().background(
                        Brush.verticalGradient(0f to Color.Transparent, .55f to Color.Transparent, 1f to Color.Black.copy(.72f))
                    )
                )
                TvMediaImage(
                    url = logoUrl,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(12.dp)
                        .fillMaxWidth(.65f)
                        .height(44.dp),
                    alignment = Alignment.BottomStart,
                    logo = true,
                    lifted = item.optBoolean("logo_lifted"),
                    onLoaded = { logoReady = it }
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (inLibrary) InLibraryDot()
                Text(
                    item.text("title"),
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                item.text("category"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AwardWinnerPortraitCard(item: JSONObject, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val shape = MaterialTheme.shapes.small
    val portraitUrl = item.text("portrait_url")
    val showTitle = item.text("title")
    val winnerName = item.text("winner_name")
    val inLibrary = item.optBoolean("in_library")

    Column(
        Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "查看人物《$winnerName》" }
            .pressable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(shape)
                .border(.7.dp, ink.copy(.12f), shape)
                .background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center
        ) {
            Text(
                item.text("winner_initials").ifBlank { winnerName.take(1) },
                color = ink.copy(.42f),
                style = MaterialTheme.typography.titleLarge
            )
            TvMediaImage(
                url = portraitUrl,
                modifier = Modifier.fillMaxSize(),
                alignment = BiasAlignment(0f, -0.35f)
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                winnerName,
                style = MaterialTheme.typography.titleSmall,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    showTitle,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (inLibrary) {
                    Glyph("library", ink.copy(.72f), Modifier.size(14.dp))
                    Text(
                        "已入库",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
            Text(
                item.text("category"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
