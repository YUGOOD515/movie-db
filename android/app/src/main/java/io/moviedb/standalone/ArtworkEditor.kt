package io.moviedb.standalone

import android.net.Uri
import org.json.JSONArray
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun ArtworkEditor(page: JSONObject, actions: Actions, host: MainActivity) {
    var query by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf("全部") }
    var selected by remember { mutableStateOf<Pair<JSONObject, ArtworkKind?>?>(null) }
    val entries = remember(page) { page.rows("media_items") }
    val missing = remember(entries) { entries.count { it.optInt("missing") > 0 } }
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
    fun refreshRatings() = actions.post("/manager/ratings/refresh") { actions.open("/tasks") }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val margin = LocalPageEdge.current
        val wide = maxWidth >= MovieLayout.wide
        val gap = if (wide) MovieLayout.wideEdge else MovieLayout.gap
        val columns = when {
            maxWidth >= 1360.dp -> 4
            maxWidth >= 980.dp -> 3
            maxWidth >= 336.dp -> 2
            else -> 1
        }
        val cardWidth = (maxWidth - margin * 2 - gap * (columns - 1)) / columns
        val showCounts = (cardWidth - MovieLayout.touch) / 3 >= 26.dp + 40.dp * LocalDensity.current.fontScale
        Column {
            PageHeader("个性化", count = results.size, menu = listOfNotNull(
                if (!wide) MenuAction("刷新评分", "refresh", run = ::refreshRatings) else null,
                if (missing > 0) MenuAction("查看失效作品", "triangle-alert") { query = ""; mode = "失效"; resetScroll() } else null,
                MenuAction("清除筛选", "refresh") { mode = "全部"; query = ""; resetScroll() },
                MenuAction("任务中心", "/tasks") { actions.open("/tasks") }
            )) { modifier ->
                SearchField(query, "搜索片名、IMDb 或 TMDB 编号", modifier) { query = it; resetScroll() }
            }
            LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize(), state = grid,
                contentPadding = PaddingValues(margin, 0.dp, margin, LocalListBottom.current + 16.dp),
                horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(MovieLayout.gap)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(MovieLayout.controlGap)) {
                            listOf("全部", "电影", "剧集", "失效").forEach { label ->
                                if (label != "失效" || !wide || missing > 0 || mode == label) {
                                    MovieFilter(mode == label, if (label == "失效" && wide) "失效 $missing" else label) {
                                        mode = label; resetScroll()
                                    }
                                }
                            }
                        }
                        if (wide) TextButton(::refreshRatings, enabled = !actions.busy) {
                            Glyph("refresh", LocalContentColor.current, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("刷新评分")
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
                    fun edit(kind: ArtworkKind?) {
                        focus.clearFocus()
                        selected = entry to kind
                    }
                    if (wide) ArtworkCard(entry, showCounts, ::edit, host::exportArtwork) {
                        focus.clearFocus()
                        actions.open(entry.text("detail_url"))
                    } else Column(Modifier.clickable { edit(null) }) {
                        ArtworkPair(entry.text("backdrop_path"), entry.text("logo_path"), entry.text("poster_path"))
                        Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(entry.text("name"), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Glyph("pencil", ink.copy(.6f), Modifier.size(16.dp))
                        }
                        val meta = listOf(entry.text("type_label"), entry.text("year"),
                            if (entry.optInt("missing") > 0) "失效" else "").filter(String::isNotBlank)
                        Text(meta.joinToString(" · "), Modifier.padding(bottom = 6.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    selected?.let { (media, kind) -> ArtworkDialog(media, actions, host, initialKind = kind) { selected = null } }
}

internal enum class ArtworkKind(val group: String, val field: String, val label: String, val icon: String, val path: String) {
    Backdrop("backdrops", "landscape_poster", "背景", "image", "backdrop_path"),
    Logo("logos", "logo", "Logo", "type", "logo_path"),
    Poster("posters", "poster", "海报", "film", "poster_path")
}

@Composable
private fun ArtworkCard(entry: JSONObject, showCounts: Boolean, edit: (ArtworkKind) -> Unit,
                        export: (String) -> Unit, detail: () -> Unit) {
    val name = entry.text("name")
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val missing = entry.optInt("missing")
    val info = listOf(entry.text("type_label"), entry.text("year"), entry.text("title_id"),
        entry.text("tmdb_id").takeIf { it.isNotBlank() }?.let { "TMDB $it" }.orEmpty())
        .filter(String::isNotBlank).joinToString(" · ")
    Column {
        Column(Modifier.fillMaxWidth().clickable(onClickLabel = "查看详情", onClick = detail)
            .padding(bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Glyph("next", muted, Modifier.padding(start = 4.dp).size(16.dp))
                }
                if (missing > 0) {
                    val warning = toneColor("warning", MaterialTheme.colorScheme.background.luminance() > .5f, ink)
                    Glyph("triangle-alert", warning, Modifier.size(16.dp))
                    Text("失效 $missing", Modifier.padding(start = 4.dp), color = warning, style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(info, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        ArtworkPair(entry.text("backdrop_path"), entry.text("logo_path"), entry.text("poster_path"), edit)
        val options = entry.getJSONObject("image_options")
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ArtworkKind.entries.forEach { kind ->
                val count = options.optJSONArray(kind.group)?.length() ?: 0
                val color = if (count > 0) ink else muted
                Row(Modifier.weight(1f).heightIn(min = MovieLayout.touch).clip(MaterialTheme.shapes.small)
                    .clickable(role = Role.Button, onClickLabel = "更换《$name》${kind.label}") { edit(kind) },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Glyph(kind.icon, color, Modifier.size(16.dp))
                    Text(kind.label, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
                    if (showCounts) Text("$count", style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1)
                }
            }
            val available = ArtworkKind.entries.filter { entry.text(it.path).isNotBlank() }
            var expanded by remember { mutableStateOf(false) }
            Box {
                IconButton({ expanded = true }, enabled = available.isNotEmpty(),
                    modifier = Modifier.semantics { contentDescription = "保存《$name》原图" }) {
                    Glyph("download", LocalContentColor.current, Modifier.size(18.dp))
                }
                DropdownMenu(expanded, { expanded = false }, shape = MaterialTheme.shapes.medium,
                    containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    available.forEach { kind ->
                        DropdownMenuItem(text = { Text(if (kind == ArtworkKind.Logo) "保存 Logo 原图" else "保存${kind.label}原图") },
                            leadingIcon = { Glyph(kind.icon, ink, Modifier.size(18.dp)) },
                            onClick = { expanded = false; export(entry.text(kind.path)) })
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtworkPair(backdrop: String, logo: String, poster: String, edit: ((ArtworkKind) -> Unit)? = null) {
    val radius = MaterialTheme.shapes.small
    val tile = Modifier.clip(radius).background(MaterialTheme.colorScheme.surfaceContainerHighest)
    fun Modifier.target(kind: ArtworkKind) = if (edit == null) this else
        clickable(role = Role.Button) { edit(kind) }.semantics { contentDescription = "更换${kind.label}" }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(8f).aspectRatio(16f / 9).then(tile).target(ArtworkKind.Backdrop), contentAlignment = Alignment.Center) {
            if (backdrop.isNotBlank()) Artwork(backdrop, Modifier.fillMaxSize())
            else Glyph("image", MaterialTheme.colorScheme.onSurface.copy(.45f))
            if (logo.isNotBlank()) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().fillMaxHeight(.5f)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.68f)))))
                Artwork(logo, Modifier.align(Alignment.BottomStart).fillMaxWidth(.48f).fillMaxHeight(.36f)
                    .target(ArtworkKind.Logo).padding(start = 10.dp, bottom = 8.dp), true, Alignment.BottomStart)
            }
        }
        Box(Modifier.weight(3f).aspectRatio(2f / 3).then(tile).target(ArtworkKind.Poster), contentAlignment = Alignment.Center) {
            if (poster.isBlank()) Glyph("image", MaterialTheme.colorScheme.onSurface.copy(.45f))
            else Artwork(poster, Modifier.fillMaxSize())
        }
    }
}

@Composable
internal fun ArtworkDialog(media: JSONObject, actions: Actions, host: MainActivity, fromDetail: Boolean = false,
                           initialKind: ArtworkKind? = null, close: () -> Unit) {
    val selected = media.text("media_id")
    val choices = remember { mutableStateMapOf<String, Int>() }
    var removal by remember { mutableStateOf<JSONObject?>(null) }
    val options = remember(media) {
        ArtworkKind.entries.associateWith { media.getJSONObject("image_options").rows(it.group) }
    }
    var kind by remember { mutableStateOf(initialKind ?: options.keys.firstOrNull { options.getValue(it).isNotEmpty() } ?: ArtworkKind.Backdrop) }
    fun current(type: ArtworkKind) = options.getValue(type).find {
        it.optInt("image_position") == (choices[type.field] ?: 1)
    }?.text("local_path").orEmpty()
    val ink = MaterialTheme.colorScheme.onSurface
    Dialog(onDismissRequest = { if (!actions.busy) close() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(14.dp).widthIn(max = 600.dp).fillMaxWidth().heightIn(max = 700.dp),
            shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(media.text("name"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (choices.isNotEmpty()) {
                        Glyph("pencil", ink.copy(.72f), Modifier.size(14.dp))
                        Text("未保存", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodySmall, color = ink.copy(.72f))
                    }
                    IconButton(close, enabled = !actions.busy, modifier = Modifier.semantics { contentDescription = "关闭编辑" }) {
                        Glyph("close", ink)
                    }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ArtworkPair(current(ArtworkKind.Backdrop), current(ArtworkKind.Logo), current(ArtworkKind.Poster)) { kind = it }
                    Row(Modifier.fillMaxWidth().clip(CircleShape).background(ink.copy(.07f)).padding(4.dp)) {
                        ArtworkKind.entries.forEach { type ->
                            val color = if (kind == type) MaterialTheme.colorScheme.surface else ink
                            Row(Modifier.weight(1f).heightIn(min = 40.dp).clip(CircleShape)
                                .background(if (type == kind) ink else Color.Transparent)
                                .selectable(type == kind, role = Role.Tab) { kind = type },
                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically) {
                                Glyph(type.icon, color, Modifier.size(16.dp))
                                Text(type.label, color = color, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            }
                        }
                    }
                    val images = options.getValue(kind)
                    if (images.isEmpty()) Box(Modifier.height(138.dp), contentAlignment = Alignment.CenterStart) {
                        Muted("暂无可选${kind.label}")
                    }
                    else BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val poster = kind == ArtworkKind.Poster
                        val fitFive = maxWidth >= 540.dp && images.size in 4..5
                        val thumb = when {
                            poster -> 92.dp
                            fitFive -> (maxWidth - 10.dp * (images.size - 1)) / images.size
                            else -> 158.dp
                        }
                        val scroll = key(kind) { rememberLazyListState() }
                        LazyRow(Modifier.height(138.dp), state = scroll, verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(images) { image ->
                                val pos = image.optInt("image_position")
                                val active = pos == (choices[kind.field] ?: 1)
                                val radius = MaterialTheme.shapes.small
                                Box(Modifier.width(thumb)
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
                    TextButton({ host.exportArtwork(current(kind)) }, enabled = current(kind).isNotBlank()) {
                        Glyph("download", LocalContentColor.current, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("保存原图")
                    }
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
