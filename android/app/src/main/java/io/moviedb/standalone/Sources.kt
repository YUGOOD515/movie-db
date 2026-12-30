package io.moviedb.standalone

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

private const val DISCOVERY = "/manager/discovery"
private const val JOBS = "/manager/association/jobs"
private const val DRIVES = "/manager/drives/"
private val associationFilters = listOf("ready" to "可确认", "review" to "待核对", "unknown" to "未识别", "linked" to "已关联")
private val imdbId = Regex("tt[0-9]+")

private fun Exception.feedback(): String {
    if (this is CancellationException) throw this
    return if (this is ServiceError) message.orEmpty() else "请求失败，请检查网络后重试。"
}

// Keep requests local to the editor. A late response must not dismiss the next screen.
private class SourceForm(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
    var error by mutableStateOf("")
    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try { block() } catch (e: Exception) { error = e.feedback() }
            finally { busy = false }
        }
    }
}

@Composable
private fun sourceForm(): SourceForm {
    val scope = rememberCoroutineScope()
    return remember(scope) { SourceForm(scope) }
}

@Composable
private fun Feedback(form: SourceForm) {
    if (form.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (form.error.isNotEmpty()) Text(form.error, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun Options(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically, content = content)
}

private fun JSONObject.displayTitle() = listOf(text("name"), text("year"),
    if (text("media_type") == "tv") "剧集" else "电影").filter(String::isNotBlank).joinToString(" · ")

private fun matchesSource(path: String, source: String, drives: List<JSONObject>): Boolean {
    if (source == "/") return true
    if (source != "*") return path == source || path.startsWith("$source/")
    val mount = path.removePrefix("/").substringBefore('/')
    val owner = drives.find { it.text("mount") == mount }
    return owner == null || owner.text("provider") == "*"
}

private data class SourceRecord(val data: JSONObject, val files: List<JSONObject>) {
    val path = data.text("path")
    val recognition = data.optJSONObject("recognition")
    val title = recognition?.optJSONObject("title")
    val groupId = title?.text("title_id").orEmpty().ifBlank { path }
    val state = recognition?.text("status")?.takeIf { it == "ready" || it == "review" } ?: "unknown"
}

@Composable
private fun DriveDetails(drive: JSONObject, roots: List<JSONObject>, actions: Actions,
                         back: () -> Unit, edit: () -> Unit, add: () -> Unit,
                         remove: (String) -> Unit, select: (String) -> Unit) {
    val path = drive.text("source_path")
    val route = DRIVES + Uri.encode(drive.text("mount")) + "/"
    val enabled = drive.optBoolean("enabled")
    val delegated = drive.optBoolean("delegated")
    var removing by remember { mutableStateOf(false) }
    fun update(action: String) = actions.post(route + action)
    val menu = buildList {
        add(MenuAction(if (enabled) "停用" else "启用", "plug") { update("toggle") })
        if (delegated || drive.optBoolean("can_delegate")) add(MenuAction(
            if (delegated) "改回由本网盘提供" else "改由透传提供", "network"
        ) { update(if (delegated) "reclaim" else "delegate") })
        add(MenuAction("移除网盘", "trash-2") { removing = true })
    }
    Pane(drive.text("display_name"), back, menu) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                DriveLogo(drive, 46.dp)
                Column(Modifier.weight(1f)) {
                    Text(drive.text("status_text"), style = listTitleStyle,
                        color = if (drive.optBoolean("has_problem")) MaterialTheme.colorScheme.error else LocalContentColor.current)
                    Muted(drive.text("summary").substringAfter(" · ", drive.text("label")))
                }
                TextButton({ actions.run {
                    try { actions.toast(actions.api.request(route + "test", JSONObject()).text("status")) }
                    finally { actions.refresh() }
                } }, enabled = !actions.busy) { Text("检测") }
            }
            drive.strings("status_notes").forEach { Muted(it) }
        }
        item { Block("扫描目录", "folder") {
            if (roots.isEmpty()) Muted("还没有选择扫描目录")
            roots.forEach { root ->
                val target = root.text("path")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        Link(target.substringAfterLast('/'), target) { select(target) }
                    }
                    if (root.optBoolean("auto")) Muted("自动识别")
                    else TextButton({ remove(target) }, enabled = !actions.busy) { Text("移除") }
                }
            }
            Options {
                Button(add, enabled = enabled && !delegated && !actions.busy) {
                    Glyph("plus", LocalContentColor.current)
                    Text("添加目录")
                }
                TextButton({ select(path) }) { Text("查看关联") }
            }
        } }
        item { Link("连接设置", leading = { Glyph("/settings", LocalContentColor.current) }, action = edit) }
    }
    if (removing) Confirm("移除 ${drive.text("display_name")}？", "只清除本机连接配置，不删除网盘文件。",
        { removing = false }) {
        removing = false
        actions.post(route + "delete") { actions.refresh(); back() }
    }
}

private fun owner(path: String, drives: List<JSONObject>): JSONObject? {
    val direct = drives.firstOrNull { it.text("mount") == path.removePrefix("/").substringBefore('/') }
    if (direct != null && direct.text("provider") != "*") return direct
    return drives.firstOrNull { it.text("source_path") == "*" } ?: direct
}

private fun SourceRecord.issue(): String {
    val result = recognition ?: return ""
    return result.strings("issues").firstOrNull() ?: when {
        result.optBoolean("not_media") -> "可能不是影视文件"
        result.text("ai_error").isNotBlank() -> "AI 暂不可用，保留已有结果"
        state == "review" && result.optDouble("coverage", 1.0) < 1 -> "部分季集未匹配"
        state == "review" && result.rows("alternatives").isNotEmpty() -> "存在其他候选作品"
        state == "review" -> "请核对识别结果"
        else -> ""
    }
}

