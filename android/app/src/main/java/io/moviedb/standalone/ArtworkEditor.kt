package io.moviedb.standalone

import android.net.Uri
import org.json.JSONArray
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun ArtworkEditor(page: JSONObject, actions: Actions, host: MainActivity) {
    var query by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf("全部") }
    var selected by remember { mutableStateOf<JSONObject?>(null) }
    val entries = remember(page) { page.rows("media_items") }
    val results = remember(entries, mode, query) {
        val term = query.trim()
        entries.filter { entry ->
            (mode == "全部" || entry.text("type_label") == mode || mode == "失效" && entry.optInt("missing") > 0) &&
                (term.isEmpty() || listOf("name", "original_name", "title_id", "tmdb_id").any {
                    entry.text(it).contains(term, ignoreCase = true)
                })
        }
    }
    val focus = LocalFocusManager.current
    val ink = MaterialTheme.colorScheme.onSurface
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    fun resetScroll() { scope.launch { grid.scrollToItem(0) } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 740.dp
        val showCount = maxWidth >= 360.dp
        val gap = if (wide) 20.dp else 12.dp
        val margin = if (wide) 26.dp else 16.dp
        val columns = when {
            maxWidth >= 1240.dp -> 4
            maxWidth >= 900.dp -> 3
            maxWidth >= 336.dp -> 2
            else -> 1
        }
        LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize(), state = grid,
            contentPadding = PaddingValues(margin, 8.dp, margin, LocalListBottom.current + 16.dp),
            horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                @Composable fun search(modifier: Modifier) {
                    OutlinedTextField(query, { query = it; resetScroll() }, modifier, singleLine = true,
                        placeholder = { Text("搜索片名、IMDb 或 TMDB 编号", fontSize = 14.sp) },
                        leadingIcon = { Glyph("search", ink.copy(.65f)) },
                        trailingIcon = if (query.isBlank()) null else { {
                            IconButton({ query = ""; resetScroll() }, Modifier.semantics { contentDescription = "清空搜索" }) {
                                Glyph("close", ink)
                            }
                        } }, shape = RoundedCornerShape(17.dp))
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val leading = (LocalTopLeadingSpace.current - margin).coerceAtLeast(0.dp)
                        if (leading > 0.dp) Spacer(Modifier.width(leading))
                        Text("个性化", fontSize = if (wide) 22.sp else 21.sp, fontWeight = FontWeight.Bold)
                        if (showCount) Muted("${results.size} 部作品")
                        Spacer(Modifier.weight(1f))
                        if (wide) search(Modifier.width(330.dp))
                        MenuButton(actions = listOf(
                            MenuAction("刷新评分", "star") { actions.post("/manager/ratings/refresh") { actions.open("/tasks") } },
                            MenuAction("查看失效作品", "folder") { query = ""; mode = "失效"; resetScroll() },
                            MenuAction("清除筛选", "refresh") { mode = "全部"; query = ""; resetScroll() },
                            MenuAction("任务中心", "/tasks") { actions.open("/tasks") }
                        ))
                    }
                    if (!wide) search(Modifier.fillMaxWidth())
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("全部", "电影", "剧集", "失效").forEach { label ->
                            FilterChip(mode == label, { mode = label; resetScroll() }, { Text(label) }, shape = CircleShape)
                        }
                    }
                }
            }
            if (results.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                    if (entries.isEmpty()) TextButton({ actions.open(SOURCES) }) { Text("前往元数据添加作品") }
                    else Muted("没有匹配的作品")
                }
            }
            items(results, key = { it.text("media_id") }) { entry ->
                Column(Modifier.clip(RoundedCornerShape(16.dp)).clickable {
                    focus.clearFocus()
                    selected = entry
                }) {
                    ArtworkPair(entry.text("backdrop_path"), entry.text("logo_path"), entry.text("poster_path"))
                    Row(Modifier.padding(top = 9.dp, start = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.text("name"), Modifier.weight(1f), fontSize = if (wide) 15.sp else 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Glyph("pencil", ink.copy(.6f), Modifier.size(16.dp))
                    }
                    val meta = listOf(entry.text("type_label"), entry.text("year"),
                        if (entry.optInt("missing") > 0) "失效" else "").filter(String::isNotBlank)
                    Text(meta.joinToString(" · "), Modifier.padding(start = 2.dp, bottom = 6.dp),
                        fontSize = 13.sp, color = ink.copy(.62f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    selected?.let { media -> ArtworkDialog(media, actions, host) { selected = null } }
}

@Composable
private fun ArtworkPair(backdrop: String, logo: String, poster: String) {
    val radius = RoundedCornerShape(13.dp)
    val tile = Modifier.clip(radius).background(Color(0xff292a2d))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.weight(8f).aspectRatio(16f / 9).then(tile), contentAlignment = Alignment.Center) {
            Artwork(backdrop.ifBlank { poster }, Modifier.fillMaxSize())
            if (logo.isNotBlank()) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(.24f)))
                Artwork(logo, Modifier.fillMaxSize(.64f), true)
            } else if (backdrop.isBlank() && poster.isBlank()) Glyph("image", Color.White.copy(.5f))
        }
        Box(Modifier.weight(3f).aspectRatio(2f / 3).then(tile), contentAlignment = Alignment.Center) {
            if (poster.isBlank()) Glyph("image", Color.White.copy(.5f))
            else Artwork(poster, Modifier.fillMaxSize())
        }
    }
}

