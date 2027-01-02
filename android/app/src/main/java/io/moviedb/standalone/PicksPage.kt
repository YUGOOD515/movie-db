package io.moviedb.standalone

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.sign

private data class Pick(val data: JSONObject) {
    val id = data.text("title_id")
    val tags = data.strings("genres")
    var extraLogo by mutableStateOf("")
}

private fun ranked(cards: List<Pick>, votes: Map<String, Int>, fixed: List<Pick>): List<Pick> {
    val weights = mutableMapOf<String, Int>()
    for (card in cards) {
        val vote = votes[card.id] ?: continue
        for (tag in card.tags) weights[tag] = (weights[tag] ?: 0) + if (vote > 0) 2 else -1
    }
    val rest = cards.filter { it.id !in votes && it !in fixed }.sortedByDescending { card ->
        card.tags.sumOf { weights[it] ?: 0 }.toFloat() / card.tags.size.coerceAtLeast(1)
    }.toMutableList()
    return buildList {
        addAll(fixed)
        while (rest.isNotEmpty()) add(rest.removeAt(if ((votes.size + size) % 4 == 3) rest.size / 2 else 0))
    }
}

@Composable
internal fun PicksPage(open: (String) -> Unit, toast: (String) -> Unit) {
    val context = LocalContext.current
    val service = LocalRecService.current
    val prefs = remember { context.getSharedPreferences("moviedb.picks", 0) }
    var enabled by remember { mutableStateOf(prefs.getBoolean("enabled", false)) }
    var votes by remember {
        val saved = runCatching { JSONArray(prefs.getString("history", "[]")) }.getOrDefault(JSONArray())
        mutableStateOf(buildMap<String, Int> {
            for (i in 0 until saved.length()) {
                val vote = saved.optJSONObject(i) ?: continue
                put(vote.text("id"), vote.optInt("value"))
            }
        })
    }
    var cards by remember { mutableStateOf<List<Pick>>(emptyList()) }
    var queue by remember { mutableStateOf<List<Pick>>(emptyList()) }
    var preview by remember { mutableStateOf<JSONObject?>(null) }
    var menu by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    fun save(next: Map<String, Int>, fixed: List<Pick> = emptyList()) {
        votes = next
        val history = JSONArray(next.map { json("id" to it.key, "value" to it.value) })
        prefs.edit().putString("history", history.toString()).apply()
        queue = ranked(cards, next, fixed)
    }
    LaunchedEffect(enabled, service, retry) {
        if (!enabled || service == null) return@LaunchedEffect
        loading = true
        failed = false
        try {
            cards = service.request("/api/discover/picks").rows("items").map(::Pick)
            queue = ranked(cards, votes, emptyList())
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    val edge = LocalPageEdge.current
    if (!enabled) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(edge),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.widthIn(max = 420.dp).fillMaxWidth(.85f).aspectRatio(1.6f), contentAlignment = Alignment.Center) {
                listOf(R.drawable.welcome_03, R.drawable.welcome_07, R.drawable.welcome_12).forEachIndexed { i, img ->
                    Image(painterResource(img), null, Modifier.fillMaxSize().graphicsLayer {
                        rotationZ = (i - 1) * 6f
                        scaleX = .82f + .06f * i
                        scaleY = scaleX
                        translationY = (i - 1) * size.height * .08f
                    }.clip(RoundedCornerShape(20.dp)), contentScale = ContentScale.Crop)
                }
            }
            Spacer(Modifier.height(32.dp))
            Text("左滑不喜欢，右滑喜欢", style = MaterialTheme.typography.titleLarge)
            Text("在本机结合片库、榜单和你的选择推荐作品", Modifier.padding(vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium)
            Button({ prefs.edit().putBoolean("enabled", true).apply(); enabled = true }) { Text("开启推荐") }
            Text("偏好只保存在这台设备上，可以随时关闭并清除。", Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    val top = queue.firstOrNull()
    LaunchedEffect(top, service) {
        val item = top?.data ?: return@LaunchedEffect
        val url = item.text("enrich_url")
        if (service != null && url.isNotBlank() && item.text("logo_url").isBlank()) {
            try {
                val logo = service.request(url).optJSONObject("preview")?.text("logo_url").orEmpty()
                if (logo.isNotEmpty()) top.extraLogo = logo
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* 离线保留文字片名 */ }
        }
    }
    val liked = remember(votes, cards) {
        val byId = cards.associateBy { it.id }
        votes.filterValues { it > 0 }.keys.mapNotNull { byId[it] }.asReversed()
    }
    if (android.os.Build.VERSION.SDK_INT >= 31) {
        queue.firstOrNull()?.let { card ->
            Box(Modifier.fillMaxSize().clip(RectangleShape)) {
                TvMediaImage(card.data.text("backdrop_url"), Modifier.fillMaxSize()
                    .graphicsLayer { alpha = .16f }.blur(68.dp))
            }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = edge),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.align(Alignment.End)) {
            CircleAction("menu", "推荐设置") { menu = true }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("重新开始") }, { menu = false; save(emptyMap()) })
                DropdownMenuItem({ Text("关闭推荐并清除偏好") }, {
                    menu = false
                    prefs.edit().clear().apply()
                    enabled = false
                    votes = emptyMap()
                    cards = emptyList()
                    queue = emptyList()
                })
            }
        }
        when {
            loading -> LinearProgressIndicator()
            failed -> OutlinedButton({ retry++ }) { Text("加载失败，重试") }
            queue.isEmpty() -> {
                Text("都看过了", style = MaterialTheme.typography.titleLarge)
                if (votes.values.any { it < 0 }) TextButton({ save(votes.filterValues { it > 0 }) }) { Text("再看一遍不喜欢的") }
                if (votes.isNotEmpty()) TextButton({ save(votes - votes.keys.last()) }) { Text("撤销上一张") }
            }
            else -> key(queue.first().id) {
                PickDeck(queue.take(3), votes.isNotEmpty(), { vote ->
                    save(votes + (queue.first().id to vote), queue.drop(1).take(2))
                }, {
                    val id = votes.keys.last()
                    save(votes - id, listOfNotNull(cards.find { it.id == id }) + queue.take(2))
                }, { preview = queue.first().data })
            }
        }
        if (liked.isNotEmpty()) {
            Text("喜欢的作品", Modifier.align(Alignment.Start).padding(vertical = 12.dp), style = MaterialTheme.typography.titleMedium)
            LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(liked, key = { it.id }) { item ->
                    Box(Modifier.width(152.dp).aspectRatio(1.78f).clip(RoundedCornerShape(12.dp))
                        .clickable { preview = item.data }) { PickArt(item, true) }
                }
            }
        }
        Spacer(Modifier.height(92.dp))
    }
    preview?.let { TvPreviewDialog(it, open, toast) { preview = null } }
}