@Composable
private fun SourceEmpty(icon: String, title: String, message: String = "", action: String, click: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 36.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Glyph(icon, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(36.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Button(click) { Text(action) }
    }
}

@Composable
private fun ScanStatus(scan: JSONObject, running: Boolean, pollError: String, compact: Boolean = false) {
    if (running) {
        Muted("扫描 ${scan.optInt("done")}/${scan.optInt("total")}  ·  识别 ${scan.optInt("recognized")}/${scan.optInt("to_recognize")}")
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (scan.text("status") == "cancelled") Muted("扫描已停止")
    if (scan.text("error").isNotBlank()) Text(scan.text("error"), color = MaterialTheme.colorScheme.error)
    scan.strings("warnings").take(if (compact) 1 else 5).forEach { Muted(it) }
    if (pollError.isNotBlank()) Muted(pollError)
}

@Composable
internal fun Sources(page: JSONObject, actions: Actions, setup: Boolean, split: Boolean, onEditor: (Boolean) -> Unit) {
    val types = remember(page) { page.rows("types") }
    val drives = remember(page) { page.rows("drives") }
    val enabled = drives.filter { it.optBoolean("enabled") }
    val lists = rememberSaveableStateHolder()
    var detailPath by rememberSaveable { mutableStateOf("") }
    var showIgnored by rememberSaveable { mutableStateOf(false) }
    var showTree by rememberSaveable { mutableStateOf(false) }
    var chooseDrive by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(listOf<String>()) }
    var addedPath by remember { mutableStateOf("") }
    val filesState = rememberLazyListState()
    val linkedState = rememberLazyListState()
    val sidebarState = rememberLazyListState()
    val focus = LocalFocusManager.current
    var subpage by rememberSaveable { mutableStateOf("") }
    var kind by remember { mutableStateOf("") }
    var mount by remember { mutableStateOf("") }
    var record by remember { mutableStateOf<SourceRecord?>(null) }
    var source by rememberSaveable { mutableStateOf("/") }
    var tab by rememberSaveable { mutableStateOf("ready") }
    var query by rememberSaveable { mutableStateOf("") }
    var linkedQuery by rememberSaveable { mutableStateOf("") }
    var selectedId by rememberSaveable { mutableStateOf("") }
    var unfolded by rememberSaveable(source, tab) { mutableStateOf(listOf<String>()) }
    var linked by remember { mutableStateOf<List<JSONObject>?>(null) }
    var scan by remember(page) { mutableStateOf(page.optJSONObject("scan")) }
    var remove by remember { mutableStateOf("") }
    val close = { subpage = ""; kind = ""; mount = ""; record = null }
    val type = types.find { it.text("kind") == kind }
    LaunchedEffect(page) {
        if (addedPath.isNotEmpty() && drives.any { it.text("source_path") == addedPath }) {
            detailPath = addedPath
            expanded = (expanded + addedPath).distinct()
            showTree = false
            showIgnored = false
            addedPath = ""
        }
    }
    SideEffect { onEditor(type != null || subpage.isNotEmpty() || record != null) }
    if (type != null) {
        Drive(type, drives.find { it.text("mount") == mount }, actions,
            back = { kind = ""; mount = "" }, saved = { connected, name ->
                val added = mount.isEmpty()
                close()
                if (setup && connected) subpage = "tmdb"
                else if (connected && added) addedPath = if (name == "*") "*" else "/$name"
                actions.refresh()
            })
        return
    }
    if (subpage == "import") {
        DriveImport(actions) { subpage = "add"; actions.refresh() }
        return
    }
    if (subpage == "add") {
        lists.SaveableStateProvider("add") {
            Pane("添加网盘", close) {
                item { Link("从 AList 导入", "读取 data.db 或 OpenList 备份", { Glyph("download", LocalContentColor.current) }) { subpage = "import" } }
                items(types.filter { it.optBoolean("creatable") }) { provider ->
                    val note = when {
                        provider.text("qr_app").isNotBlank() -> "使用 ${provider.text("qr_app")} 扫码"
                        provider.text("oauth_page").isNotBlank() -> "网页授权"
                        provider.text("kind") == "alist" -> "提供未匹配其他挂载的路径"
                        else -> ""
                    }
                    Link(provider.text("label"), note, { DriveLogo(provider) }) { kind = provider.text("kind") }
                }
            }
        }
        return
    }
    val firstRoot = subpage == "firstRoot"
    fun rescan() {
        actions.run {
            try { scan = actions.api.request(DISCOVERY, JSONObject()) }
            catch (e: Exception) { actions.toast("变更已保存，启动扫描失败。${e.feedback()}"); actions.refresh() }
            if (firstRoot) actions.open(SOURCES)
        }
    }
    if (subpage == "browse" || firstRoot) {
        val initial = if (firstRoot) enabled.singleOrNull()?.text("source_path") ?: "/" else detailPath
        Browser(initial, drives, scan?.rows("roots").orEmpty(), actions,
            back = { if (firstRoot) actions.open(SOURCES) else close() },
            added = { target ->
                if (!firstRoot) close()
                detailPath = ""
                source = target; tab = "ready"; query = ""
                filesState.requestScrollToItem(0)
                rescan()
            })
        return
    }
    if (subpage == "tmdb") {
        SetupMetadata(page, actions, close) { next ->
            actions.refresh()
            if (Uri.parse(next).getQueryParameter("add_root") == "1") subpage = "firstRoot"
            else actions.open(SOURCES)
        }
        return
    }
    record?.let { Match(it, actions, close); return }
    val current = scan
    val running = current?.text("status").orEmpty() in listOf("running", "recognizing")
    var pending by remember { mutableStateOf(emptySet<String>()) }
    var pollError by remember { mutableStateOf("") }
    LaunchedEffect(current, actions.busy) {
        if (current == null || actions.busy) return@LaunchedEffect
        pollError = ""
        try {
            if (running) delay(2200)
            if (!running) {
                val jobs = actions.api.request(JOBS).rows("jobs")
                val active = jobs.filter { it.text("state") in listOf("running", "queued") }
                    .flatMap { it.strings("paths") }.toSet()
                val finished = pending.any { it !in active }
                pending = active
                if (active.isEmpty() && !finished) return@LaunchedEffect
                if (!finished) delay(3000)
            }
            scan = actions.api.request(DISCOVERY)
        } catch (e: Exception) { pollError = e.feedback() }
    }
    val roots = remember(current, page) {
        if (current?.text("status") == "idle") page.strings("roots").map { json("path" to it) }
        else current?.rows("roots").orEmpty()
    }
    val ignored = remember(current) { current?.rows("ignored").orEmpty() }
    val folders = remember(roots, drives) {
        roots.filterNot { it.optBoolean("auto") }.groupBy { owner(it.text("path"), drives)?.text("source_path") ?: "/" }
    }
    val detail = drives.find { it.text("source_path") == detailPath }
    LaunchedEffect(page, roots, running, actions.busy) {
        if (running || setup || actions.busy) return@LaunchedEffect
        if (source != "/" && drives.none { it.text("source_path") == source } &&
            roots.none { it.text("path") == source }) source = "/"
        if (ignored.isEmpty()) showIgnored = false
        if (detail == null) detailPath = ""
    }
    fun selectSource(path: String) {
        focus.clearFocus()
        source = path
        detailPath = ""
        showIgnored = false
        showTree = false
        filesState.requestScrollToItem(0)
        linkedState.requestScrollToItem(0)
    }
    fun openDrive(drive: JSONObject) {
        focus.clearFocus()
        chooseDrive = false
        detailPath = drive.text("source_path")
        expanded = (expanded + detailPath).distinct()
        showIgnored = false
        showTree = false
    }
    val records = remember(current, pending) {
        current?.rows("records").orEmpty().mapNotNull { entry ->
            val files = entry.rows("files").filter { it.text("path") !in pending }
            if (files.isEmpty()) null else SourceRecord(entry, files)
        }
    }
    val scoped = remember(records, source, drives) {
        if (source == "/") records else records.mapNotNull { entry ->
            val files = entry.files.filter { matchesSource(it.text("path"), source, drives) }
            if (files.isEmpty()) null else entry.copy(files = files)
        }
    }
    val matching = remember(scoped, query) {
        val term = query.trim()
        if (term.isBlank()) scoped else scoped.filter { entry ->
            entry.path.contains(term, true) || entry.data.text("name").contains(term, true) ||
                entry.title?.text("name")?.contains(term, true) == true
        }
    }
    var linkedError by remember { mutableStateOf("") }
    LaunchedEffect(page, pending) {
        if (setup) return@LaunchedEffect
        linkedError = ""
        try { linked = actions.api.request("/manager/association/linked").rows("records") }
        catch (e: Exception) { linkedError = e.feedback() }
    }
    val associated = remember(linked, source, drives, linkedQuery) {
        val term = linkedQuery.trim()
        linked.orEmpty().mapNotNull { title ->
            val files = title.rows("files").filter { matchesSource(it.text("path"), source, drives) }
            if (files.isEmpty() || term.isNotEmpty() && !title.text("name").contains(term, true) &&
                !title.text("title_id").contains(term, true) && files.none { it.text("path").contains(term, true) }) null
            else SourceRecord(title, files)
        }
    }
    val localPosters = remember(linked) {
        linked.orEmpty().filter { it.text("poster").isNotEmpty() }.associateBy { it.text("title_id") }
    }
    val grouped = remember(matching) {
        matching.groupBy { it.state }.mapValues { (_, rows) ->
            rows.groupBy { it.groupId }
        }
    }
    val isLinked = tab == "linked"
    val groups = grouped[tab].orEmpty()
    val ready = remember(groups, running) {
        if (running || tab != "ready") emptyList() else groups.values.flatten().filter { it.title != null }
    }
    val picked = remember(source, tab, query, ready) { mutableStateListOf<String>() }
    var batch by remember { mutableStateOf<List<SourceRecord>>(emptyList()) }
    val scopeName = drives.find { it.text("source_path") == source }?.text("display_name")
        ?: if (source == "/") "全部来源" else source
    val parent = owner(source, drives)?.text("source_path")
    val activePath = when {
        showIgnored -> null
        detail != null -> detailPath
        source != "/" && parent != null && parent !in expanded -> parent
        else -> source
    }
    val scanAll: (() -> Unit)? = if (enabled.isEmpty() || running) null else ({
        actions.post(DISCOVERY) { scan = it }
    })
    val menu = buildList {
        add(MenuAction("添加网盘", "plus") { subpage = "add" })
        if (scanAll != null) {
            add(MenuAction("扫描全部", "refresh", run = scanAll))
            add(MenuAction("全量重扫", "refresh") { actions.post("$DISCOVERY?refresh=1") { scan = it } })
        }
        add(MenuAction("刷新列表", "refresh", run = actions.refresh))
        add(MenuAction("任务中心", "/tasks") { actions.open("/tasks") })
    }
    @Composable
    fun Sidebar() {
        val missing = page.strings("missing").filterNot { name -> drives.any { it.text("mount") == name } }
        SourceSidebar(drives, folders, activePath, ignored.size, missing, expanded, sidebarState,
            if (split) null else ({ showTree = false }), add = { subpage = "add" },
            select = { selectedId = ""; selectSource(it) }, details = { selectedId = ""; openDrive(it) },
            toggle = { path -> expanded = if (path in expanded) expanded - path else expanded + path },
            scan = scanAll, showIgnored = {
                selectedId = ""; detailPath = ""; showTree = false; showIgnored = true
            })
    }
    @Composable
    fun Filters() {
        if (!split) MovieFilter(source != "/", scopeName, dropdown = true) { focus.clearFocus(); showTree = true }
        Options {
            associationFilters.forEach { (key, label) ->
                val count = if (key == "linked") {
                    if (linked == null) "" else " ${associated.size}"
                } else " ${grouped[key].orEmpty().size}"
                MovieFilter(tab == key, label + count) {
                    if (tab != key && key != "linked") filesState.requestScrollToItem(0)
                    tab = key
                }
            }
        }
        if (running && current != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { ScanStatus(current, true, pollError, compact = true) }
            TextButton({ actions.post(DISCOVERY, json("action" to "cancel")) { scan = it } },
                enabled = !actions.busy) { Text("停止扫描") }
        }
        if (ready.isNotEmpty()) {
            val chosen = ready.filter { it.path in picked }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({
                    picked.clear()
                    if (chosen.size < ready.size) picked.addAll(ready.map { it.path })
                }) { Text(if (chosen.size == ready.size) "取消全选" else "全选可确认项") }
                Spacer(Modifier.weight(1f))
                if (chosen.isNotEmpty()) Button({ batch = chosen }, enabled = !actions.busy) {
                    Text("关联 ${chosen.distinctBy { it.groupId }.size} 部")
                }
            }
        }
    }
    fun LazyListScope.pendingRows() {
        items(groups.keys.toList(), key = { it }) { id ->
            val entries = groups.getValue(id)
            val entry = entries.first()
            val open = id in unfolded
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (ready.isNotEmpty() && entry.title != null) {
                        val paths = entries.map { it.path }
                        val all = paths.all { it in picked }
                        TriStateCheckbox(when {
                            all -> ToggleableState.On
                            paths.any { it in picked } -> ToggleableState.Indeterminate
                            else -> ToggleableState.Off
                        }, {
                            picked.removeAll(paths.toSet())
                            if (!all) picked.addAll(paths)
                        })
                    }
                    AssociationRow(localPosters[id] ?: entry.title, entry.data.text("name"),
                        if (entries.size > 1) "" else entry.path, entries.sumOf { it.files.size },
                        entry.data.text("kind") == "folder", entries.firstNotNullOfOrNull {
                            it.issue().ifBlank { null }
                        }.orEmpty(), entries.size, open) {
                        if (entries.size == 1) record = entry
                        else unfolded = if (open) unfolded - id else unfolded + id
                    }
                }
                if (open && entries.size > 1) entries.forEach { row ->
                    Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (ready.isNotEmpty()) Checkbox(row.path in picked, {
                            if (it) picked.add(row.path) else picked.remove(row.path)
                        })
                        Link(row.data.text("name"), "${row.files.size} 个文件 · ${row.path}") { record = row }
                    }
                }
            }
        }
    }
    @Composable
    fun Empty() {
        val target = drives.find { it.text("source_path") == source } ?: enabled.singleOrNull()
        when {
            (if (isLinked) linkedQuery else query).isNotBlank() ->
                SourceEmpty("search", "没有匹配的文件", action = "清除搜索") {
                    if (isLinked) linkedQuery = "" else query = ""
                }
            isLinked -> SourceEmpty("film", "当前范围没有已关联文件", action = "查看可确认项") { tab = "ready" }
            scoped.isNotEmpty() -> {
                val next = associationFilters.first { !grouped[it.first].isNullOrEmpty() }
                SourceEmpty("check", "当前范围没有${associationFilters.first { it.first == tab }.second}的文件",
                    action = "查看${next.second}") { tab = next.first }
            }
            pending.isNotEmpty() -> SourceEmpty("hourglass", "正在关联文件", action = "查看任务") { actions.open("/tasks") }
            enabled.isEmpty() -> SourceEmpty("hard-drive", "尚未连接网盘",
                page.strings("missing").joinToString("、").let { if (it.isEmpty()) "" else "请连接 $it 后再扫描" },
                if (drives.isEmpty()) "添加网盘" else "管理网盘") {
                if (drives.isEmpty()) subpage = "add" else if (drives.size == 1) openDrive(drives.first()) else chooseDrive = true
            }
            roots.isEmpty() -> SourceEmpty("folder", "选择要扫描的目录", action = if (target == null) "选择网盘" else "查看网盘") {
                if (target != null) openDrive(target) else chooseDrive = true
            }
            else -> SourceEmpty("check", "当前范围没有待关联文件", action = "查看已关联") { tab = "linked" }
        }
    }
    if (setup) {
        Pane("添加片源", { actions.open(HOME) }) {
            item { CloudAccountBlock(page.optJSONObject("cloud"), actions) }
            items(drives) { drive ->
                Link(drive.text("display_name"), drive.text("summary"), { DriveLogo(drive) }) {
                    mount = drive.text("mount"); kind = drive.text("kind")
                }
            }
            item { Link("添加网盘", leading = { Glyph("plus", LocalContentColor.current) }) { subpage = "add" } }
            if (enabled.isNotEmpty()) item { Button({ subpage = "tmdb" }) { Text("使用已连接的网盘") } }
        }
        return
    }
    ManagementColumns(split, showTree, listOf(source, detailPath, showIgnored, selectedId), sidebar = { Sidebar() }) {
        val selected = associated.find { selectedId.isNotBlank() && it.data.text("title_id") == selectedId }
        when {
            detail != null -> key(detailPath) {
                DriveDetails(detail, roots.filter { owner(it.text("path"), drives) == detail }, actions,
                    back = { detailPath = "" }, edit = {
                        mount = detail.text("mount"); kind = detail.text("kind")
                    }, add = { subpage = "browse" }, remove = { remove = it }, select = ::selectSource)
            }
            showIgnored -> Pane("已忽略", { showIgnored = false }) {
                items(ignored) { entry ->
                    val path = entry.text("path")
                    Link(entry.text("name"), "恢复并重新扫描 · $path", {
                        val drive = owner(path, drives)
                        if (drive == null) Glyph("folder", LocalContentColor.current) else DriveLogo(drive)
                    }) {
                        actions.run {
                            actions.api.request("$DISCOVERY/ignore", json("path" to path,
                                "name" to entry.text("name"), "ignored" to false))
                            scan = actions.api.request(DISCOVERY, JSONObject())
                        }
                    }
                }
            }
            selected != null -> Pane(selected.data.text("name"), { selectedId = "" }) {
                item { Link("作品详情", "${selected.data.displayTitle()} · $selectedId · ${selected.files.size} 个文件",
                    { AssociationPoster(selected.data) }) { actions.open(selected.data.text("detail_url")) } }
                items(selected.files) { file ->
                    Block(file.text("position") + "  " + file.text("target"), "video") {
                        Text(file.text("name")); Muted(file.text("path"))
                    }
                }
            }
            else -> Pane(if (split) "文件关联" else "元数据", menu = menu,
                state = if (!isLinked) filesState else if (linked != null) linkedState else null,
                search = { modifier ->
                    SearchField(if (isLinked) linkedQuery else query,
                        if (isLinked) "搜索片名、IMDb ID 或路径" else "搜索片名或目录", modifier) {
                        if (isLinked) { linkedQuery = it; linkedState.requestScrollToItem(0) }
                        else { query = it; filesState.requestScrollToItem(0) }
                    }
                }, toolbar = { Filters() }) {
                if (isLinked) {
                    when {
                        linkedError.isNotEmpty() -> item { Link("重新加载", linkedError, action = actions.refresh) }
                        linked == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        associated.isEmpty() -> item { Empty() }
                        else -> items(associated, key = { it.data.text("title_id") }) { entry ->
                            val first = entry.files.first().text("path")
                            val path = if (entry.files.size == 1) first else first.substringBeforeLast('/')
                            AssociationRow(entry.data, "", path, entry.files.size) {
                                selectedId = entry.data.text("title_id")
                            }
                        }
                    }
                } else {
                    if (!running && current != null && (pollError.isNotEmpty() || current.text("error").isNotEmpty() ||
                            current.text("status") == "cancelled" || current.strings("warnings").isNotEmpty()))
                        item { Column { ScanStatus(current, false, pollError, compact = true) } }
                    if (groups.isEmpty() && !running) item { Empty() }
                    pendingRows()
                }
            }
        }
    }
    if (chooseDrive) AlertDialog(onDismissRequest = { chooseDrive = false },
        title = { Text("选择网盘") }, text = {
            androidx.compose.foundation.lazy.LazyColumn {
                items(enabled.ifEmpty { drives }) { drive ->
                    Link(drive.text("display_name"), drive.text("account"), { DriveLogo(drive) }) { openDrive(drive) }
                }
            }
        }, confirmButton = { TextButton({ chooseDrive = false }) { Text("取消") } })
    if (remove.isNotEmpty()) Confirm("移出扫描范围？", remove, { remove = "" }) {
        val path = remove
        remove = ""
        actions.run {
            actions.api.request("$DISCOVERY/roots", json("action" to "remove", "path" to path))
            if (source == path) source = "/"
            try { scan = actions.api.request(DISCOVERY, JSONObject()) }
            catch (e: Exception) { actions.refresh(); throw e }
        }
    }
    if (batch.isNotEmpty()) Confirm("确认关联？",
        "将关联所选 ${batch.distinctBy { it.groupId }.size} 部作品中的 ${batch.sumOf { it.files.size }} 个文件。",
        { batch = emptyList() }) {
        val confirmed = batch
        batch = emptyList()
        actions.run {
            val selections = confirmed.map { entry ->
                val title = entry.title ?: throw ServiceError("作品信息已变化，请重新核对。")
                val guesses = entry.recognition?.optJSONObject("positions")
                selection(entry, title, entry.files) { path -> position(guesses?.optJSONArray(path)) }
            }
            actions.api.request(JOBS, json("selections" to JSONArray(selections)))
            actions.open("/tasks")
        }
    }
}

