package io.moviedb.standalone

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.PorterDuff
import android.graphics.Shader
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import java.io.File
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
private fun SectionTitle(label: String) {
    Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 5.dp))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TitlePage(media: JSONObject, open: (String) -> Unit, play: (String) -> Unit, toast: (String) -> Unit, back: () -> Unit, edit: (String) -> Unit, motion: TitleMotion) {
    val seasons = remember(media) { media.rows("seasons") }
    val initial = media.optJSONObject("selected_episode")
    val initialId = initial?.text("episode_id").orEmpty()
    var seasonNumber by rememberSaveable(initialId) { mutableIntStateOf(initial?.optInt("season_number") ?: -1) }
    var episodeId by rememberSaveable(initialId) { mutableStateOf(initialId) }
    val season = seasons.find { it.optInt("season_number") == seasonNumber } ?: seasons.firstOrNull()
    val episodes = remember(season) { season?.rows("episodes").orEmpty() }
    val current = episodes.find { it.text("episode_id") == episodeId } ?: episodes.firstOrNull()
    val playable = current ?: media
    val favorite = media.optJSONObject("favorite")
    var saved by remember(media) { mutableStateOf(media.optBoolean("is_favorite")) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ink = MaterialTheme.colorScheme.onSurface
    val urls = LocalUriHandler.current
    fun external(url: String) {
        if (Uri.parse(url).scheme == "https") runCatching { urls.openUri(url) }.onFailure { toast("未找到浏览器") }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 620.dp
        val edge = LocalPageEdge.current
        val short = maxHeight < 360.dp
        val hero = when {
            short -> maxHeight.coerceAtLeast(248.dp)
            wide -> minOf(maxWidth * .70f, maxHeight * .58f).coerceIn(310.dp, 570.dp)
            else -> (maxHeight * .56f).coerceIn(326.dp, 520.dp)
        }
        val ratings = remember(media) { media.rows("ratings") }
        val awardBadge = remember(media) { media.optJSONObject("award_badge") }
        val episodeCount = seasons.sumOf { it.optInt("episode_count") }
        val image = media.text("hero_image").ifEmpty { media.text("poster_path") }
        val scroll = rememberScrollState()
        val infoOffset = remember { mutableIntStateOf(0) }
        val extension = coverExtension(maxHeight, wide)
        val coverWidth = maxWidth
        val versions = playable.rows("versions")
        val menu = buildList {
            add(MenuAction("更换海报和背景", "image") { edit(media.text("media_id")) })
            if (versions.isNotEmpty()) add(MenuAction("查看媒体版本", "list") {
                scope.launch { scroll.animateScrollTo(infoOffset.intValue) }
            })
            media.rows("external_links").forEach { link ->
                add(MenuAction("在 ${link.text("label")} 中查看", "external") { external(link.text("url")) })
            }
        }
        @Composable fun controls() {
            val target = playable.text("play_url")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Button({ play(target) }, enabled = target.isNotBlank(),
                    modifier = Modifier.widthIn(min = 128.dp, max = 210.dp).heightIn(min = 46.dp),
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black,
                        disabledContainerColor = Color.White.copy(.18f),
                        disabledContentColor = Color.White.copy(.65f)
                    )) {
                    Glyph("play", if (target.isBlank()) Color.White.copy(.65f) else Color.Black, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (target.isBlank()) "暂无片源" else playable.text("play_label").ifBlank { "播放" },
                        style = if (wide) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (favorite != null) Surface(onClick = {
                    saving = true
                    scope.launch {
                        try { saved = nativeCall("favorite", favorite.getInt("collection_id"), media.text("media_id")).toBoolean() }
                        catch (e: Exception) { if (e !is CancellationException) toast("收藏更新失败") }
                        finally { saving = false }
                    }
                }, enabled = !saving, color = if (saved) Color.White else Color.White.copy(.22f), shape = CircleShape,
                    modifier = Modifier.size(48.dp).semantics { contentDescription = if (saved) "取消收藏" else "加入收藏" }) {
                    Box(contentAlignment = Alignment.Center) { Glyph("/favorites", if (saved) Color.Black else Color.White) }
                }
            }
        }
        @Composable fun metadata(modifier: Modifier) {
            Column(modifier, horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (short) 4.dp else 7.dp)) {
                val logo = media.text("logo_path")
                if (logo.isNotBlank()) {
                    Box(Modifier.widthIn(max = 306.dp).fillMaxWidth(if (wide) .9f else .76f).height(if (short) 55.dp else if (wide) 91.dp else 76.dp)
                        .semantics { contentDescription = media.text("name") }) {
                        Artwork(logo, Modifier.fillMaxSize(), logo = true, align = if (wide) Alignment.CenterStart else Alignment.Center)
                    }
                } else Text(media.text("name"), color = Color.White, fontSize = 30.sp,
                    lineHeight = 36.sp, letterSpacing = (-0.5).sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val source = playable.optJSONObject("featured_source")
                val duration = source?.text("duration_label").orEmpty().ifBlank { playable.text("runtime_label") }
                val facts = buildList {
                    add(media.text("date_label"))
                    if (seasons.isNotEmpty()) {
                        if (media.optInt("season_count") > 0) add("${media.optInt("season_count")} 季")
                        add("$episodeCount 集")
                    }
                    if (wide) add(media.strings("genres").take(5).joinToString(" / "))
                    if (!wide && seasons.isEmpty()) add(duration)
                }
                Text(facts.filter(String::isNotBlank).joinToString(" · "), color = Color.White.copy(.96f),
                    style = MaterialTheme.typography.titleSmall.tabular,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (wide) {
                    val file = listOf(if (current != null) "第 ${current.text("episode_number")} 集" else "",
                        duration, source?.text("file_size_label").orEmpty()).filter { it.isNotBlank() && it != "未知" }
                    if (file.isNotEmpty()) Text(file.joinToString(" · "), color = Color.White.copy(.85f),
                        style = MaterialTheme.typography.bodySmall.tabular)
                }
                if (ratings.isNotEmpty() || awardBadge != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(if (wide) 11.dp else 8.dp,
                            if (wide) Alignment.Start else Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ratings.forEach { rating ->
                            RatingBadge(rating) {
                                if (rating.text("url").isNotBlank()) external(rating.text("url")) else toast(rating.text("title"))
                            }
                        }
                        if (awardBadge != null) {
                            val awardHref = awardBadge.text("href")
                            val awardLabel = awardBadge.text("label")
                            Row(
                                Modifier
                                    .combinedClickable(
                                        onClick = { if (awardHref.isNotBlank()) open(awardHref) },
                                        onLongClick = { if (awardLabel.isNotBlank()) toast(awardLabel) }
                                    )
                                    .semantics { contentDescription = awardLabel.ifBlank { awardBadge.text("category") } },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                AwardEmblem(
                                    logoUrl = awardBadge.text("logo_url"),
                                    tint = Color.White,
                                    modifier = Modifier.height(15.dp).widthIn(max = 26.dp)
                                )
                                Text(
                                    awardBadge.text("category"),
                                    color = Color.White,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
        val from = motion.origin?.takeIf {
            motion.skeletonOpacity.value == 0f && it.image.isNotBlank() && it.image == image
        }
        var heroPixels by remember { mutableIntStateOf(0) }
        LaunchedEffect(motion) {
            motion.entered.animateTo(1f, tween(if (from != null) 360 else 230))
        }
        val surface = MaterialTheme.colorScheme.background
        Column(Modifier.fillMaxSize().graphicsLayer {
            val p = motion.entered.value
            alpha = if (from == null) p else ((p - .2f) / .8f).coerceIn(0f, 1f)
            if (from == null) translationY = (1f - p) * (if (wide) 8.dp else 16.dp).toPx()
        }.background(surface).verticalScroll(scroll).padding(bottom = LocalListBottom.current + 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.fillMaxWidth().heightIn(min = hero).onSizeChanged { heroPixels = it.height }.background(Color.Black)) {
                if (image.isEmpty()) {
                    Landscape(Modifier.matchParentSize())
                } else {
                    Artwork(image, Modifier.matchParentSize())
                    val actualHeight = with(LocalDensity.current) { if (heroPixels > 0) heroPixels.toDp() else hero }
                    HeroAmbient(remember(image) { listOf(image) }, coverWidth, actualHeight, extension, wide)
                }
                TitleScrim(Modifier.matchParentSize(), wide)
                DetailBack(back)
                MenuButton(Modifier.align(Alignment.TopEnd).topSafePadding()
                    .padding(top = MovieLayout.actionTop, end = edge - MovieLayout.touchInset), overImage = true, actions = menu)
                val inset = 66.dp + WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
                if (wide) {
                    Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = edge)
                        .padding(top = inset, bottom = 36.dp), verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        metadata(Modifier.weight(1f))
                        controls()
                    }
                } else {
                    Column(Modifier.align(Alignment.BottomCenter).padding(horizontal = edge)
                        .padding(top = inset, bottom = if (short) 20.dp else 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        metadata(Modifier.fillMaxWidth())
                        controls()
                    }
                }
            }
            Column(Modifier.padding(horizontal = edge), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if (!wide && media.strings("genres").isNotEmpty()) Muted(media.strings("genres").joinToString(" · "))
                Synopsis(media.text("overview"))
            }
            if (seasons.isNotEmpty()) {
                if (seasons.size > 1) {
                    val seasonsState = rememberLazyListState(seasons.indexOf(season).coerceAtLeast(0))
                    LazyRow(state = seasonsState, contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(seasons) { entry ->
                            MovieFilter(entry == season, entry.text("season_name")) {
                                seasonNumber = entry.optInt("season_number")
                                episodeId = ""
                            }
                        }
                    }
                }
                key(seasonNumber, initialId) {
                    val rail = rememberLazyListState(episodes.indexOf(current).coerceAtLeast(0))
                    val cardWidth = if (wide) 198.dp else 162.dp
                    val centerOffset = with(LocalDensity.current) {
                        ((coverWidth - cardWidth) / 2 - edge).roundToPx().coerceAtLeast(0)
                    }
                    LazyRow(state = rail, contentPadding = PaddingValues(horizontal = edge),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        itemsIndexed(episodes, key = { _, ep -> ep.text("episode_id") }) { index, ep ->
                            val active = ep == current
                            Column(Modifier.width(cardWidth).clip(MaterialTheme.shapes.small).clickable {
                                episodeId = ep.text("episode_id")
                                scope.launch { rail.animateScrollToItem(index, -centerOffset) }
                            }) {
                                Box(Modifier.fillMaxWidth().aspectRatio(16f/9).clip(MaterialTheme.shapes.small)
                                    .background(ink.copy(.1f)).then(if (active) Modifier.border(2.dp, ink, MaterialTheme.shapes.small) else Modifier)) {
                                    if (ep.text("image").isBlank()) Text("第 ${ep.text("episode_number")} 集", Modifier.align(Alignment.Center))
                                    else Artwork(ep.text("image"), Modifier.fillMaxSize())
                                    val progressRatio = (ep.optDouble("progress", 0.0).toFloat() / 100f).coerceIn(0f, 1f)
                                    if (progressRatio > 0f) {
                                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                            .padding(horizontal = 8.dp, vertical = 6.dp).height(3.dp)
                                            .clip(CircleShape).background(Color.Black.copy(.42f))) {
                                            Box(Modifier.fillMaxHeight().fillMaxWidth(progressRatio.coerceAtLeast(.03f))
                                                .background(Color.White, CircleShape))
                                        }
                                    }
                                }
                                Text("第 ${ep.text("episode_number")} 集  " + ep.text("episode_name"), Modifier.padding(top = 8.dp),
                                    style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = if (active) ink else ink.copy(.72f))
                            }
                        }
                    }
                }
                if (current != null) {
                    Column(Modifier.padding(horizontal = edge), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(listOf("第 ${current.text("episode_number")} 集", current.text("runtime_label"),
                                current.text("imdb_rating").let { if (it.isBlank()) "" else "IMDb $it" })
                                .filter(String::isNotBlank).joinToString(" · "), Modifier.weight(1f),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium.tabular)
                            if (current.text("play_url").isNotBlank()) TextButton({ play(current.text("play_url")) }) {
                                Glyph("play", ink, Modifier.size(14.dp)); Text("  播放本集")
                            }
                        }
                        Synopsis(current.text("overview"))
                    }
                }
            }
            val cast = media.rows("cast")
            if (cast.isNotEmpty()) {
                Box(Modifier.padding(horizontal = edge)) { SectionTitle("演员阵容") }
                LazyRow(contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(cast) { person ->
                        Column(Modifier.width(if (wide) 80.dp else 76.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(if (wide) 80.dp else 74.dp).clip(RoundedCornerShape(15.dp)).background(ink.copy(.1f)), Alignment.Center) {
                                Text(person.text("name").take(1), color = ink.copy(.45f))
                                Artwork(person.text("image"), Modifier.fillMaxSize())
                            }
                            Text(person.text("name"), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(person.text("character"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Column(Modifier.onPlaced { infoOffset.intValue = it.positionInParent().y.toInt() }
                .padding(horizontal = edge), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle("作品信息")
                if (media.text("tagline").isNotBlank()) Muted(media.text("tagline"), Modifier.widthIn(max = 600.dp))
                Text(listOf(media.text("original_name"),media.text("date_label"),media.text("media_id"))
                    .filter { it.isNotBlank() }.joinToString(" · "), Modifier.widthIn(max = 600.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium.tabular)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    media.rows("external_links").forEach { link ->
                        TextButton({ external(link.text("url")) }) {
                            Text(link.text("label"))
                            Spacer(Modifier.width(5.dp))
                            Glyph("external", ink, Modifier.size(14.dp))
                        }
                    }
                }
                if (versions.isNotEmpty()) SectionTitle("媒体版本")
            }
            for (version in versions) key(version.text("file_id")) {
                var expanded by rememberSaveable { mutableStateOf(false) }
                Column(Modifier.padding(horizontal = edge).widthIn(max = MovieLayout.panelWidth).fillMaxWidth().clip(MaterialTheme.shapes.large)
                    .background(ink.copy(.07f)).clickable { expanded = !expanded }.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(version.text("name"), Modifier.weight(1f), style = listTitleStyle.mono, maxLines = if (expanded) 6 else 1, overflow = TextOverflow.Ellipsis)
                        TextButton({ play(version.text("play_url")) }) { Text("播放") }
                    }
                    if (expanded) version.rows("fields").forEach { field ->
                        val tech = field.text("key") in setOf("path", "container", "video_codec", "audio_codec", "pixel_format", "bit_rate", "frame_rate", "resolution")
                        Row(Modifier.padding(vertical = 6.dp)) {
                            Text(field.text("label"), Modifier.width(100.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                            Text(field.text("value"), style = if (tech) MaterialTheme.typography.bodyMedium.mono else MaterialTheme.typography.bodyMedium.tabular)
                        }
                    } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(version.rows("fields").take(5).map { it.text("value") }.filter { it != "未知" }
                            .joinToString(" · "), Modifier.weight(1f, fill = false), color = ink.copy(.68f),
                            style = MaterialTheme.typography.labelMedium.tabular, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Glyph("chevron-down", ink.copy(.68f), Modifier.size(14.dp))
                    }
                }
            }
        }
        if (from != null && heroPixels > 0 && motion.moving) {
            Artwork(image, Modifier.expandArtwork(from.bounds, heroPixels, motion).graphicsLayer {
                val p = motion.entered.value
                alpha = ((1f - p) / .36f).coerceIn(0f, 1f)
                clip = true
                shape = RoundedCornerShape(16.dp * (1f - p))
            })
        }
    }
}

@Composable
private fun TitleScrim(modifier: Modifier, wide: Boolean) {
    // 宽屏只压暗左侧文字区，避免在浅色背景上出现横贯整张图的暗带。
    Box(modifier.drawWithCache {
        val shade = Brush.verticalGradient(
            0f to Color.Black.copy(.24f), .26f to Color.Transparent,
            .76f to Color.Black.copy(if (wide) .10f else .48f),
            .88f to Color.Black.copy(if (wide) .07f else .55f),
            .96f to Color.Black.copy(if (wide) .02f else .16f),
            1f to Color.Transparent
        )
        val label = if (wide) {
            val horizontal = LinearGradient(
                0f, 0f, maxOf(size.width * .61f, 510.dp.toPx()), 0f,
                intArrayOf(0xff000000.toInt(), 0xe6000000.toInt(), 0x44000000, 0),
                floatArrayOf(0f, .3f, .69f, 1f), Shader.TileMode.CLAMP
            )
            val vertical = LinearGradient(
                0f, 0f, 0f, size.height,
                intArrayOf(0, 0x20000000, 0x69000000, 0x88000000.toInt(), 0x73000000, 0x1a000000, 0),
                floatArrayOf(0f, .25f, .58f, .80f, .91f, .97f, 1f), Shader.TileMode.CLAMP
            )
            ShaderBrush(ComposeShader(horizontal, vertical, PorterDuff.Mode.DST_IN))
        } else null
        onDrawBehind {
            drawRect(shade)
            if (label != null) drawRect(label)
        }
    })
}

internal fun ratingLogoWidth(key: String, height: androidx.compose.ui.unit.Dp) = when (key) {
    "imdb", "letterboxd" -> height * 2
    "tmdb" -> height * 2.5f
    else -> height
}

@Composable
private fun RatingBadge(rating: JSONObject, onClick: () -> Unit) {
    val context = LocalContext.current
    val icon = rating.text("icon")
    val request = remember(icon, context) {
        ImageRequest.Builder(context).data(File(context.filesDir, "backend/static/$icon")).apply {
            if (icon.endsWith(".svg")) decoderFactory(SvgDecoder.Factory())
        }.build()
    }
    val height = 15.dp
    val width = ratingLogoWidth(rating.text("key"), height)
    Row(Modifier.clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        AsyncImage(request, rating.text("name"), Modifier.size(width, height))
        Text(rating.text("score"), color = Color.White, style = MaterialTheme.typography.bodySmall.tabular,
            fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Synopsis(text: String) {
    var expanded by remember(text) { mutableStateOf(false) }
    var overflow by remember(text) { mutableStateOf(false) }
    Text(text, Modifier.widthIn(max = 600.dp).clickable(enabled = overflow || expanded) { expanded = !expanded }, style = MaterialTheme.typography.bodyMedium,
        maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!expanded) overflow = it.hasVisualOverflow })
    if (overflow || expanded) TextButton({ expanded = !expanded }) { Text(if (expanded) "收起" else "展开简介") }
}
