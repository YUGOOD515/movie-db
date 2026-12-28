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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

private const val DISCOVERY = "/manager/discovery"
private const val JOBS = "/manager/association/jobs"
private const val DRIVES = "/manager/drives/"
private val associationFilters = listOf("all" to "待关联", "ready" to "可确认", "review" to "待核对", "unknown" to "未识别")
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
    val state = recognition?.text("status").orEmpty().ifBlank { "unknown" }
}

private enum class SourceSection(val title: String, val icon: String) {
    Files("文件关联", "link"),
    Linked("已关联文件", "film"),
    Roots("扫描目录", "folder"),
    Drives("网盘", "hard-drive"),
    Ignored("已忽略", "eye-off")
}

@Composable
private fun SourcePicker(filters: Map<String, String>, source: String, select: (String) -> Unit) {
    if (filters.size <= 1) return
    var expanded by remember { mutableStateOf(false) }
    Box {
        MovieFilter(source != "/", filters[source] ?: "全部来源", dropdown = true) { expanded = true }
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.widthIn(max = 420.dp),
            shape = MaterialTheme.shapes.large, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            filters.forEach { (path, label) ->
                DropdownMenuItem({ Text(label) }, onClick = { select(path); expanded = false },
                    trailingIcon = if (path == source) { { Glyph("check", MaterialTheme.colorScheme.onSurface) } } else null)
            }
        }
    }
}