@Composable
private fun SetupMetadata(page: JSONObject, actions: Actions, back: () -> Unit, done: (String) -> Unit) {
    val form = sourceForm()
    var token by remember { mutableStateOf("") }
    var proxy by remember { mutableStateOf(page.optJSONObject("values")?.text("TMDB_PROXY").orEmpty()) }
    var accelerate by remember { mutableStateOf(false) }
    var tested by remember(token, proxy, accelerate) { mutableStateOf<JSONObject?>(null) }
    val saved = page.optJSONObject("saved")?.optBoolean("TMDB_TOKEN") == true
    val cloudSignedIn = page.optJSONObject("cloud")?.optBoolean("signed_in") == true
    val ready = tested?.optBoolean("image_ok") == true || (cloudSignedIn && token.isBlank() && proxy.isBlank())
    Pane("海报和影视资料", { if (!form.busy) back() }) {
        item { Block("TMDB") {
            if (cloudSignedIn) Muted("已登录云服务：将自动使用 TMDB 加速通道与内置 AI，留空即可直接建立媒体库。")
            else if (saved) Muted("密钥已保存，留空沿用。")
            else if (page.optBoolean("tmdb_builtin")) Muted("已内置 TMDB 密钥，可以留空。")
            else Muted("请填写 API 读访问令牌或 32 位 API Key。")
            Input("TMDB 密钥", token, true) { token = it; form.error = "" }
            Input("代理地址（可选）", proxy) { proxy = it; form.error = "" }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("公共图片加速（wsrv.nl）", Modifier.weight(1f))
                Switch(accelerate, { accelerate = it; form.error = "" })
            }
            tested?.let { result ->
                Muted((listOf(result.text("message")) + result.strings("details")).joinToString(" · "))
                result.strings("warnings").forEach { Muted(it) }
            }
            Feedback(form)
            Button({
                val body = json("TMDB_TOKEN" to token.trim(), "TMDB_PROXY" to proxy.trim(), "image_proxy" to accelerate)
                form.run {
                    if (ready) done(actions.api.request("/setup/save", body).text("next"))
                    else tested = actions.api.request("/setup/test/tmdb", body)
                }
            }, enabled = !form.busy) { Text(if (ready) "建立媒体库" else "测试连接") }
        } }
    }
}