@Composable
private fun PickDeck(cards: List<Pick>, canUndo: Boolean, vote: (Int) -> Unit, undo: () -> Unit, preview: () -> Unit) {
    var width by remember { mutableFloatStateOf(1f) }
    var x by remember { mutableFloatStateOf(0f) }
    var leaving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var animation by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun release(direction: Int) {
        if (leaving) return
        leaving = direction != 0
        animation?.cancel()
        animation = scope.launch {
            animate(x, direction * width * 1.5f, animationSpec = spring(dampingRatio = .88f, stiffness = 350f)) { value, _ -> x = value }
            if (direction != 0) vote(direction)
        }
    }
    Box(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(top = 20.dp, bottom = 16.dp).aspectRatio(1.64f)
        .onSizeChanged { width = it.width.toFloat() }) {
        for (i in cards.indices.reversed()) {
            val card = cards[i]
            val gesture = if (i != 0) Modifier else Modifier.draggable(
                rememberDraggableState { x += it }, Orientation.Horizontal, enabled = !leaving,
                onDragStarted = { animation?.cancel() },
                onDragStopped = { velocity ->
                    val fling = abs(velocity) > width * 1.3f && velocity.sign == x.sign
                    release(if (abs(x) > width * .23f || fling) x.sign.toInt() else 0)
                }).clickable(enabled = !leaving, onClick = preview)
            Box(Modifier.fillMaxSize().graphicsLayer {
                val depth = if (i == 0) 0f else i - (abs(x) / width / .5f).coerceAtMost(1f)
                scaleX = 1f - depth * .055f
                scaleY = scaleX
                translationY = -depth * (size.height * .028f + 9.dp.toPx())
                if (i == 0) { translationX = x; rotationZ = x / width * 12f }
            }.clip(RoundedCornerShape(22.dp)).background(Color(0xff222326)).then(gesture)) {
                PickArt(card, false)
                if (i == 0 && x != 0f) {
                    Box(Modifier.align(if (x > 0) Alignment.TopStart else Alignment.TopEnd).padding(18.dp)
                        .graphicsLayer { alpha = (abs(x) / width * 5).coerceAtMost(1f) }
                        .background(Color.White, CircleShape).padding(12.dp)) {
                        Glyph(if (x > 0) "heart" else "x", Color.Black)
                    }
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
        for ((direction, icon, label) in listOf(Triple(-1, "x", "不喜欢"), Triple(0, "undo", "撤销"), Triple(1, "heart", "喜欢"))) {
            val ink = MaterialTheme.colorScheme.onSurface
            IconButton({ if (direction == 0) undo() else release(direction) },
                Modifier.size(if (direction == 0) 46.dp else 60.dp).semantics { contentDescription = label }
                    .background(if (direction == 1) ink else ink.copy(.09f), CircleShape),
                enabled = !leaving && (direction != 0 || canUndo)) {
                Glyph(icon, if (direction == 1) MaterialTheme.colorScheme.surface else LocalContentColor.current)
            }
        }
    }
}

@Composable
private fun BoxScope.PickArt(card: Pick, small: Boolean) {
    val data = card.data
    TvMediaImage(data.text("backdrop_url"), Modifier.fillMaxSize(), data.text("title"))
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.76f)))))
    Column(Modifier.align(Alignment.BottomStart).padding(if (small) 10.dp else 18.dp)) {
        var loaded by remember(card.id) { mutableStateOf(false) }
        val logo = data.text("logo_url").ifBlank { card.extraLogo }
        Box(contentAlignment = Alignment.BottomStart) {
            if (logo.isNotBlank()) TvMediaImage(logo, Modifier.fillMaxWidth(.65f).height(if (small) 30.dp else 58.dp),
                alignment = Alignment.BottomStart, logo = true, onLoaded = { loaded = it })
            if (!loaded) Text(data.text("title"), color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2,
                style = if (small) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleLarge)
        }
        if (!small) {
            val kind = if (data.text("media_type") == "movie") "电影" else "剧集"
            Text(listOf(kind, card.tags.joinToString(" / "), data.text("year")).filter { it.isNotEmpty() }.joinToString(" · "),
                Modifier.padding(top = 8.dp), color = Color.White, style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
    }
}