@Composable
private fun SourceSidebar(active: SourceSection, files: Int, roots: Int, drives: Int, ignored: Int,
                          running: Boolean, scanFailed: Boolean, missing: Boolean, select: (SourceSection) -> Unit) {
    Pane("元数据") {
        items(SourceSection.entries.filter { it != SourceSection.Ignored || ignored > 0 }) { entry ->
            val hint = when (entry) {
                SourceSection.Files -> if (files > 0) files.toString() else ""
                SourceSection.Linked -> ""
                SourceSection.Roots -> when {
                    running -> "扫描中"
                    scanFailed -> "扫描失败"
                    roots > 0 -> roots.toString()
                    else -> ""
                }
                SourceSection.Drives -> when {
                    missing && drives > 0 -> "部分未连接"
                    missing -> "未连接"
                    drives > 0 -> drives.toString()
                    else -> ""
                }
                SourceSection.Ignored -> ignored.toString()
            }
            ManagementItem(entry.icon, entry.title, active == entry, select = { select(entry) }) {
                val warning = entry == SourceSection.Drives && missing || entry == SourceSection.Roots && scanFailed
                if (hint.isNotBlank()) Text(hint, style = MaterialTheme.typography.labelMedium,
                    color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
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
private fun AssociationRow(entry: SourceRecord, title: String, label: String, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = open).heightIn(min = 54.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = listTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(entry.path, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Muted("${entry.files.size} 个文件")
        }
        Glyph("next", MaterialTheme.colorScheme.onSurface.copy(.52f), Modifier.size(17.dp))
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
    var section by rememberSaveable { mutableStateOf(SourceSection.Files) }
    val filesState = rememberLazyListState()
    val linkedState = rememberLazyListState()
    val focus = LocalFocusManager.current
    var subpage by rememberSaveable { mutableStateOf("") }
    var kind by remember { mutableStateOf("") }
    var mount by remember { mutableStateOf("") }
    var record by remember { mutableStateOf<SourceRecord?>(null) }
    var source by rememberSaveable { mutableStateOf("/") }
    var tab by rememberSaveable { mutableStateOf("all") }
    var query by rememberSaveable { mutableStateOf("") }
    var scan by remember(page) { mutableStateOf(page.optJSONObject("scan")) }
    var remove by remember { mutableStateOf("") }
    val close = { subpage = ""; kind = ""; mount = ""; record = null }
    val type = types.find { it.text("kind") == kind }
    val fullLinked = !split && section == SourceSection.Linked
    SideEffect { onEditor(type != null || subpage.isNotEmpty() || record != null || fullLinked) }
    if (type != null) {
        Drive(type, drives.find { it.text("mount") == mount }, actions,
            back = { kind = ""; mount = "" }, saved = { connected ->
                val added = mount.isEmpty()
                close()
                if (setup && connected) subpage = "tmdb"
                else if (connected && added) section = SourceSection.Roots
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
                item { Link("从 AList 导入", "读取 data.db 或 OpenList 备份") { subpage = "import" } }
                items(types.filter { it.optBoolean("creatable") }) { provider ->
                    val note = when {
                        provider.text("qr_app").isNotBlank() -> "使用 ${provider.text("qr_app")} 扫码"
                        provider.text("oauth_page").isNotBlank() -> "网页授权"
                        provider.text("kind") == "alist" -> "提供未匹配其他挂载的路径"
                        else -> ""
                    }
                    Link(provider.text("label"), note) { kind = provider.text("kind") }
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
        val initial = enabled.singleOrNull()?.text("source_path")?.takeIf { it.startsWith('/') } ?: "/"
        Browser(initial, scan?.rows("roots").orEmpty(), actions,
            back = { if (firstRoot) actions.open(SOURCES) else close() },
            added = {
                if (!firstRoot) close()
                section = SourceSection.Files
                source = "/"; tab = "all"; query = ""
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
    val roots = remember(current) { current?.rows("roots").orEmpty() }
    val ignored = remember(current) { current?.rows("ignored").orEmpty() }
    val filters = remember(drives, roots) {
        linkedMapOf("/" to "全部来源").apply {
            drives.forEach { put(it.text("source_path"), it.text("display_name")) }
            roots.filterNot { it.optBoolean("auto") }.forEach { put(it.text("path"), it.text("path")) }
        }
    }
    LaunchedEffect(filters, ignored.isEmpty(), running) {
        if (running) return@LaunchedEffect
        if (source !in filters) source = "/"
        if (section == SourceSection.Ignored && ignored.isEmpty()) section = SourceSection.Files
    }
    fun selectSource(path: String) {
        source = path
        filesState.requestScrollToItem(0)
        linkedState.requestScrollToItem(0)
    }
    val records = remember(current, drives, pending) {
        current?.rows("records").orEmpty().mapNotNull { entry ->
            val files = entry.rows("files").filter {
                it.text("path") !in pending
            }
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
    val visible = remember(matching, tab) { if (tab == "all") matching else matching.filter { it.state == tab } }
    val ready = remember(visible) { visible.filter { it.state == "ready" && it.title != null } }
    val picked = remember(source, tab, query, current?.text("status")) { mutableStateListOf<String>() }
    var batch by remember { mutableStateOf<List<SourceRecord>>(emptyList()) }
    val tablet = split && !setup && current != null
    val showFilters = records.isNotEmpty() || running || query.isNotEmpty() || source != "/" || tab != "all"
    @Composable
    fun ConnectDrive() {
        val missing = page.strings("missing")
        SourceEmpty("hard-drive", "尚未连接网盘",
            if (missing.isEmpty()) "连接网盘后即可扫描视频文件" else "请连接 " + missing.joinToString("、") + " 后再扫描",
            if (drives.isEmpty()) "添加网盘" else "管理网盘") {
            if (drives.isEmpty()) subpage = "add" else section = SourceSection.Drives
        }
    }
    @Composable
    fun LinkedPanel() {
        lists.SaveableStateProvider("linked") {
            LinkedFiles(source, drives, actions, linkedState, if (tablet) null else ({ section = SourceSection.Files })) {
                SourcePicker(filters, source, ::selectSource)
            }
        }
    }
    if (fullLinked) {
        LinkedPanel()
        return
    }
    lists.SaveableStateProvider(if (tablet) section.name else "main") {
        val menu = buildList {
            add(MenuAction("添加网盘", "cloud-upload") { subpage = "add" })
            if (current != null) {
                if (enabled.isNotEmpty()) add(MenuAction("添加扫描目录", "folder") { subpage = "browse" })
                if (!tablet) add(MenuAction("已关联文件", "film") { section = SourceSection.Linked })
                if (!running && enabled.isNotEmpty()) {
                    add(MenuAction("扫描全部", "refresh") { actions.post(DISCOVERY) { scan = it } })
                    if (tablet) add(MenuAction("全量重扫", "refresh") { actions.post("$DISCOVERY?refresh=1") { scan = it } })
                }
            }
            add(MenuAction("刷新列表", "refresh", run = actions.refresh))
            add(MenuAction("任务中心", "/tasks") { actions.open("/tasks") })
        }
        @Composable
        fun AssociationFilters() {
            val counts = remember(matching) { matching.groupingBy { it.state }.eachCount() }
            Options {
                if (tablet) SourcePicker(filters, source, ::selectSource)
                associationFilters.forEach { (key, label) ->
                    val count = if (key == "all") matching.size else counts[key] ?: 0
                    MovieFilter(tab == key, if (tablet) "$label $count" else label) {
                        tab = key
                        if (tablet) filesState.requestScrollToItem(0)
                    }
                }
            }
            if (!running && ready.isNotEmpty()) {
                val chosen = ready.filter { it.path in picked }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton({
                        picked.clear()
                        if (chosen.size < ready.size) picked.addAll(ready.map { it.path })
                    }) { Text(if (chosen.size == ready.size) "取消全选" else "全选可确认项") }
                    Spacer(Modifier.weight(1f))
                    Button({ batch = chosen }, enabled = chosen.isNotEmpty() && !actions.busy) {
                        Text(if (chosen.isEmpty()) "批量关联" else "关联 ${chosen.size} 项")
                    }
                }
            }
        }
        fun LazyListScope.associationRows() {
            items(visible) { entry ->
                val label = when (entry.state) { "ready" -> "可确认"; "review" -> "待核对"; else -> "未识别" }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!running && entry.state == "ready" && entry.title != null) Checkbox(entry.path in picked, {
                        if (it) picked.add(entry.path) else picked.remove(entry.path)
                    }) else if (tablet && !running && ready.isNotEmpty()) Spacer(Modifier.width(MovieLayout.touch))
                    val title = entry.title?.displayTitle() ?: entry.data.text("name")
                    if (tablet) {
                        AssociationRow(entry, title, label) { record = entry }
                    } else Link(title, "$label · ${entry.files.size} 个文件\n${entry.path}") { record = entry }
                }
            }
        }
        fun LazyListScope.ignoredRows() {
            items(ignored) { entry ->
                Link(entry.text("name"), "恢复并重新扫描 · ${entry.text("path")}") {
                    actions.run {
                        actions.api.request("$DISCOVERY/ignore", json("path" to entry.text("path"), "name" to entry.text("name"), "ignored" to false))
                        scan = actions.api.request(DISCOVERY, JSONObject())
                    }
                }
            }
        }
        fun LazyListScope.drivePanel() {
            item { Block(if (tablet) "" else "网盘") {
                drives.forEach { drive ->
                    Link(drive.text("display_name"), drive.text("summary")) {
                        mount = drive.text("mount"); kind = drive.text("kind")
                    }
                }
                if (page.strings("missing").isNotEmpty()) Muted("未连接的挂载  " + page.strings("missing").joinToString("、"))
                Link("添加网盘") { subpage = "add" }
                if (setup && enabled.isNotEmpty()) Button({ subpage = "tmdb" }) { Text("使用已连接的网盘") }
            } }
        }
        fun LazyListScope.rootPanel(current: JSONObject) {
            if (tablet && enabled.isEmpty() && roots.isEmpty() && !running) {
                item { ConnectDrive() }
                return
            }
            item { Block(if (tablet) "" else "扫描目录") {
                roots.forEach { root ->
                    val path = root.text("path")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(path, Modifier.weight(1f))
                        if (root.optBoolean("auto")) Muted("自动识别")
                        else TextButton({ remove = path }, enabled = !actions.busy) { Text("移除") }
                    }
                }
                if (enabled.isNotEmpty()) Link("添加目录", "选择目录后自动扫描其中的视频和子目录") { subpage = "browse" }
                else if (tablet) Link("连接网盘", "连接后可添加扫描目录") {
                    if (drives.isEmpty()) subpage = "add" else section = SourceSection.Drives
                }
                ScanStatus(current, running, pollError)
                if (running || enabled.isNotEmpty()) Options {
                    if (running) TextButton({ actions.post(DISCOVERY, json("action" to "cancel")) { scan = it } }) { Text("停止扫描") }
                    else {
                        Button({ actions.post(DISCOVERY) { scan = it } }) { Text("扫描全部") }
                        TextButton({ actions.post("$DISCOVERY?refresh=1") { scan = it } }) { Text("全量重扫") }
                    }
                    TextButton({ actions.refresh() }) {
                        Text("刷新列表", color = MaterialTheme.colorScheme.onSurface.copy(.72f))
                    }
                }
                if (pending.isNotEmpty() || running) Link("查看任务") { actions.open("/tasks") }
            } }
        }
        if (tablet) {
            val notice = current.text("error").ifBlank { pollError }
                .ifBlank { current.strings("warnings").firstOrNull().orEmpty() }
            val stopped = current.text("status") == "cancelled"
            ManagementColumns(split = true, showList = true, sidebar = {
                SourceSidebar(section, records.size, roots.size, enabled.size, ignored.size,
                    running, current.text("error").isNotBlank(), page.strings("missing").isNotEmpty()) {
                    focus.clearFocus()
                    section = it
                }
            }) {
                when (section) {
                    SourceSection.Linked -> LinkedPanel()
                    SourceSection.Drives -> Pane(section.title, menu = menu) { drivePanel() }
                    SourceSection.Roots -> Pane(section.title, menu = menu) { rootPanel(current) }
                    SourceSection.Ignored -> Pane(section.title, menu = menu) { ignoredRows() }
                    SourceSection.Files -> Pane(section.title, menu = menu, state = filesState,
                        search = if (!showFilters) null else { modifier ->
                            SearchField(query, "搜索片名或目录", modifier) {
                                query = it
                                filesState.requestScrollToItem(0)
                            }
                        },
                        toolbar = {
                            if (showFilters) AssociationFilters()
                            if (running) Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) { ScanStatus(current, true, pollError, compact = true) }
                                TextButton({ actions.post(DISCOVERY, json("action" to "cancel")) { scan = it } },
                                    enabled = !actions.busy) { Text("停止扫描") }
                            }
                        }) {
                        if (!running && showFilters && (notice.isNotBlank() || stopped)) item {
                            Column { ScanStatus(current, false, pollError, compact = true) }
                        }
                        if (visible.isEmpty() && !running) item {
                            when {
                                showFilters ->
                                    SourceEmpty("search", "没有匹配的文件", action = "清除筛选") {
                                        query = ""; tab = "all"; selectSource("/")
                                    }
                                pending.isNotEmpty() -> SourceEmpty("hourglass", "正在关联文件", action = "查看任务") {
                                    actions.open("/tasks")
                                }
                                enabled.isEmpty() -> ConnectDrive()
                                notice.isNotBlank() || stopped -> SourceEmpty("folder",
                                    if (stopped) "扫描已停止" else "扫描提示", notice, "查看扫描目录") {
                                    section = SourceSection.Roots
                                }
                                roots.isEmpty() -> SourceEmpty("folder", "选择要扫描的目录",
                                    "添加后自动扫描目录和子目录中的视频", "添加目录") { subpage = "browse" }
                                else -> SourceEmpty("check", "没有待关联的文件",
                                    "已添加 ${roots.size} 个扫描目录", "扫描全部") {
                                    actions.post(DISCOVERY) { scan = it }
                                }
                            }
                        }
                        associationRows()
                    }
                }
            }
            return@SaveableStateProvider
        }
        Pane(if (setup) "添加片源" else "元数据", if (setup) ({ actions.open(HOME) }) else null, menu) {
            drivePanel()
            if (current == null) return@Pane
            if (enabled.isNotEmpty() || roots.isNotEmpty() || running) rootPanel(current)
            item { Block("文件关联") {
                if (filters.size > 1) SourcePicker(filters, source, ::selectSource)
                Link("已关联文件") { section = SourceSection.Linked }
                SearchField(query, "搜索片名或目录", Modifier.fillMaxWidth()) { query = it }
                AssociationFilters()
                if (visible.isEmpty() && !running) Muted(if (query.isBlank()) "当前范围没有待处理的文件" else "没有匹配的结果")
            } }
            associationRows()
            if (ignored.isNotEmpty()) item { Muted("已忽略 · 全部来源") }
            ignoredRows()
        }
    }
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
    if (batch.isNotEmpty()) Confirm("确认关联？", "将关联所选 ${batch.size} 项中的 ${batch.sumOf { it.files.size }} 个文件。", { batch = emptyList() }) {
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
    val ready = tested?.optBoolean("image_ok") == true
    Pane("海报和影视资料", { if (!form.busy) back() }) {
        item { Block("TMDB") {
            if (saved) Muted("密钥已保存，留空沿用。")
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
private fun Browser(initial: String, roots: List<JSONObject>, actions: Actions, back: () -> Unit, added: () -> Unit) {
    var path by remember { mutableStateOf(initial) }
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
                if (path == "/") back() else path = path.substringBeforeLast('/').ifBlank { "/" }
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
                val folders = data!!.rows("folders")
                if (target != "/") item {
                    val exists = roots.any { !it.optBoolean("auto") && it.text("path") == target }
                    Button({ form.run {
                        actions.api.request("$DISCOVERY/roots", json("path" to target, "action" to "add"))
                        added()
                    } }, enabled = !exists && !form.busy) { Text(if (exists) "已添加" else "添加此目录并扫描") }
                }
                if (folders.isEmpty()) item { Muted("没有子目录") }
                items(folders) { folder -> Link(folder.text("name")) {
                    if (!form.busy) { form.error = ""; path = folder.text("path") }
                } }
            }
        }
    }
}

@Composable
private fun Drive(type: JSONObject, existing: JSONObject?, actions: Actions, back: () -> Unit, saved: (Boolean) -> Unit) {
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
    var status by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    val route = DRIVES + Uri.encode(mount.trim()) + "/"
    val fields = type.rows("fields")
    val oauth = type.text("oauth_page")
    val qr = type.text("qr_app")
    val valid = passthrough || (mount.trim() !in listOf("", ".", "..", "*") && '/' !in mount)
    fun payload() = json("kind" to kind, "mount" to mount.trim(), "create" to (existing == null))
    fun done(result: JSONObject, connected: Boolean = true) {
        actions.toast(result.text("message").ifBlank { result.text("status").ifBlank { "已更新网盘" } })
        saved(connected)
    }
    fun update(action: String) = form.run {
        val result = actions.api.request(route + action, JSONObject())
        done(result, result.optBoolean("enabled", false))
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
        if (existing != null) item { Block(existing.text("display_name")) {
            Muted(existing.text("summary"))
            existing.strings("status_notes").forEach { Muted(it) }
            if (status.isNotBlank()) Muted(status)
            if (login.isEmpty()) TextButton({ form.run {
                status = ""
                try { status = actions.api.request(route + "test", JSONObject()).text("status") }
                finally { actions.refresh() }
            } }, enabled = !form.busy) { Text("检测连接") }
        } }
        else if (!passthrough) item {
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
        if (existing != null && login.isEmpty() && changes.isEmpty()) item { Block("管理连接") {
            Link(if (existing.optBoolean("enabled")) "停用" else "启用") { update("toggle") }
            val delegated = existing.optBoolean("delegated")
            if (delegated || existing.optBoolean("can_delegate")) {
                Link(if (delegated) "改回由本网盘提供" else "改由透传提供", existing.text("scope")) {
                    update(if (delegated) "reclaim" else "delegate")
                }
            }
            Link("移除网盘") { removing = true }
        } }
    }
    if (removing) Confirm("移除 ${existing?.text("display_name")}？", "只清除本机连接配置，不删除网盘文件。", { removing = false }) {
        removing = false; update("delete")
    }
}

@Composable
private fun LinkedFiles(source: String, drives: List<JSONObject>, actions: Actions,
                        state: LazyListState, close: (() -> Unit)?,
                        filter: @Composable () -> Unit) {
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedId by rememberSaveable { mutableStateOf("") }
    val form = sourceForm()
    fun load() = form.run { data = actions.api.request("/manager/association/linked") }
    LaunchedEffect(Unit) { load() }
    val records = remember(data, source, drives) {
        data?.rows("records").orEmpty().mapNotNull { title ->
            val files = title.rows("files").filter { matchesSource(it.text("path"), source, drives) }
            if (files.isEmpty()) null else SourceRecord(title, files)
        }
    }
    records.find { it.data.text("title_id") == selectedId }?.let { entry ->
        val title = entry.data
        Pane(title.text("name"), { selectedId = "" }) {
            item { Link("作品详情", "${title.displayTitle()} · ${title.text("title_id")} · ${entry.files.size} 个文件") {
                actions.open(title.text("detail_url"))
            } }
            items(entry.files) { file ->
                Block(file.text("position") + "  " + file.text("target")) {
                    Text(file.text("name")); Muted(file.text("path"))
                }
            }
        }
        return
    }
    val term = query.trim()
    val filtered = remember(records, term) {
        if (term.isEmpty()) records else records.filter { entry ->
            entry.data.text("name").contains(term, true) || entry.data.text("title_id").contains(term, true) ||
                entry.files.any { it.text("path").contains(term, true) }
        }
    }
    Pane("已关联文件", close, listOf(MenuAction("刷新列表", "refresh") { load() }),
        state = if (data == null) null else state, search = { modifier ->
            SearchField(query, "搜索片名、IMDb ID 或路径", modifier) {
                query = it
                state.requestScrollToItem(0)
            }
        }, toolbar = { filter(); Feedback(form) }) {
        if (data != null && filtered.isEmpty()) item { Muted("当前范围没有匹配的已关联文件") }
        items(filtered) { entry ->
            val id = entry.data.text("title_id")
            Link(entry.data.displayTitle(), "${entry.files.size} 个文件 · $id", leading = {
                Artwork(Uri.decode(entry.data.text("poster").removePrefix("/static/")),
                    Modifier.size(52.dp, 78.dp).clip(MaterialTheme.shapes.extraSmall))
            }) { selectedId = id }
        }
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
            Muted(record.path)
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
                Link(result.text("name"), listOf(result.text("year"), if (media == "tv") "剧集" else "电影", result.text("original_name")).filter(String::isNotBlank).joinToString(" · ")) {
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
            else Text(selected.displayTitle())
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
                if (targets.isNotEmpty()) Muted("示例文件  " + targets.first().text("name"))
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
                    Text(file.text("name"))
                    Muted(path.substringBeforeLast('/'))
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
