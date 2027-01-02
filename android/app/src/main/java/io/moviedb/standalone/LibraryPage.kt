package io.moviedb.standalone

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

internal fun JSONObject.strings(key: String): List<String> = optJSONArray(key)?.let { array ->
    List(array.length()) { array.optString(it) }
}.orEmpty()

@Composable
internal fun LibraryPage(path: String, revision: Int, open: (String) -> Unit, back: () -> Unit,
                         play: (String) -> Unit, toast: (String) -> Unit, motion: TitleMotion? = null, edit: (String) -> Unit = {}) {
    if (path.startsWith(DISCOVER) || path.startsWith("/tv/charts") || path.startsWith("/tv/awards")) {
        DiscoverPage(path, revision, open, if (isTab(path)) null else back, toast)
        return
    }
    var filters by rememberSaveable { mutableStateOf("") }
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val target = if (path == "/catalog") path + filters else path
    ActivePageEffect(target, revision, retry) {
        if (failed) motion?.skeletonOpacity?.snapTo(0f)
        failed = false
        try {
            val previous = data
            data = withContext(Dispatchers.IO) {
                val next = JSONObject(nativeCall("browse", target).toString())
                if (path == "/favorites" && previous != null && next.toString() == previous.toString()) previous else next
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            android.util.Log.e("MovieDB", "片库读取失败", e)
            failed = true
        }
    }
    val page = data
    val detail = path.startsWith("/title/")
    Box(Modifier.fillMaxSize()) {
        // 详情从透明开始入场。慢查询已经显示的骨架留在下层，避免中途闪回来源页。
        if (motion != null && motion.moving && !failed) {
            DelayedSkeleton(waiting = page == null, opacity = motion.skeletonOpacity) {
                LibrarySkeleton(path, back)
                if (page == null) DetailBack(back)
            }
        }
        when {
            failed -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), Alignment.Center) {
                Button({ retry++ }) { Text("加载失败，重试") }
            }
            page == null -> if (!detail && LocalPageActive.current) LibrarySkeleton(path, back)
            detail -> key(page.text("media_id")) { TitlePage(page, open, play, toast, back, edit, requireNotNull(motion)) }
            path.startsWith("/shelves/") && page.has("shelves") -> ShelfGrid(page, open, back)
            else -> PosterLibrary(page, path, { filters = it }, open, back)
        }
        if (failed) DetailBack(back)
    }
}

@Composable
internal fun DetailBack(back: () -> Unit) {
    Box(Modifier.topSafePadding()
        .padding(start = LocalPageEdge.current - MovieLayout.touchInset, top = MovieLayout.actionTop)) {
        CircleAction("back", "返回", overImage = true, onClick = back)
    }
}

