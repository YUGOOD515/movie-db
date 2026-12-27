package io.moviedb.standalone

import android.net.Uri
import org.json.JSONArray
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun ArtworkEditor(page: JSONObject, actions: Actions, host: MainActivity) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf("全部") }
    val entries = remember(page) { page.rows("media_items") }
    val media = entries.find { it.text("media_id") == selected }
    if (media == null) {
        Pane("个性化") {
            item {
                Input("搜索片名或原名", query) { query = it }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("全部","电影","剧集","失效").forEach { label ->
                        FilterChip(mode == label, { mode = label }, { Text(label) }, shape = CircleShape)
                    }
                    TextButton({ actions.post("/manager/ratings/refresh") { actions.open("/tasks") } }) { Text("刷新评分") }
                }
            }
            items(entries.filter { (mode == "全部" || it.text("type_label") == mode || mode == "失效" && it.optInt("missing") > 0) &&
                (it.text("name") + it.text("original_name")).contains(query.trim(), true) }) { entry ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { selected = entry.text("media_id") },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                    Box(Modifier.width(132.dp).aspectRatio(16f/9).clip(RoundedCornerShape(14.dp)).background(Color.Black)) {
                        Artwork(entry.text("backdrop_path").ifBlank { entry.text("poster_path") }, Modifier.fillMaxSize())
                        Box(Modifier.matchParentSize().background(Color.Black.copy(.27f)))
                        Artwork(entry.text("logo_path"), Modifier.align(Alignment.Center).fillMaxSize(.7f), true)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(entry.text("name"), fontWeight = FontWeight.Bold)
                        Muted(entry.text("year") + "  ·  " + entry.text("type_label"))
                    }
                    Glyph("next", MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        return
    }
    val choices = remember(media) { mutableStateMapOf<String,Int>() }
    var removal by remember { mutableStateOf<JSONObject?>(null) }
    val options = media.getJSONObject("image_options")
    fun current(group: String, field: String) = options.rows(group).find {
        it.optInt("image_position") == (choices[field] ?: 1)
    }?.text("local_path").orEmpty()
    Pane(media.text("name"), { selected = "" }) {
        item {
            Box(Modifier.fillMaxWidth().aspectRatio(2.4f).clip(RoundedCornerShape(20.dp)).background(Color.Black)) {
                Artwork(current("backdrops","landscape_poster"), Modifier.fillMaxSize())
                Box(Modifier.matchParentSize().background(Color.Black.copy(.26f)))
                Artwork(current("logos","logo"), Modifier.align(Alignment.Center).fillMaxSize(.56f), true)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ actions.open(media.text("detail_url")) }) { Text("查看详情") }
                Spacer(Modifier.weight(1f))
                Button({ actions.run {
                    nativeCall("choose_artwork", selected, JSONObject(choices).toString())
                    actions.refresh(); actions.toast("已保存图片")
                } }, enabled = choices.isNotEmpty()) { Text("保存选择") }
            }
        }
        for ((group, field, title) in listOf(Triple("backdrops","landscape_poster","横版背景"),
            Triple("logos","logo","作品标志"), Triple("posters","poster","海报"))) {
            val images = options.rows(group)
            if (images.isEmpty()) continue
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    TextButton({ host.exportArtwork(current(group, field)) }) { Text("保存原图") }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(images) { image ->
                        val pos = image.optInt("image_position")
                        val active = pos == (choices[field] ?: 1)
                        val radius = RoundedCornerShape(14.dp)
                        Box(Modifier.width(if (group == "posters") 116.dp else 186.dp)
                            .aspectRatio(if (group == "posters") 2f/3 else 16f/9).clip(radius)
                            .background(Color(0xff25262a)).clickable { choices[field] = pos }) {
                            Artwork(image.text("local_path"), Modifier.fillMaxSize(), field == "logo")
                            if (active) Box(Modifier.matchParentSize().border(3.dp, MaterialTheme.colorScheme.onSurface, radius))
                        }
                    }
                }
            }
        }
        item { TextButton({ actions.run { removal = JSONObject(nativeCall("removal_preview", selected).toString()) } }) {
            Text("从媒体库移除", color = MaterialTheme.colorScheme.error)
        } }
    }
    removal?.let { plan ->
        val episodes = plan.optInt("episodes").takeIf { it > 0 }?.let { "共 $it 集，" }.orEmpty()
        Confirm(plan.text("confirm_label"), "《${plan.text("name")}》$episodes" +
            "将移除 ${plan.optInt("files")} 个文件关联、${plan.optInt("history")} 条播放记录、${plan.optInt("images")} 张本地图片和相关收藏。不会删除网盘原文件。此操作无法撤销。",
            { removal = null }) {
            removal = null
            actions.post("/title/$selected/deletion", json("token" to plan.text("token"))) {
                selected = ""; actions.refresh(); actions.toast(it.text("message"))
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
    Pane("任务中心") {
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