@Composable
private fun Browser(initial: String, drives: List<JSONObject>, roots: List<JSONObject>, actions: Actions, back: () -> Unit, added: (String) -> Unit) {
    val boundary = if (initial == "*") "/" else initial
    var path by rememberSaveable(initial) { mutableStateOf(boundary) }
    var retry by remember { mutableIntStateOf(0) }
    val form = sourceForm()
    var data by remember(path, retry) { mutableStateOf<JSONObject?>(null) }
    var failure by remember(path, retry) { mutableStateOf("") }
    LaunchedEffect(path, retry) {
        try { data = actions.api.request("$DISCOVERY/browse?path=" + Uri.encode(path)) }
        catch (e: Exception) { failure = e.feedback() }
    }
    key(path) {
        Pane("选择扫描目录", {
            if (!form.busy) {
                form.error = ""
                if (path == boundary) back() else path = path.substringBeforeLast('/').ifBlank { "/" }
            }
        }) {
            item {
                Text(path)
                TextButton(back, enabled = !form.busy) { Text("暂不添加") }
                Feedback(form)
            }
            if (failure.isNotEmpty()) item { Link("重新读取", failure) { retry++ } }
            else if (data == null) item { LinearProgressIndicator() }
            else {
                val target = data!!.text("path")
                val folders = data!!.rows("folders").filter { matchesSource(it.text("path"), initial, drives) }
                if (target != "/" && matchesSource(target, initial, drives)) item {
                    val exists = roots.any { !it.optBoolean("auto") && it.text("path") == target }
                    Button({ form.run {
                        actions.api.request("$DISCOVERY/roots", json("path" to target, "action" to "add"))
                        added(target)
                    } }, enabled = !exists && !form.busy) { Text(if (exists) "已添加" else "添加此目录并扫描") }
                }
                if (folders.isEmpty()) item { Muted("没有子目录") }
                items(folders) { folder -> Link(folder.text("name"), leading = { Glyph("folder", LocalContentColor.current) }) {
                    if (!form.busy) { form.error = ""; path = folder.text("path") }
                } }
            }
        }
    }
}