@Composable
private fun PosterLibrary(page: JSONObject, path: String, change: (String) -> Unit, open: (String) -> Unit, back: () -> Unit) {
    val cards = remember(page) { page.rows("items") }
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val ink = MaterialTheme.colorScheme.onSurface
    val options = page.optJSONObject("options")
    val filters = page.optJSONObject("filters")
    var search by rememberSaveable { mutableStateOf("") }
    var listView by rememberSaveable { mutableStateOf(false) }
    var order by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf("") }
    val results = remember(search, cards, order, type) {
        val matches = cards.filter { it.text("title").contains(search.trim(), true) &&
            (type.isEmpty() || it.text("type") == type) }
        when (order) {
            "year" -> matches.sortedByDescending { it.text("year").take(4) }
            "rating" -> matches.sortedByDescending { it.optDouble("rating", -1.0) }
            "name" -> matches.sortedBy { it.text("title").lowercase() }
            else -> matches
        }
    }
    fun resetScroll() { scope.launch { grid.scrollToItem(0) } }
    fun setFilter(key: String, value: String) {
        val builder = Uri.Builder()
        for (field in listOf("type", "genre", "year", "rating", "language", "sort")) {
            val v = if (field == key) value else filters?.text(field).orEmpty()
            if (v.isNotBlank() && v !in listOf("all", "added")) builder.appendQueryParameter(field, v)
        }
        change(builder.build().toString())
        resetScroll()
    }
    val currentSort = filters?.text("sort") ?: order
    val currentType = filters?.text("type") ?: type
    val actions = buildList {
        val choices = listOf("added" to "添加日期",
            "year" to "发行年份", "name" to "片名", "rating" to "IMDb 评分")
        choices.forEach { (key, label) ->
            add(MenuAction(label, if (currentSort.ifBlank { "added" } == key) "check" else "list",
                if (key == "added") "排序" else "") {
                if (filters != null) setFilter("sort", key) else { order = key; resetScroll() }
            })
        }
        for ((key, label) in listOf("all" to "全部类型", "movie" to "电影", "series" to "剧集")) {
            add(MenuAction(label, if (currentType.ifBlank { "all" } == key) "check" else "film",
                if (key == "all") "筛选" else "") {
                if (filters != null) setFilter("type", key) else { type = key.takeUnless { it == "all" }.orEmpty(); resetScroll() }
            })
        }
        add(MenuAction(if (listView) "海报网格" else "列表视图", if (listView) "/catalog" else "list", "切换视图") {
            listView = !listView
            resetScroll()
        })
    }
    val shelves = remember(page) { page.rows("shelves") }
    val showShelves = shelves.isNotEmpty() && search.isBlank() && !listView
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val phone = maxWidth < MovieLayout.wide
        val edge = LocalPageEdge.current
        val gap = MovieLayout.gap
        val columns = if (listView) GridCells.Fixed(1) else if (phone) GridCells.Fixed(if (maxWidth < 324.dp) 2 else 3) else GridCells.Adaptive(110.dp)
        val density = LocalDensity.current
        val secondary = !isTab(path)
        Column {
            PageHeader(page.text("title"), back = if (secondary) back else null, menu = actions,
                count = if (secondary) null else results.size,
                search = if (options == null) null else { modifier ->
                    SearchField(search, "搜索片名", modifier) { search = it; resetScroll() }
                })
            LazyVerticalGrid(columns, Modifier.fillMaxSize(), state = grid,
                contentPadding = PaddingValues(edge, 0.dp, edge, LocalListBottom.current + 16.dp),
                horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
                if (options != null || page.has("collections") || results.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(MovieLayout.controlGap)) {
                        if (options != null && filters != null) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(MovieLayout.controlGap)) {
                                val choices = linkedMapOf("type" to listOf("movie","series"), "genre" to options.strings("genres"),
                                    "year" to options.strings("years"), "rating" to (9 downTo 1).map { it.toString() },
                                    "language" to options.strings("languages"), "sort" to listOf("rating","year","name"))
                                val labels = listOf("全部类型","类别","年份","最低评分","语言","最近添加")
                                val names = mapOf("movie" to "电影", "series" to "剧集", "rating" to "评分排序",
                                    "year" to "年份排序", "name" to "片名排序")
                                choices.keys.forEachIndexed { index, key ->
                                    val value = filters.text(key).removeSuffix(".0").takeUnless { it in listOf("all","added") }.orEmpty()
                                    Box {
                                        var show by remember { mutableStateOf(false) }
                                        fun label(v: String) = names[v] ?: page.optJSONObject("genre_names")?.text(v).orEmpty().ifBlank { v.ifEmpty { labels[index] } }
                                        MovieFilter(value.isNotEmpty(), label(value), dropdown = true) { show = true }
                                        DropdownMenu(show, { show = false }) {
                                            (listOf("") + choices.getValue(key)).forEach { option ->
                                                DropdownMenuItem({ Text(label(option)) }, onClick = {
                                                    show = false
                                                    setFilter(key, option)
                                                })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (page.has("collections")) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(MovieLayout.controlGap)) {
                                MovieFilter(path == "/favorites", "全部收藏") { open("/favorites") }
                                page.rows("collections").forEach { folder ->
                                    val url = "/collection/" + folder.text("collection_id")
                                    MovieFilter(path == url, folder.text("name")) { open(url) }
                                }
                            }
                        }
                        if (results.isEmpty()) Text("没有符合条件的作品", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (showShelves) {
                    val posterWidth = with(density) {
                        val available = this@BoxWithConstraints.constraints.maxWidth - 2 * edge.roundToPx()
                        with(columns) { calculateCrossAxisCellSizes(available, gap.roundToPx()).first().toDp() }
                    }
                    shelves.forEach { shelf ->
                        item(span = { GridItemSpan(maxLineSpan) }) { ShelfRow(shelf, 0.dp, posterWidth, open) }
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("全部作品", style = MaterialTheme.typography.titleMedium)
                    }
                }
                items(results) { item ->
                    if (listView) {
                        Row(Modifier.fillMaxWidth().clickable { open(item.text("detail_url")) },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Artwork(item.text("poster"), Modifier.size(48.dp, 72.dp).clip(MaterialTheme.shapes.extraSmall))
                            Column(Modifier.weight(1f)) {
                                Text(item.text("title"), style = listTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Muted(listOf(item.text("type_label"), item.text("year")).filter(String::isNotBlank).joinToString(" · "))
                            }
                            if (item.text("rating").isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Glyph("star", ink, Modifier.size(14.dp))
                                Text(item.text("rating"), style = MaterialTheme.typography.labelMedium.tabular)
                            }
                            Glyph("next", ink.copy(.54f), Modifier.size(16.dp))
                        }
                        return@items
                    }
                    PosterCard(item.text("poster"), item.text("title"),
                        listOf(item.text("type_label"), item.text("year")).filter(String::isNotBlank).joinToString(" · "),
                        rating = item.text("rating")) { open(item.text("detail_url")) }
                }
            }
        }
    }
}
