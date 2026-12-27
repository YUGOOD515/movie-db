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
import androidx.compose.ui.graphics.Brush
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
    Text(label, fontWeight = FontWeight.Bold, fontSize = 21.sp, modifier = Modifier.padding(top = 12.dp))
}

@Composable
internal fun TitlePage(media: JSONObject, play: (String) -> Unit, toast: (String) -> Unit, back: () -> Unit) {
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
        val edge = if (wide && maxHeight >= 360.dp) 32.dp else 16.dp
        val short = maxHeight < 360.dp
        val hero = when {
            short -> maxHeight.coerceAtLeast(248.dp)
            wide -> (maxHeight * if (seasons.isEmpty()) .65f else .55f).coerceIn(322.dp, 580.dp)
            else -> (maxHeight * .56f).coerceIn(326.dp, 520.dp)
        }
        val ratings = remember(media) { media.rows("ratings") }
        val episodeCount = seasons.sumOf { it.optInt("episode_count") }
        val image = media.text("hero_image").ifEmpty { media.text("poster_path") }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalListBottom.current + 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Box(Modifier.fillMaxWidth().heightIn(min = hero).background(Color.Black)) {
                    if (image.isEmpty()) Landscape(Modifier.matchParentSize()) else Artwork(image, Modifier.matchParentSize())
                    Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                        0f to Color.Black.copy(.24f), .3f to Color.Transparent, 1f to Color.Black.copy(.94f))))
                    Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                        listOf(Color.Black.copy(if (wide) .6f else .28f), Color.Transparent))))
                    DetailBack(back)
                    Column(Modifier.align(if (wide) Alignment.BottomStart else Alignment.BottomCenter).padding(horizontal = edge)
                        .padding(top = 62.dp + WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding(), bottom = if (short) 12.dp else edge).widthIn(max = 570.dp),
                        horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(if (short) 6.dp else 10.dp)) {
                        val logo = media.text("logo_path")
                        if (logo.isNotBlank()) {
                            Box(Modifier.widthIn(max = 340.dp).fillMaxWidth(if (wide) .9f else .76f).height(if (short) 55.dp else if (wide) 100.dp else 76.dp)
                                .semantics { contentDescription = media.text("name") }) {
                                Artwork(logo, Modifier.fillMaxSize(), logo = true, align = if (wide) Alignment.CenterStart else Alignment.Center)
                            }
                        } else Text(media.text("name"), color = Color.White, fontSize = if (wide) 38.sp else 30.sp,
                            lineHeight = 42.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val duration = media.text("runtime_label").let { if (it == "0 分钟") "不足 1 分钟" else it }
                        val facts = buildList {
                            add(media.text("date_label"))
                            if (seasons.isEmpty()) add(duration) else {
                                if (media.optInt("season_count") > 0) add("${media.optInt("season_count")} 季")
                                add("$episodeCount 集")
                            }
                        }
                        Text(facts.filter(String::isNotBlank).joinToString("   ·   "), color = Color.White.copy(.94f),
                            fontSize = if (wide) 15.sp else 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
                        if (ratings.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(if (wide) 13.dp else 8.dp, if (wide) Alignment.Start else Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                ratings.forEach { rating -> RatingBadge(rating, compact = !wide) }
                            }
                        }
                        val target = playable.text("play_url")
                        Row(Modifier.widthIn(max = if (wide) 370.dp else 310.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button({ play(target) }, enabled = target.isNotBlank(),
                                modifier = Modifier.widthIn(max = 246.dp).weight(1f, fill = !wide).height(48.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) {
                                Glyph("play", Color.Black, Modifier.size(18.dp))
                                Spacer(Modifier.width(9.dp))
                                Text(if (target.isBlank()) "暂无片源" else playable.text("play_label").ifBlank { "播放" },
                                    fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                }
            }
            if (seasons.isNotEmpty()) {
                if (seasons.size > 1) item {
                    val seasonsState = rememberLazyListState(seasons.indexOf(season).coerceAtLeast(0))
                    LazyRow(state = seasonsState, contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(seasons) { entry ->
                            FilterChip(entry == season, {
                                seasonNumber = entry.optInt("season_number")
                                episodeId = ""
                            }, { Text(entry.text("season_name")) }, shape = CircleShape)
                        }
                    }
                }
                item {
                    key(seasonNumber, initialId) {
                        val rail = rememberLazyListState(episodes.indexOf(current).coerceAtLeast(0))
                        val cardWidth = if (wide) 224.dp else 162.dp
                        val centerOffset = with(androidx.compose.ui.platform.LocalDensity.current) {
                            ((maxWidth - cardWidth) / 2 - edge).roundToPx().coerceAtLeast(0)
                        }
                        LazyRow(state = rail, contentPadding = PaddingValues(horizontal = edge),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            itemsIndexed(episodes, key = { _, ep -> ep.text("episode_id") }) { index, ep ->
                                val active = ep == current
                                Column(Modifier.width(cardWidth).clip(RoundedCornerShape(14.dp)).clickable {
                                    episodeId = ep.text("episode_id")
                                    scope.launch { rail.animateScrollToItem(index, -centerOffset) }
                                }) {
                                    Box(Modifier.fillMaxWidth().aspectRatio(16f/9).clip(RoundedCornerShape(14.dp))
                                        .background(ink.copy(.1f)).then(if (active) Modifier.border(2.dp, ink, RoundedCornerShape(14.dp)) else Modifier)) {
                                        if (ep.text("image").isBlank()) Text("第 ${ep.text("episode_number")} 集", Modifier.align(Alignment.Center))
                                        else Artwork(ep.text("image"), Modifier.fillMaxSize())
                                        if (ep.optDouble("progress", 0.0) > 0) Box(Modifier.align(Alignment.BottomStart)
                                            .fillMaxWidth((ep.optDouble("progress").toFloat() / 100f).coerceIn(0f, 1f)).height(4.dp).background(Color.White))
                                    }
                                    Text("第 ${ep.text("episode_number")} 集  " + ep.text("episode_name"), Modifier.padding(top = 8.dp),
                                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        color = if (active) ink else ink.copy(.72f))
                                }
                            }
                        }
                    }
                }
                if (current != null) item {
                    Column(Modifier.padding(horizontal = edge), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(listOf("第 ${current.text("episode_number")} 集", current.text("runtime_label"),
                                current.text("imdb_rating").let { if (it.isBlank()) "" else "IMDb $it" })
                                .filter(String::isNotBlank).joinToString("  ·  "), Modifier.weight(1f),
                                color = ink.copy(.72f), fontSize = 14.sp)
                            if (current.text("play_url").isNotBlank()) TextButton({ play(current.text("play_url")) }) {
                                Glyph("play", ink, Modifier.size(14.dp)); Text("  播放本集")
                            }
                        }
                        Synopsis(current.text("overview"))
                    }
                }
            }
            val split = maxWidth >= 900.dp && ratings.isNotEmpty()
            item {
                Row(Modifier.padding(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(38.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionTitle(media.text("name"))
                        val genres = media.strings("genres")
                        if (genres.isNotEmpty()) Muted(genres.joinToString("  ·  "))
                        if (media.text("tagline").isNotBlank()) Text(media.text("tagline"), color = ink.copy(.65f))
                        Synopsis(media.text("overview"))
                    }
                    if (split) Column(Modifier.weight(.74f)) {
                        SectionTitle("评分")
                        FlowRow(maxItemsInEachRow = 3, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            ratings.forEach { Rating(it, ::external, toast, Modifier.weight(1f)) }
                        }
                    }
                }
            }
            if (!split && ratings.isNotEmpty()) item {
                LazyRow(contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    items(ratings) { Rating(it, ::external, toast) }
                }
            }
            val cast = media.rows("cast")
            if (cast.isNotEmpty()) {
                item { Box(Modifier.padding(horizontal = edge)) { SectionTitle("演员阵容") } }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        items(cast) { person ->
                            Column(Modifier.width(if (wide) 100.dp else 76.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.size(if (wide) 86.dp else 74.dp).clip(RoundedCornerShape(15.dp)).background(ink.copy(.1f)), Alignment.Center) {
                                    Text(person.text("name").take(1), color = ink.copy(.45f))
                                    Artwork(person.text("image"), Modifier.fillMaxSize())
                                }
                                Text(person.text("name"), Modifier.padding(top = 8.dp), fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(person.text("character"), color = ink.copy(.62f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            item {
                Column(Modifier.padding(horizontal = edge), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("作品信息")
                    Text(listOf(media.text("original_name"),media.text("date_label"),media.text("media_id"))
                        .filter { it.isNotBlank() }.joinToString("  ·  "), color = ink.copy(.72f))
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        media.rows("external_links").forEach { link ->
                            TextButton({ external(link.text("url")) }) { Text(link.text("label") + " ↗") }
                        }
                    }
                    if (playable.rows("versions").isNotEmpty()) SectionTitle("媒体版本")
                }
            }
            items(playable.rows("versions"), key = { "file" + it.text("file_id") }) { version ->
                var expanded by rememberSaveable { mutableStateOf(false) }
                Column(Modifier.padding(horizontal = edge).clip(RoundedCornerShape(18.dp))
                    .background(ink.copy(.07f)).clickable { expanded = !expanded }.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(version.text("name"), Modifier.weight(1f), maxLines = if (expanded) 6 else 1, overflow = TextOverflow.Ellipsis)
                        TextButton({ play(version.text("play_url")) }) { Text("播放") }
                    }
                    if (expanded) version.rows("fields").forEach { field ->
                        Row(Modifier.padding(vertical = 6.dp)) {
                            Text(field.text("label"), Modifier.width(100.dp), color = ink.copy(.62f))
                            Text(field.text("value"))
                        }
                    } else Text(version.rows("fields").take(5).map { it.text("value") }.filter { it != "未知" }
                        .joinToString("  ·  ") + "  ⌄", color = ink.copy(.68f), fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun RatingBadge(rating: JSONObject, compact: Boolean) {
    val context = LocalContext.current
    val icon = rating.text("icon")
    val request = remember(icon, context) {
        ImageRequest.Builder(context).data(File(context.filesDir, "backend/static/$icon")).apply {
            if (icon.endsWith(".svg")) decoderFactory(SvgDecoder.Factory())
        }.build()
    }
    val height = if (compact) 15.dp else 17.dp
    val width = when (rating.text("key")) {
        "imdb", "letterboxd" -> height * 2
        else -> height
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        AsyncImage(request, rating.text("name"), Modifier.size(width, height))
        Text(rating.text("score"), color = Color.White, fontSize = if (compact) 12.sp else 13.sp, lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Rating(rating: JSONObject, external: (String) -> Unit, toast: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.clickable {
        if (rating.text("url").isNotBlank()) external(rating.text("url")) else toast(rating.text("title"))
    }.padding(vertical = 8.dp)) {
        Text(rating.text("score"), fontSize = 23.sp, fontWeight = FontWeight.Bold)
        Text(rating.text("name").replace("Rotten Tomatoes ", "烂番茄"),
            color = MaterialTheme.colorScheme.onSurface.copy(.64f), fontSize = 13.sp)
    }
}

@Composable
private fun Synopsis(text: String) {
    var expanded by remember(text) { mutableStateOf(false) }
    var overflow by remember(text) { mutableStateOf(false) }
    Text(text, Modifier.clickable(enabled = overflow || expanded) { expanded = !expanded }, fontSize = 14.sp, lineHeight = 21.sp,
        maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!expanded) overflow = it.hasVisualOverflow })
    if (overflow || expanded) TextButton({ expanded = !expanded }) { Text(if (expanded) "收起" else "展开简介") }
}