@Composable
private fun Drive(type: JSONObject, existing: JSONObject?, actions: Actions, back: () -> Unit, saved: (Boolean, String) -> Unit) {
    val form = sourceForm()
    val kind = type.text("kind")
    val passthrough = kind == "alist"
    var mount by remember { mutableStateOf(if (passthrough) "*" else existing?.text("mount") ?: type.text("label").substringBefore("（")) }
    val changes = remember { mutableStateMapOf<String, String>() }
    var returned by remember { mutableStateOf("") }
    var advanced by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf("") }
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    var hint by remember { mutableStateOf("") }
    var album by remember(login) { mutableStateOf("") }
    val uri = LocalUriHandler.current
    val fields = type.rows("fields")
    val oauth = type.text("oauth_page")
    val qr = type.text("qr_app")
    val valid = passthrough || (mount.trim() !in listOf("", ".", "..", "*") && '/' !in mount)
    fun payload() = json("kind" to kind, "mount" to mount.trim(), "create" to (existing == null))
    fun done(result: JSONObject, connected: Boolean = true) {
        actions.toast(result.text("message").ifBlank { result.text("status").ifBlank { "已更新网盘" } })
        saved(connected, mount.trim())
    }
    LaunchedEffect(login) {
        val id = login
        if (id.isEmpty()) return@LaunchedEffect
        try {
            while (isActive && login == id) {
                delay(2100)
                val result = actions.api.request(DRIVES + "qr-login", json("action" to "poll", "login_id" to id))
                if (login != id) break
                if (!result.optBoolean("pending")) { done(result); break }
            }
        } catch (e: Exception) {
            val message = e.feedback()
            if (login == id) { login = ""; picture = null; form.error = message }
        }
    }
    Pane(type.text("label"), { if (!form.busy) back() }) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)) {
                DriveLogo(type, 32.dp)
                Text(existing?.text("display_name") ?: type.text("label"), style = listTitleStyle)
            }
        }
        if (existing == null && !passthrough) item {
            Input("挂载名", mount) { if (!form.busy) { mount = it; login = ""; picture = null; form.error = "" } }
            if (!valid) Muted("请填写有效的挂载名，不能包含 /。")
        }
        if (passthrough) item { Muted("未匹配其他挂载的路径由透传提供。若服务运行在其他设备，请填写该设备的地址。") }
        if (qr.isNotBlank()) item { Block("扫码登录") {
            Options {
                Button({
                    login = ""; picture = null
                    form.run {
                        val result = actions.api.request(DRIVES + "qr-login", payload().put("action", "start"))
                        val id = result.getString("login_id")
                        picture = withContext(Dispatchers.IO) {
                            val bytes = Base64.decode(nativeCall("login_image", id).toString(), Base64.DEFAULT)
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw ServiceError("二维码加载失败，请重新获取。")
                        }
                        hint = result.text("hint"); login = id
                    }
                }, enabled = valid && !form.busy && changes.isEmpty()) { Text(if (login.isEmpty()) "获取二维码" else "重新获取") }
                if (login.isNotEmpty()) TextButton({ login = ""; picture = null }, enabled = !form.busy) { Text("取消扫码") }
            }
            picture?.let {
                Image(it.asImageBitmap(), "登录二维码", Modifier.size(220.dp).align(Alignment.CenterHorizontally))
                Muted("请用 $qr 扫码，确认后自动保存。$hint")
                if (album.isNotEmpty()) Muted(album)
                else TextButton({ form.run {
                    album = actions.api.request("/android/login/qr", json("login_id" to login)).text("message")
                } }, enabled = !form.busy) { Text("保存到相册") }
            }
        } }
        if (oauth.startsWith("https://")) item { Block("网页授权") {
            TextButton({ runCatching { uri.openUri(oauth) }.onFailure { actions.toast("无法打开浏览器") } }) { Text("打开授权页") }
            Input("Refresh Token 或授权结果网址", returned, true) { returned = it }
            Button({ form.run { done(actions.api.request(DRIVES + "oauth", payload().put("url", returned.trim()))) } },
                enabled = valid && returned.isNotBlank() && !form.busy && changes.isEmpty()) { Text("完成授权") }
        } }
        item { Feedback(form) }
        if (login.isEmpty()) item { Block("连接配置") {
            val base = existing?.optJSONObject("config")
            val secrets = existing?.optJSONObject("saved")
            Fields(fields.filterNot { it.optBoolean("advanced") || it.optBoolean("manual") }, base, secrets, changes)
            if (fields.any { it.optBoolean("manual") }) {
                TextButton({ manual = !manual }) { Text(if (manual) "收起凭据" else "手动填写凭据") }
                if (manual) Fields(fields.filter { it.optBoolean("manual") }, base, secrets, changes)
            }
            if (fields.any { it.optBoolean("advanced") }) {
                TextButton({ advanced = !advanced }) { Text(if (advanced) "收起高级设置" else "高级设置") }
                if (advanced) Fields(fields.filter { it.optBoolean("advanced") }, base, secrets, changes)
            }
            if (changes.isNotEmpty() && (qr.isNotBlank() || oauth.isNotBlank())) Muted("如需重新登录，请先保存或放弃修改。")
            Options {
                Button({ form.run {
                    val body = payload().put("config", JSONObject(changes))
                    done(actions.api.request(DRIVES + "save", body), existing?.optBoolean("enabled") != false)
                } }, enabled = !form.busy && valid && (existing == null || changes.isNotEmpty())) { Text("检测并保存") }
                if (changes.isNotEmpty()) TextButton({ changes.clear(); form.error = "" }, enabled = !form.busy) { Text("放弃修改") }
            }
            if (form.error.isNotBlank() && changes.isNotEmpty()) Muted(form.error)
        } }
    }
}