private enum class ArtworkKind(val group: String, val field: String, val label: String) {
    Backdrop("backdrops", "landscape_poster", "背景"),
    Logo("logos", "logo", "标志"),
    Poster("posters", "poster", "海报")
}

@Composable
internal fun ArtworkDialog(media: JSONObject, actions: Actions, host: MainActivity, fromDetail: Boolean = false, close: () -> Unit) {
    val selected = media.text("media_id")
    val choices = remember { mutableStateMapOf<String, Int>() }
    var removal by remember { mutableStateOf<JSONObject?>(null) }
    val options = remember(media) {
        ArtworkKind.entries.associateWith { media.getJSONObject("image_options").rows(it.group) }
    }
    var kind by remember { mutableStateOf(options.keys.firstOrNull { options.getValue(it).isNotEmpty() } ?: ArtworkKind.Backdrop) }
    fun current(type: ArtworkKind) = options.getValue(type).find {
        it.optInt("image_position") == (choices[type.field] ?: 1)
    }?.text("local_path").orEmpty()
    val ink = MaterialTheme.colorScheme.onSurface
    Dialog(onDismissRequest = { if (!actions.busy) close() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(14.dp).widthIn(max = 600.dp).fillMaxWidth().heightIn(max = 700.dp),
            shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(media.text("name"), Modifier.weight(1f), fontSize = 21.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(close, enabled = !actions.busy, modifier = Modifier.semantics { contentDescription = "关闭编辑" }) {
                        Glyph("close", ink)
                    }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ArtworkPair(current(ArtworkKind.Backdrop), current(ArtworkKind.Logo), current(ArtworkKind.Poster))
                    Row(Modifier.fillMaxWidth().clip(CircleShape).background(ink.copy(.07f)).padding(4.dp)) {
                        ArtworkKind.entries.forEach { type ->
                            Box(Modifier.weight(1f).height(40.dp).clip(CircleShape)
                                .background(if (type == kind) ink else Color.Transparent)
                                .selectable(type == kind, role = Role.Tab) { kind = type }, Alignment.Center) {
                                Text(type.label, color = if (kind == type) MaterialTheme.colorScheme.surface else ink,
                                    fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                    val images = options.getValue(kind)
                    if (images.isEmpty()) Box(Modifier.height(138.dp), contentAlignment = Alignment.CenterStart) {
                        Muted("暂无可选${kind.label}")
                    }
                    else key(kind) {
                        LazyRow(Modifier.height(138.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(images) { image ->
                                val pos = image.optInt("image_position")
                                val active = pos == (choices[kind.field] ?: 1)
                                val radius = RoundedCornerShape(12.dp)
                                val poster = kind == ArtworkKind.Poster
                                Box(Modifier.width(if (poster) 92.dp else 158.dp)
                                    .aspectRatio(if (poster) 2f/3 else 16f/9).clip(radius)
                                    .background(if (kind == ArtworkKind.Logo) Color(0xff77787a) else Color(0xff343538))
                                    .semantics { contentDescription = "${kind.label} $pos" }
                                    .selectable(active, enabled = !actions.busy, role = Role.RadioButton) {
                                        if (pos == 1) choices.remove(kind.field) else choices[kind.field] = pos
                                    }) {
                                    Artwork(image.text("local_path"), Modifier.fillMaxSize()
                                        .padding(if (kind == ArtworkKind.Logo) 8.dp else 0.dp), kind == ArtworkKind.Logo)
                                    if (active) {
                                        Box(Modifier.matchParentSize().border(2.dp, ink, radius))
                                        Glyph("check", Color.Black, Modifier.align(Alignment.TopEnd).padding(6.dp)
                                            .background(Color.White, CircleShape).padding(3.dp).size(15.dp))
                                    }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        if (!fromDetail) TextButton({ close(); actions.open(media.text("detail_url")) }, enabled = !actions.busy) { Text("查看详情") }
                        TextButton({ actions.run { removal = JSONObject(nativeCall("removal_preview", selected).toString()) } }) {
                            Text("从媒体库移除", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                HorizontalDivider(color = ink.copy(.1f))
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ host.exportArtwork(current(kind)) }, enabled = current(kind).isNotBlank()) { Text("保存原图") }
                    Button({ actions.run {
                        nativeCall("choose_artwork", selected, JSONObject(choices).toString())
                        close()
                        actions.refresh()
                        actions.toast("已保存图片")
                    } }, enabled = choices.isNotEmpty() && !actions.busy) { Text("保存选择") }
                }
            }
        }
    }
    removal?.let { plan ->
        val episodes = plan.optInt("episodes").takeIf { it > 0 }?.let { "共 $it 集，" }.orEmpty()
        Confirm(plan.text("confirm_label"), "《${plan.text("name")}》$episodes" +
            "将移除 ${plan.optInt("files")} 个文件关联、${plan.optInt("history")} 条播放记录、${plan.optInt("images")} 张本地图片和相关收藏。不会删除网盘原文件。此操作无法撤销。",
            { removal = null }) {
            removal = null
            actions.post("/title/$selected/deletion", json("token" to plan.text("token"))) {
                close(); if (fromDetail) actions.back() else actions.refresh(); actions.toast(it.text("message"))
            }
        }
    }
}

@Composable
internal fun TaskList(page: JSONObject, actions: Actions) {
    var taskId by rememberSaveable { mutableStateOf("") }
    if (taskId.isNotEmpty()) {
        var detail by remember(taskId) { mutableStateOf<JSONObject?>(null) }
        LaunchedEffect(taskId, page) {
            try { detail = actions.api.request("/manager/tasks/detail?id=" + Uri.encode(taskId)) }
            catch (e: Exception) {
                if (e is CancellationException) throw e
                actions.toast(if (e is ServiceError) e.message.orEmpty() else "无法读取关联详情")
                taskId = ""
            }
        }
        val info = detail
        Pane(info?.text("name") ?: "关联详情", { taskId = "" }) {
            if (info == null) { item { LinearProgressIndicator() }; return@Pane }
            item { Block(info.text("state_text")) {
                Muted(info.text("meta"))
                val labels = mapOf("done" to "已完成", "active" to "进行中", "pending" to "等待中", "failed" to "失败")
                for (row in info.rows("steps") + info.rows("enrich")) {
                    Row {
                        Text(row.text("label"), Modifier.weight(1f))
                        Muted(row.text("text").ifBlank { listOfNotNull(labels[row.text("state")],
                            row.text("count").takeIf { it.isNotEmpty() }).joinToString("  ") })
                    }
                }
                if (info.text("outcome").isNotEmpty()) Text(info.text("outcome"))
                info.strings("issues").forEach { Muted(it) }
                if (info.text("title_url").isNotBlank()) Link("打开作品") { actions.open(info.text("title_url")) }
            } }
            items(info.rows("files")) { file ->
                Column {
                    Text(listOf(file.text("position"), file.text("name")).filter(String::isNotBlank).joinToString("   "))
                    Muted(file.text("detail"))
                    if (file.text("state") == "failed" && info.text("state") in listOf("failed", "partial")) {
                        TextButton({ actions.post("/manager/association/jobs", json("action" to "retry",
                            "ids" to JSONArray().put(file.get("job_id")), "indexes" to JSONArray().put(file.getInt("index")))) }) {
                            Text("重试此文件")
                        }
                    }
                }
            }
        }
        return
    }
    val tasks = page.rows("tasks")
    val states = mapOf("running" to "进行中", "queued" to "排队中", "waiting" to "等待中",
        "failed" to "失败", "partial" to "部分完成", "complete" to "已完成", "cancelled" to "已取消")
    Pane("任务中心", actions.back) {
        if (tasks.isEmpty()) item { Muted("当前没有任务") }
        items(tasks) { task ->
            Block(task.text("name")) {
                val total = task.optInt("total")
                val done = task.optInt("done")
                Muted(states.getOrDefault(task.text("state"), "准备中") + if (total > 0) "   $done / $total" else "")
                if (total > 0) LinearProgressIndicator({ done.toFloat() / total }, Modifier.fillMaxWidth())
                task.rows("stages").forEach { Muted(it.text("name") + "   " + it.text("done") + " / " + it.text("total")) }
                if (task.text("detail").isNotBlank()) Muted(task.text("detail"))
                if (task.text("kind") == "import") Link("关联详情") { taskId = task.text("id") }
                task.rows("issues").forEach { Muted(it.text("reason")) }
                Row {
                    for ((key,label) in mapOf("retry" to "重试", "cancel" to "取消")) {
                        val ids = task.optJSONArray(key + "_ids") ?: continue
                        if (ids.length() > 0) TextButton({
                            if (ids.optString(0) == "scan") actions.post("/manager/discovery", json("action" to "cancel"))
                            else actions.post("/manager/association/jobs", json("action" to key, "ids" to ids))
                        }) { Text(label) }
                    }
                }
            }
        }
    }
}
