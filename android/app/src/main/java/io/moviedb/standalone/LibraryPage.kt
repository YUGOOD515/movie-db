package io.moviedb.standalone

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONObject

internal fun JSONObject.strings(key: String): List<String> = optJSONArray(key)?.let { array ->
    List(array.length()) { array.optString(it) }
}.orEmpty()

@Composable
internal fun LibraryPage(path: String, revision: Int, open: (String) -> Unit, back: () -> Unit,
                         play: (String) -> Unit, toast: (String) -> Unit, edit: (String) -> Unit = {}) {
    var filters by rememberSaveable { mutableStateOf("") }
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val target = if (path == "/catalog") path + filters else path
    LaunchedEffect(target, revision, retry) {
        failed = false
        try {
            data = withContext(Dispatchers.IO) { JSONObject(nativeCall("browse", target).toString()) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            android.util.Log.e("MovieDB", "片库读取失败", e)
            failed = true
        }
    }
    val page = data
    val detail = path.startsWith("/title/")
    Box(Modifier.fillMaxSize()) {
        when {
            failed -> Button({ retry++ }, Modifier.align(Alignment.Center)) { Text("加载失败，重试") }
            page == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            detail -> key(page.text("media_id")) { TitlePage(page, play, toast, back, edit) }
            path.startsWith("/shelves/") && page.has("shelves") -> ShelfGrid(page, open, back)
            else -> PosterLibrary(page, path, { filters = it }, open, back)
        }
        if (failed || (detail && page == null)) DetailBack(back)
    }
}

@Composable
internal fun DetailBack(back: () -> Unit) {
    Surface(onClick = back, shape = CircleShape, color = Color.Black.copy(.56f),
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            .padding(horizontal = 16.dp, vertical = 10.dp).size(44.dp).semantics { contentDescription = "返回" }) {
        Box(contentAlignment = Alignment.Center) { Glyph("back", Color.White) }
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
        val choices = listOf("added" to (if (path == "/top") "默认排序" else "添加日期"),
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
        val phone = maxWidth < 600.dp
        val edge = 20.dp
        val gap = 12.dp
        val columns = if (listView) GridCells.Fixed(1) else if (phone) GridCells.Fixed(if (maxWidth < 324.dp) 2 else 3) else GridCells.Adaptive(110.dp)
        val secondary = !isTab(path)
        LazyVerticalGrid(columns, Modifier.fillMaxSize(), state = grid,
            contentPadding = PaddingValues(edge, 8.dp, edge, LocalListBottom.current + 16.dp),
            horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(if (listView) 10.dp else 16.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                @Composable fun searchField(modifier: Modifier) {
                    OutlinedTextField(search, { search = it; resetScroll() }, modifier, singleLine = true,
                        leadingIcon = { Glyph("search", ink.copy(.65f)) }, shape = CircleShape,
                        placeholder = { Text("搜索片名", fontSize = 14.sp) })
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (secondary) {
                        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                            IconButton(back, Modifier.align(Alignment.CenterStart).semantics { contentDescription = "返回" },
                                colors = IconButtonDefaults.iconButtonColors(containerColor = ink.copy(.09f))) {
                                Glyph("back", ink)
                            }
                            Text(page.text("title"), Modifier.padding(horizontal = 72.dp), fontSize = if (phone) 17.sp else 21.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            MenuButton(Modifier.align(Alignment.CenterEnd), actions = actions)
                        }
                    } else Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        val leading = (LocalTopLeadingSpace.current - edge).coerceAtLeast(0.dp)
                        if (leading > 0.dp) Spacer(Modifier.width(leading))
                        Text(page.text("title"), Modifier.weight(1f), fontSize = 20.sp,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${results.size} 部作品", color = ink.copy(.62f), fontSize = 13.sp)
                        if (!phone && options != null) searchField(Modifier.padding(start = 14.dp).width(272.dp))
                        MenuButton(Modifier.padding(start = 10.dp), actions = actions)
                    }
                    if (options != null && filters != null) {
                        if (phone) searchField(Modifier.fillMaxWidth())
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                    FilterChip(value.isNotEmpty(), { show = true }, { Text(label(value) + "  ▾") }, shape = CircleShape)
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
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(path == "/favorites", { open("/favorites") }, { Text("全部收藏") }, shape = CircleShape)
                            page.rows("collections").forEach { folder ->
                                val url = "/collection/" + folder.text("collection_id")
                                FilterChip(path == url, { open(url) }, { Text(folder.text("name")) }, shape = CircleShape)
                            }
                        }
                    }
                    if (results.isEmpty()) Text("没有符合条件的作品", color = ink.copy(.62f))
                }
            }
            if (showShelves) {
                shelves.forEach { shelf ->
                    item(span = { GridItemSpan(maxLineSpan) }) { ShelfRow(shelf, 0.dp, open) }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("全部作品", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
            }
            items(results) { item ->
                if (listView) {
                    Row(Modifier.fillMaxWidth().clickable { open(item.text("detail_url")) },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Artwork(item.text("poster"), Modifier.size(48.dp, 72.dp).clip(RoundedCornerShape(7.dp)))
                        Column(Modifier.weight(1f)) {
                            Text(item.text("title"), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Muted(listOf(item.text("type_label"), item.text("year")).filter(String::isNotBlank).joinToString(" · "))
                        }
                        if (item.text("rating").isNotBlank()) Text("★ " + item.text("rating"), fontSize = 13.sp)
                        Glyph("next", ink.copy(.54f), Modifier.size(16.dp))
                    }
                    return@items
                }
                Column(Modifier.clickable { open(item.text("detail_url")) }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(2f/3).clip(RoundedCornerShape(if (phone) 12.dp else 14.dp)).background(ink.copy(.08f)),
                        contentAlignment = Alignment.Center) {
                        Glyph(HOME, ink.copy(.3f))
                        Artwork(item.text("poster"), Modifier.fillMaxSize())
                        val rating = item.text("rating")
                        if (rating.isNotBlank()) {
                            Text(rating, Modifier.align(Alignment.BottomEnd)
                                .background(Color.Black.copy(.64f), RoundedCornerShape(topStart = 10.dp))
                                .padding(horizontal = 7.dp, vertical = 3.dp).semantics { contentDescription = "IMDb $rating" },
                                color = Color.White, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Text(item.text("title"), Modifier.padding(top = 7.dp), fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOf(item.text("type_label"), item.text("year")).filter(String::isNotBlank).joinToString(" · "),
                        fontSize = 12.sp, lineHeight = 17.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = ink.copy(.66f))
                }
            }
        }
    }
}