private data class Episode(val season: Int, val number: Int) {
    override fun toString() = "$season-$number"
}

private fun position(array: JSONArray?): Episode? {
    if (array == null) return null
    val season = array.optInt(0, -1)
    val number = array.optInt(1, -1)
    return if (season in 0..99999 && number in 1..99999) Episode(season, number) else null
}

private val pairPattern = Regex("""([0-9]{1,5})-([0-9]{1,5})""")
private fun parsePosition(value: String): Episode? {
    val match = pairPattern.matchEntire(value.trim()) ?: return null
    val number = match.groupValues[2].toInt()
    return if (number > 0) Episode(match.groupValues[1].toInt(), number) else null
}

private val seriesPattern = Regex("""(?i)(?:S|第)(\d{1,5})(?:[ ._-]*E|季第)(\d{1,5})(?!\d)|(?<!\d)(\d{1,2})x(\d{1,3})(?!\d)""")
private val episodePattern = Regex("""(?i)(?:EP?|第|\[| - |^)(\d{1,5})(?!\d)""")
private val folderPattern = Regex("""(?i)(?:Season\s*|S|第)(\d{1,3})(?:季|\b)""")
private fun guess(file: JSONObject, array: JSONArray?, default: Int?): String {
    val name = file.text("name")
    val match = seriesPattern.find(name)?.groupValues
    val folder = file.text("path").substringBeforeLast('/', "")
    val season = array?.optInt(0, -1)?.takeIf { it >= 0 } ?: match?.get(1)?.toIntOrNull()
        ?: match?.get(3)?.toIntOrNull() ?: folderPattern.findAll(folder).lastOrNull()?.groupValues?.get(1)?.toIntOrNull() ?: default
    val episode = array?.optInt(1, -1)?.takeIf { it > 0 } ?: match?.get(2)?.toIntOrNull()
        ?: match?.get(4)?.toIntOrNull() ?: episodePattern.find(name)?.groupValues?.get(1)?.toIntOrNull()
    return "${season ?: ""}-${episode ?: ""}".takeUnless { it == "-" }.orEmpty()
}

