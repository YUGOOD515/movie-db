package io.moviedb.standalone

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONObject

internal fun personPreviewSeed(item: JSONObject): JSONObject {
    item.optJSONObject("person")?.let { return it }
    return JSONObject()
        .put("id", item.opt("person_tmdb_id") ?: JSONObject.NULL)
        .put("name", item.text("winner_name").ifBlank { item.text("name") })
        .put("english_name", item.text("winner_english_name").ifBlank { item.text("english_name") })
        .put("portrait_url", item.text("portrait_url"))
        .put("preview_url", item.optJSONObject("person")?.text("preview_url").orEmpty())
}

internal fun creditPreviewSeed(credit: JSONObject): JSONObject {
    val poster = credit.text("poster_url")
    val movie = credit.text("media_type") == "movie"
    return JSONObject()
        .put("title", credit.text("title"))
        .put("poster_url", poster)
        .put("backdrop_url", "")
        .put("year", credit.text("year"))
        .put("media_type", if (movie) "movie" else "tv")
        .put("enrich_url", credit.text("preview_url"))
        .put("is_portrait_backdrop", poster.isNotBlank())
}

@Composable
internal fun TvPreviewDialog(
    initialPreview: JSONObject,
    open: (String) -> Unit,
    toast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    DiscoverPreviewDialog(
        personSeed = null,
        initialShow = initialPreview,
        open = open,
        toast = toast,
        onDismiss = onDismiss
    )
}

