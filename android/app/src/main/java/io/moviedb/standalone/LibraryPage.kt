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
                         play: (String) -> Unit, toast: (String) -> Unit) {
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
            detail -> key(page.text("media_id")) { TitlePage(page, play, toast, back) }
            else -> PosterLibrary(page, path, { filters = it }, open)
        }
        if (failed || (detail && page == null)) DetailBack(back)
    }
}

@Composable
internal fun DetailBack(back: () -> Unit) {
    Surface(onClick = back, shape = CircleShape, color = Color.Black.copy(.56f),
        modifier = Modifier.padding(14.dp).size(48.dp).semantics { contentDescription = "返回" }) {
        Box(contentAlignment = Alignment.Center) { Glyph("back", Color.White) }
    }
}

@Composable
private fun PosterLibrary(page: JSONObject, path: String, change: (String) -> Unit, open: (String) -> Unit) {
    val cards = remember(page) { page.rows("items") }
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val ink = MaterialTheme.colorScheme.onSurface
    val options = page.optJSONObject("options")
    val filters = page.optJSONObject("filters")
    var search by rememberSaveable { mutableStateOf("") }
    val results = remember(search, cards) { cards.filter { it.text("title").contains(search.trim(), true) } }
    LazyVerticalGrid(GridCells.Adaptive(142.dp), Modifier.fillMaxSize(), state = grid,
        contentPadding = PaddingValues(18.dp), horizontalArrangement = Arrangement.spacedBy(15.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(page.text("title"), Modifier.weight(1f), fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    Text("${results.size} 部作品", color = ink.copy(.62f))
                }
                if (options != null && filters != null) {
                    OutlinedTextField(search, { search = it; scope.launch { grid.scrollToItem(0) } },
                        Modifier.fillMaxWidth(), singleLine = true, shape = CircleShape, placeholder = { Text("搜索片名") })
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
                                fun label(v: String) = names[v] ?: v.ifEmpty { labels[index] }
                                FilterChip(value.isNotEmpty(), { show = true }, { Text(label(value) + "  ▾") }, shape = CircleShape)
                                DropdownMenu(show, { show = false }) {
                                    (listOf("") + choices.getValue(key)).forEach { option ->
                                        DropdownMenuItem({ Text(label(option)) }, onClick = {
                                            show = false
                                            val builder = Uri.Builder()
                                            choices.keys.forEach { field ->
                                                val v = if (field == key) option else filters.text(field)
                                                if (v.isNotBlank()) builder.appendQueryParameter(field, v)
                                            }
                                            change(builder.build().toString())
                                            scope.launch { grid.scrollToItem(0) }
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
        items(results) { item ->
            Column(Modifier.clip(RoundedCornerShape(14.dp)).clickable { open(item.text("detail_url")) }) {
                Box(Modifier.fillMaxWidth().aspectRatio(2f/3).clip(RoundedCornerShape(14.dp)).background(ink.copy(.08f)),
                    contentAlignment = Alignment.Center) {
                    Glyph(HOME, ink.copy(.3f))
                    Artwork(item.text("poster"), Modifier.fillMaxSize())
                }
                Text(item.text("title"), Modifier.padding(top = 9.dp), fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOf(item.text("year"), item.text("rating").let { if (it.isEmpty()) "" else "★ $it" })
                    .filter { it.isNotBlank() }.joinToString("  ·  "), fontSize = 13.sp, color = ink.copy(.66f))
            }
        }
    }
}