private fun selection(record: SourceRecord, title: JSONObject, files: List<JSONObject>, mapping: (String) -> Episode?): JSONObject {
    val items = JSONArray()
    for (file in files) {
        val path = file.text("path")
        val item = json("path" to path)
        if (title.text("media_type") == "tv") {
            val target = mapping(path) ?: throw ServiceError("请核对 ${file.text("name")} 的季集。")
            item.put("season_number", target.season).put("episode_number", target.number)
        }
        items.put(item)
    }
    return json("title_id" to title.text("title_id"), "source_name" to record.data.text("name"), "items" to items)
}

@Composable
private fun Match(record: SourceRecord, actions: Actions, close: () -> Unit) {
    val form = sourceForm()
    val files = record.files
    var recognition by remember { mutableStateOf(record.recognition) }
    var id by remember { mutableStateOf(record.title?.text("title_id").orEmpty()) }
    var query by remember { mutableStateOf(recognition?.text("query").orEmpty().ifBlank { record.data.text("name") }.take(100)) }
    var tv by remember { mutableStateOf(when (recognition?.text("media_type")) {
        "tv" -> true
        "movie" -> false
        else -> files.size > 1 || files.any { seriesPattern.containsMatchIn(it.text("name")) }
    }) }
    var title by remember { mutableStateOf<JSONObject?>(null) }
    var results by remember { mutableStateOf<JSONObject?>(null) }
    var notice by remember { mutableStateOf("") }
    var issuesOnly by remember { mutableStateOf(false) }
    var season by remember { mutableStateOf("") }
    var offset by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    var rule by remember { mutableStateOf("") }
    var ruleStatus by remember { mutableStateOf("") }
    val folders = remember(files) { files.map { it.text("path").substringBeforeLast('/') }.distinct() }
    var ignoring by remember { mutableStateOf(false) }
    val positions = remember { mutableStateMapOf<String, String>() }
    val excluded = remember { mutableStateMapOf<String, Boolean>() }
    val kind = if (tv) "tv" else "movie"
    val episodes = remember(title) {
        title?.rows("episodes").orEmpty().filter { !it.isNull("season_number") && !it.isNull("episode_number") }
            .groupBy { Episode(it.optInt("season_number"), it.optInt("episode_number")) }
    }
    fun fill(data: JSONObject) {
        positions.clear()
        val fallback = data.rows("episodes").mapNotNull { it.text("season_number").toIntOrNull() }.distinct().singleOrNull()
        val guesses = recognition?.optJSONObject("positions")
        for (file in files) {
            val path = file.text("path")
            positions[path] = guess(file, guesses?.optJSONArray(path), fallback)
        }
    }
    suspend fun choose(value: String) {
        id = value; title = null; issuesOnly = false
        val data = actions.api.request("/manager/titles/episodes?title_id=" + Uri.encode(value))
        title = data; results = null; tv = data.text("media_type") == "tv"
        season = ""; offset = ""
        if (tv) fill(data) else positions.clear()
    }
    fun search(page: Int = 1) = form.run {
        results = actions.api.request("/manager/titles/search?type=$kind&page=$page&q=" + Uri.encode(query.trim()))
    }
    LaunchedEffect(Unit) { if (imdbId.matches(id)) form.run { choose(id) } }
    val selected = title
    val included = files.filterNot { excluded.containsKey(it.text("path")) }
    val mappings = if (selected != null && tv) included.associate { file ->
        val path = file.text("path")
        path to parsePosition(positions[path].orEmpty())
    } else emptyMap()
    val issues = mappings.filterValues { it == null || episodes[it]?.size != 1 }
    val copies = mappings.values.groupingBy { it }.eachCount()
    val valid = selected != null && included.isNotEmpty() && issues.isEmpty() && !form.busy
    Pane("关联作品", close) {
        item { Block(record.data.text("name")) {
            Text(record.path, style = MaterialTheme.typography.bodySmall.mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
            recognition?.strings("issues")?.forEach { Muted(it) }
            Options {
                TextButton({ form.run {
                    val result = actions.api.request("$DISCOVERY/recognize", json("path" to record.path))
                    recognition = result
                    actions.refresh()
                    val found = result.optJSONObject("title")
                    notice = if (found == null) "仍未识别，请搜索片名或填写 IMDb ID。" else "识别为 ${found.displayTitle()}"
                    if (found != null) choose(found.text("title_id"))
                } }, enabled = !form.busy) { Text("自动识别") }
                TextButton({ ignoring = true }, enabled = !form.busy) { Text("忽略") }
            }
            if (notice.isNotEmpty()) Muted(notice)
            Input("片名", query) { if (!form.busy) { query = it; results = null } }
            Options {
                Text("剧集")
                Switch(tv, { tv = it; results = null; title = null; id = ""; issuesOnly = false }, enabled = !form.busy)
                Button({ search() }, enabled = !form.busy && query.isNotBlank()) { Text("搜索") }
            }
            val candidates = results?.rows("items") ?: recognition?.rows("alternatives").orEmpty()
            if (results != null && candidates.isEmpty()) Muted("未找到作品，请检查片名和类型。")
            candidates.forEach { result ->
                val media = result.text("media_type").ifBlank { kind }
                Link(result.text("name"), listOf(result.text("year"), if (media == "tv") "剧集" else "电影", result.text("original_name")).filter(String::isNotBlank).joinToString(" · "),
                    { AssociationPoster(result, mediaType = media) }) {
                    form.run {
                        val found = actions.api.request("/manager/titles/select?type=$media&tmdb_id=" + result.text("tmdb_id"))
                        choose(found.text("title_id"))
                    }
                }
            }
            results?.let { result -> Options {
                val page = result.optInt("page", 1)
                if (page > 1) TextButton({ search(page - 1) }) { Text("上一页") }
                if (result.optBoolean("has_more")) TextButton({ search(page + 1) }) { Text("下一页") }
                TextButton({ results = null }) { Text("收起结果") }
            } }
            Input("IMDb ID", id) { if (!form.busy) { id = it.trim(); title = null; issuesOnly = false } }
            if (selected == null) TextButton({ form.run { choose(id) } }, enabled = imdbId.matches(id) && !form.busy) { Text("读取作品和季集") }
            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)) {
                AssociationPoster(selected)
                Text(selected.displayTitle())
            }
            Feedback(form)
        } }
        if (selected != null && tv) item { Block("季集映射") {
            Muted("${episodes.size} 集可供核对 · ${issues.size} 个文件需要调整。特别篇用第 0 季。")
            val targets = included.filter { folder.isEmpty() || it.text("path").substringBeforeLast('/') == folder }
            if (folders.size > 1) Box {
                var expanded by remember { mutableStateOf(false) }
                Link("调整范围", folder.ifEmpty { "全部目录" }) { expanded = true }
                DropdownMenu(expanded, { expanded = false }) {
                    (listOf("") + folders).forEach { path ->
                        DropdownMenuItem({ Text(path.ifEmpty { "全部目录" }) }, { folder = path; expanded = false; ruleStatus = "" })
                    }
                }
            }
            var editor by remember { mutableStateOf(false) }
            TextButton({ editor = !editor }) { Text(if (editor) "收起识别规则" else "文件名识别规则") }
            if (editor) {
                Options {
                    listOf("S{季}E{集}", "{季}x{集}", "第{季}季第{集}集", "EP{集}", "[{集}]", " - {集}", "第{集}集").forEach { pattern ->
                        TextButton({ rule = "*$pattern*"; ruleStatus = "" }) {
                            Text(pattern.replace("{季}", "01").replace("{集}", "02"))
                        }
                    }
                }
                Input("自定义规则", rule) { rule = it; ruleStatus = "" }
                Muted("用 {集} 标记集号，{季} 标记季号，* 匹配任意内容。还可用 {数字}、{文字}、{空格} 和 {分隔}。")
                if (targets.isNotEmpty()) Text("示例文件  " + targets.first().text("name"),
                    style = MaterialTheme.typography.bodySmall.mono, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                TextButton({ form.run {
                    val names = JSONArray(targets.map { it.text("name") })
                    val raw = nativeCall("match_filenames", rule, names.toString()).toString()
                    if (raw == "null") { ruleStatus = "规则需要一个集号，最多一个季号和 16 段内容。"; return@run }
                    val matches = JSONArray(raw)
                    var count = 0
                    targets.forEachIndexed { index, file ->
                        val pair = matches.optJSONArray(index) ?: return@forEachIndexed
                        val path = file.text("path")
                        val s = if (pair.isNull(0)) season.ifBlank { positions[path].orEmpty().substringBefore('-') } else pair.getString(0)
                        positions[path] = "$s-${pair.getString(1)}"
                        count++
                    }
                    ruleStatus = "已调整 $count 个文件，${targets.size - count} 个未匹配的文件保留原值。"
                } }, enabled = !form.busy && rule.isNotBlank() && targets.isNotEmpty()) { Text("按规则填写季集") }
                if (ruleStatus.isNotEmpty()) Muted(ruleStatus)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { Input("统一季号", season) { season = it } }
                Box(Modifier.weight(1f)) { Input("集号偏移", offset) { offset = it } }
            }
            Options {
                TextButton({
                    for (file in targets) {
                        val path = file.text("path")
                        val pos = mappings[path]
                        val old = positions[path].orEmpty().split('-')
                        val s = season.ifBlank { old.first() }
                        val e = pos?.number ?: old.getOrNull(1)?.toIntOrNull()
                        positions[path] = "$s-${e?.plus(offset.toIntOrNull() ?: 0) ?: ""}"
                    }
                    offset = ""
                }, enabled = (season.isNotBlank() || offset.isNotBlank()) && (season.isBlank() || (season.toIntOrNull() ?: -1) in 0..99999) &&
                    (offset.isBlank() || (offset.toIntOrNull() ?: Int.MIN_VALUE) in -99999..99999)) { Text("调整 ${targets.size} 个文件") }
                TextButton({ fill(selected) }) { Text("恢复推测") }
                MovieFilter(issuesOnly, "只看问题") { issuesOnly = !issuesOnly }
            }
        } }
        item { Options {
            TextButton({ excluded.clear(); issuesOnly = false }) { Text("全选") }
            TextButton({ files.forEach { excluded[it.text("path")] = true }; issuesOnly = false }) { Text("取消全选") }
            if (issues.isNotEmpty()) TextButton({ issues.keys.forEach { excluded[it] = true }; issuesOnly = false }) { Text("排除问题项") }
        } }
        items(if (issuesOnly) files.filter { it.text("path") in issues } else files, key = { it.text("path") }) { file ->
            val path = file.text("path")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(path !in excluded, { if (it) excluded.remove(path) else excluded[path] = true })
                Column(Modifier.weight(1f)) {
                    Text(file.text("name"), style = MaterialTheme.typography.bodyMedium.mono, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                    Text(path.substringBeforeLast('/'), style = MaterialTheme.typography.bodySmall.mono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    if (selected != null && tv && path !in excluded) {
                        Input("季号-集号，例如 1-3", positions[path].orEmpty()) { positions[path] = it }
                        val pos = mappings[path]
                        val target = pos?.let { episodes[it]?.singleOrNull() }
                        if (pos == null) Muted("请填写季号和集号，集号从 1 开始。")
                        else if (target == null) Muted("此季集没有唯一的 IMDb 映射。")
                        else Muted(target.text("name") + if ((copies[pos] ?: 0) > 1) " · 多版本" else "")
                    }
                }
            }
        }
        item {
            Button({ form.run {
                val value = selection(record, selected!!, included) { mappings[it] }
                actions.api.request(JOBS, json("selections" to JSONArray().put(value)))
                actions.open("/tasks")
            } }, enabled = valid) { Text("关联 ${included.size} 个文件") }
            if (form.error.isNotBlank()) Muted(form.error)
        }
    }
    if (ignoring) Confirm("忽略整个项目？", record.path, { ignoring = false }) {
        ignoring = false
        form.run {
            actions.api.request("$DISCOVERY/ignore", json("path" to record.path, "name" to record.data.text("name"), "ignored" to true))
            close(); actions.refresh()
        }
    }
}