@Composable
internal fun DiscoverPreviewDialog(
    personSeed: JSONObject?,
    initialShow: JSONObject?,
    open: (String) -> Unit,
    toast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val service = LocalRecService.current
    var person by remember(personSeed) { mutableStateOf(personSeed) }
    var show by remember(personSeed, initialShow) { mutableStateOf(initialShow) }
    var loadingPerson by remember(personSeed) { mutableStateOf(personSeed != null) }
    var loadingShow by remember { mutableStateOf(false) }
    val personScroll = rememberScrollState()
    val creditsScroll = rememberScrollState()
    val showScroll = rememberScrollState()
    var personSeq by remember { mutableIntStateOf(0) }
    var showSeq by remember { mutableIntStateOf(0) }

    fun goBackToPerson() {
        showSeq += 1
        show = null
        loadingShow = false
    }

    fun openShow(payload: JSONObject) {
        showSeq += 1
        show = payload
        loadingShow = payload.text("enrich_url").isNotBlank()
    }

    LaunchedEffect(showSeq, show) {
        if (show != null) showScroll.scrollTo(0)
    }

    LaunchedEffect(personSeed, service) {
        val seed = personSeed ?: return@LaunchedEffect
        val url = seed.text("preview_url").ifBlank {
            seed.optInt("id", 0).takeIf { it > 0 }?.let { "/recommendations/person?id=$it" }.orEmpty()
        }
        if (url.isBlank() || service == null) {
            loadingPerson = false
            return@LaunchedEffect
        }
        val seq = ++personSeq
        try {
            val body = service.request(url)
            if (seq != personSeq) return@LaunchedEffect
            body.optJSONObject("person")?.let { person = mergePreview(seed, it) }
        } catch (_: Exception) {
            // Keep the card name, portrait and any archive awards already on screen.
        } finally {
            if (seq == personSeq) loadingPerson = false
        }
    }

    Dialog(
        onDismissRequest = {
            if (show != null && person != null) goBackToPerson() else onDismiss()
        },
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            val tablet = maxWidth >= 600.dp
            val panelWidth = if (tablet) minOf(maxWidth, 860.dp) else maxWidth
            val panelMaxHeight = maxHeight
            val dismissOutside = remember { MutableInteractionSource() }
            val consumeClicks = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (tablet) Modifier.clickable(
                            indication = null,
                            interactionSource = dismissOutside,
                            onClick = onDismiss
                        ) else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier
                        .then(if (tablet) Modifier.width(panelWidth) else Modifier.fillMaxSize())
                        .then(if (tablet) Modifier.heightIn(max = panelMaxHeight).wrapContentHeight() else Modifier.fillMaxHeight())
                        .clickable(indication = null, interactionSource = consumeClicks, onClick = {}),
                    shape = if (tablet) MaterialTheme.shapes.extraLarge else MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    tonalElevation = 0.dp,
                    shadowElevation = 18.dp
                ) {
                    Box(
                        if (tablet) Modifier.fillMaxWidth().wrapContentHeight()
                        else Modifier.fillMaxSize()
                    ) {
                        if (show != null) {
                            ShowPreviewPane(
                                initialPreview = show!!,
                                scroll = showScroll,
                                loadingHint = loadingShow,
                                showSeq = showSeq,
                                currentShowSeq = { showSeq },
                                fillPanel = !tablet,
                                panelMaxHeight = panelMaxHeight,
                                onLoading = { loadingShow = it },
                                open = open,
                                toast = toast,
                                onDismiss = onDismiss
                            )
                        } else if (person != null) {
                            PersonPreviewPane(
                                person = person!!,
                                loading = loadingPerson,
                                scroll = personScroll,
                                creditsScroll = creditsScroll,
                                fillPanel = !tablet,
                                panelMaxHeight = panelMaxHeight,
                                open = open,
                                toast = toast,
                                onDismiss = onDismiss,
                                onOpenShow = { payload -> openShow(payload) }
                            )
                        }
                        Row(
                            Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .padding(8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (show != null && person != null) {
                                CircleAction("back", "返回人物", overImage = show != null, onClick = { goBackToPerson() })
                            } else {
                                Spacer(Modifier.size(MovieLayout.touch))
                            }
                            CircleAction("close", "关闭预览", overImage = show != null, onClick = onDismiss)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonPreviewPane(
    person: JSONObject,
    loading: Boolean,
    scroll: androidx.compose.foundation.ScrollState,
    creditsScroll: androidx.compose.foundation.ScrollState,
    fillPanel: Boolean,
    panelMaxHeight: Dp,
    open: (String) -> Unit,
    toast: (String) -> Unit,
    onDismiss: () -> Unit,
    onOpenShow: (JSONObject) -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val name = person.text("name").ifBlank { "未命名人物" }
    val secondary = person.text("secondary_name").ifBlank { person.text("english_name") }
        .takeIf { it.isNotBlank() && it != name }.orEmpty()
    val meta = listOf(person.text("department"), person.text("birth_label")).filter(String::isNotBlank).joinToString(" · ")
    val overview = person.text("overview")
    val awards = person.rows("awards")
    val credits = person.rows("credits")
    val links = person.rows("external_links")
    val biography: @Composable () -> Unit = {
        if (overview.isNotBlank() || loading) {
            PreviewOverview(overview, "正在加载人物简介…", maxLines = 4, ink = ink)
        }
    }

    Column(
        Modifier
            .then(if (fillPanel) Modifier.fillMaxSize() else Modifier.fillMaxWidth().heightIn(max = panelMaxHeight))
            .verticalScroll(scroll)
            .padding(start = 18.dp, end = 18.dp, top = 56.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .width(108.dp)
                    .aspectRatio(2f / 3f)
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .semantics { contentDescription = "${name}肖像" },
                contentAlignment = Alignment.Center
            ) {
                Glyph("user", ink.copy(.32f), Modifier.size(28.dp))
                TvMediaImage(
                    person.text("portrait_url"),
                    Modifier.fillMaxSize(),
                    alignment = BiasAlignment(0f, -0.35f)
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, style = MaterialTheme.typography.titleLarge, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (secondary.isNotBlank()) {
                    Text(secondary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (meta.isNotBlank()) {
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!fillPanel) biography()
            }
        }

        if (fillPanel) biography()

        if (awards.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("获奖记录", style = MaterialTheme.typography.titleMedium, color = ink)
                awards.forEach { honor ->
                    val href = honor.text("href")
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = MovieLayout.touch)
                            .clip(MaterialTheme.shapes.small)
                            .clickable(enabled = href.isNotBlank()) {
                                onDismiss()
                                open(href)
                            }
                            .padding(vertical = 6.dp)
                            .semantics {
                                contentDescription = listOf(
                                    honor.text("award_short").ifBlank { honor.text("award_name") },
                                    honor.text("edition_label"),
                                    honor.text("category"),
                                    honor.text("title")
                                ).filter(String::isNotBlank).joinToString("，")
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(Modifier.size(36.dp, 22.dp), contentAlignment = Alignment.Center) {
                            AwardEmblem(
                                logoUrl = honor.text("logo_url"),
                                tint = ink,
                                modifier = Modifier.fillMaxSize(),
                                contentDescription = honor.text("award_name")
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                listOf(honor.text("award_short").ifBlank { honor.text("award_name") }, honor.text("edition_label"))
                                    .filter(String::isNotBlank).joinToString(" · "),
                                style = MaterialTheme.typography.bodyMedium,
                                color = ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                listOf(honor.text("category"), honor.text("title")).filter(String::isNotBlank).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        if (credits.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("代表作品", style = MaterialTheme.typography.titleMedium, color = ink)
                Row(
                    Modifier.horizontalScroll(creditsScroll),
                    horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)
                ) {
                    credits.forEach { credit ->
                        val title = credit.text("title").ifBlank { "未命名作品" }
                        val inLibrary = credit.optBoolean("in_library")
                        val movie = credit.text("media_type") == "movie"
                        Column(
                            Modifier
                                .width(92.dp)
                                .semantics {
                                    contentDescription = when {
                                        inLibrary -> "查看库内作品《$title》详情"
                                        movie -> "预览电影《$title》"
                                        else -> "预览剧集《$title》"
                                    }
                                }
                                .clickable {
                                    val detail = credit.text("detail_url")
                                    if (inLibrary && detail.isNotBlank()) {
                                        onDismiss()
                                        open(detail)
                                        return@clickable
                                    }
                                    val previewUrl = credit.text("preview_url")
                                    if (previewUrl.isBlank()) return@clickable
                                    onOpenShow(creditPreviewSeed(credit))
                                },
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(2f / 3f)
                                    .clip(MaterialTheme.shapes.small)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                contentAlignment = Alignment.Center
                            ) {
                                Glyph(if (movie) "film" else "tv", ink.copy(.32f))
                                TvMediaImage(credit.text("poster_url"), Modifier.fillMaxSize())
                                if (inLibrary) {
                                    Text(
                                        "已入库",
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .padding(6.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color.Black.copy(.68f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            Text(title, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val sub = listOf(credit.text("year"), credit.text("role")).filter(String::isNotBlank).joinToString(" · ")
                            if (sub.isNotBlank()) {
                                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }

        if (links.isNotEmpty()) {
            PreviewExternalLinks(links, toast)
        }
    }
}

@Composable
private fun ShowPreviewPane(
    initialPreview: JSONObject,
    scroll: androidx.compose.foundation.ScrollState,
    loadingHint: Boolean,
    showSeq: Int,
    currentShowSeq: () -> Int,
    fillPanel: Boolean,
    panelMaxHeight: Dp,
    onLoading: (Boolean) -> Unit,
    open: (String) -> Unit,
    toast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val service = LocalRecService.current
    var data by remember(initialPreview) { mutableStateOf(initialPreview) }
    var enriching by remember(initialPreview) { mutableStateOf(true) }
    val enrichUrl = remember(initialPreview) {
        initialPreview.text("enrich_url").ifBlank { initialPreview.text("preview_url") }
    }
    val movie = data.text("media_type") == "movie"
    val needsEnrich = remember(initialPreview) {
        enrichUrl.isNotBlank() && (
            initialPreview.text("overview").isBlank() ||
                initialPreview.text("imdb_id").isBlank() ||
                initialPreview.text("logo_url").isBlank() ||
                if (initialPreview.text("media_type") == "movie") initialPreview.text("runtime_label").isBlank()
                else initialPreview.optInt("seasons_count", 0) <= 0
            )
    }

    LaunchedEffect(enrichUrl, service, needsEnrich, showSeq) {
        if (!needsEnrich || service == null) { enriching = false; return@LaunchedEffect }
        enriching = true
        onLoading(true)
        try {
            val response = service.request(enrichUrl)
            if (showSeq != currentShowSeq()) return@LaunchedEffect
            response.optJSONObject("preview")?.let { fetched ->
                data = mergePreview(data, fetched)
            }
        } catch (_: Exception) {
        } finally {
            if (showSeq == currentShowSeq()) {
                enriching = false
                onLoading(false)
            }
        }
    }

    val ink = MaterialTheme.colorScheme.onSurface
    val backdropUrl = data.text("backdrop_url").ifBlank { data.text("poster_url") }
    val posterUrl = data.text("poster_url")
    val isPortraitBackdrop = data.optBoolean("is_portrait_backdrop") ||
        (data.text("backdrop_url").isBlank() && posterUrl.isNotBlank())
    val title = data.text("title").ifBlank { if (movie) "未命名电影" else "未命名剧集" }
    val originalTitle = data.text("original_title").takeIf { it.isNotBlank() && it != title }.orEmpty()
    val inLibrary = data.optBoolean("in_library")
    val detailUrl = data.text("detail_url")
    val ratings = data.rows("ratings")
    val honor = data.rows("honors").firstOrNull()
    val externalLinks = data.rows("external_links")
    val logoUrl = data.text("logo_url")
    var logoReady by remember(initialPreview, logoUrl) { mutableStateOf(false) }
    var logoFailed by remember(initialPreview, logoUrl) { mutableStateOf(false) }
    var expired by remember(initialPreview) { mutableStateOf(false) }
    LaunchedEffect(initialPreview) {
        kotlinx.coroutines.delay(1400)
        expired = true
    }
    val logoAlpha by androidx.compose.animation.core.animateFloatAsState(if (logoReady) 1f else 0f, label = "标题")

    val metaParts = buildList {
        val year = data.text("year")
        if (year.isNotBlank()) add(year)
        if (movie) {
            data.text("runtime_label").takeIf { it.isNotBlank() }?.let(::add)
            data.text("director").takeIf { it.isNotBlank() }?.let(::add)
        } else {
            val seasons = data.optInt("seasons_count", 0)
            if (seasons > 0) add("共 $seasons 季")
            data.text("network").takeIf { it.isNotBlank() }?.let(::add)
        }
        val countries = data.strings("countries")
        if (countries.isNotEmpty()) add(countries.joinToString(" / "))
        val genres = data.strings("genres")
        if (genres.isNotEmpty()) add(genres.joinToString(" / "))
    }
    val overview = data.text("overview")
    val heroMax = panelMaxHeight * 0.5f
    val panel = MaterialTheme.colorScheme.surfaceContainer

    Column(
        Modifier
            .then(if (fillPanel) Modifier.fillMaxSize() else Modifier.fillMaxWidth().heightIn(max = panelMaxHeight))
            .verticalScroll(scroll)
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val ideal = maxWidth * 9f / 16f
            val heroHeight = minOf(ideal, heroMax)
            Box(Modifier.fillMaxWidth().height(heroHeight)) {
                TvBackdropBox(backdropUrl, posterUrl, isPortraitBackdrop, Modifier.matchParentSize())
                Box(
                    Modifier.matchParentSize().background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(.18f),
                            .45f to Color.Transparent,
                            1f to if (panel.luminance() < .5f) panel else Color.Black.copy(.78f)
                        )
                    )
                )
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp, end = 64.dp, bottom = 14.dp)
                ) {
                    Box(Modifier.heightIn(min = 52.dp).semantics(mergeDescendants = true) {
                        if (logoReady) contentDescription = title
                    }, contentAlignment = Alignment.BottomStart) {
                        if (logoUrl.isNotBlank()) {
                            TvMediaImage(
                                url = logoUrl,
                                modifier = Modifier.fillMaxWidth(.72f).height(52.dp).alpha(logoAlpha),
                                alignment = Alignment.BottomStart,
                                logo = true,
                                lifted = data.optBoolean("logo_lifted"),
                                onLoaded = { logoReady = it; logoFailed = !it }
                            )
                        }
                        if (!logoReady && (expired || logoFailed || (!enriching && logoUrl.isBlank()))) {
                            Text(
                                title,
                                color = Color.White,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        Column(
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (originalTitle.isNotBlank()) {
                Text(originalTitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (metaParts.isNotEmpty()) {
                Text(metaParts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (ratings.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    ratings.forEach { rating ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            val icon = rating.text("icon")
                            if (icon.isNotBlank()) {
                                val height = 15.dp
                                val width = ratingLogoWidth(rating.text("key"), height)
                                TvMediaImage(
                                    url = icon,
                                    modifier = Modifier.size(width, height),
                                    contentScale = ContentScale.Fit,
                                    contentDescription = rating.text("label")
                                )
                            } else {
                                Text(rating.text("label"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(rating.text("score"), style = MaterialTheme.typography.bodySmall, color = ink, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            if (honor != null) {
                val href = honor.text("href")
                Row(
                    Modifier
                        .heightIn(min = MovieLayout.touch)
                        .clickable(enabled = href.isNotBlank()) {
                            onDismiss()
                            open(href)
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AwardEmblem(honor.text("logo_url"), ink, Modifier.height(16.dp).widthIn(max = 28.dp))
                    Text(
                        honor.text("category").ifBlank { honor.text("award_name") },
                        style = MaterialTheme.typography.bodySmall,
                        color = ink,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            PreviewOverview(
                text = overview,
                placeholder = when {
                    enriching || loadingHint -> if (movie) "正在加载影片简介…" else "正在加载剧集简介…"
                    else -> if (movie) "暂无影片简介。" else "暂无剧情简介。"
                },
                maxLines = 5,
                ink = ink
            )
            if (inLibrary && detailUrl.isNotBlank()) {
                Button(
                    onClick = {
                        onDismiss()
                        open(detailUrl)
                    },
                    modifier = Modifier.heightIn(min = MovieLayout.touch),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) { Text("打开详情", fontWeight = FontWeight.Bold) }
            }
            PreviewExternalLinks(externalLinks, toast)
        }
    }
}

@Composable
private fun PreviewOverview(
    text: String,
    placeholder: String,
    maxLines: Int,
    ink: Color
) {
    var expanded by remember(text) { mutableStateOf(false) }
    var overflow by remember(text) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text.ifBlank { placeholder },
            style = MaterialTheme.typography.bodyMedium,
            color = if (text.isNotBlank()) ink.copy(.88f) else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else maxLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded && text.isNotBlank()) overflow = it.hasVisualOverflow }
        )
        if (text.isNotBlank() && (overflow || expanded)) {
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.heightIn(min = MovieLayout.touch)
            ) { Text(if (expanded) "收起简介" else "展开简介") }
        }
    }
}

@Composable
private fun PreviewExternalLinks(links: List<JSONObject>, toast: (String) -> Unit) {
    if (links.isEmpty()) return
    val urls = LocalUriHandler.current
    val ink = MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        links.forEach { link ->
            Row(
                modifier = Modifier.heightIn(min = MovieLayout.touch).clickable {
                    val url = link.text("url")
                    if (Uri.parse(url).scheme == "https") {
                        runCatching { urls.openUri(url) }.onFailure { toast("未找到浏览器") }
                    }
                },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(link.text("label"), style = MaterialTheme.typography.labelMedium, color = ink.copy(.72f))
                Spacer(Modifier.width(4.dp))
                Glyph("external", ink.copy(.55f), Modifier.size(13.dp))
            }
        }
    }
}
