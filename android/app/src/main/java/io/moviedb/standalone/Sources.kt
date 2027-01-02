package io.moviedb.standalone

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.state.ToggleableState
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

private const val DISCOVERY = "/manager/discovery"
private const val JOBS = "/manager/association/jobs"
private const val DRIVES = "/manager/drives/"
private val associationFilters = listOf("review" to "待识别", "unknown" to "未识别", "linked" to "已关联")
private val validTitleId = Regex("^(?:tt[0-9]+|tmdb-(?:m|tv)-[1-9][0-9]*|local-[a-z0-9]{6,24})$")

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
    val state = when (recognition?.text("status")) {
        "ready", "review" -> "review"
        else -> "unknown"
    }
}

private data class SourceGroup(val key: String, val records: List<SourceRecord>)
private data class SourceFolder(val path: String, val label: String, val groups: List<SourceGroup>)

// 以文件归属为准。同一作品跨目录时分开展示，父子目录同时选中时只归到最深的一层。
private fun sourceFolders(paths: List<String>, rows: List<SourceRecord>, linked: Boolean): List<SourceFolder> {
    val byPath = paths.associateWithTo(linkedMapOf()) { mutableListOf<SourceRecord>() }
    fun folder(file: JSONObject): String {
        var path = file.text("path")
        while (path.isNotEmpty()) {
            if (path in byPath) return path
            path = path.substringBeforeLast('/', "")
        }
        return ""
    }
    for (row in rows) {
        row.files.groupBy(::folder).forEach { (path, files) ->
            byPath.getOrPut(path) { mutableListOf() }.add(row.copy(files = files))
        }
    }
    val names = paths.groupingBy { it.substringAfterLast('/') }.eachCount()
    return byPath.map { (path, entries) ->
        val name = path.substringAfterLast('/')
        val label = when {
            path.isBlank() -> "其他文件"
            names[name] == 1 -> name
            else -> path
        }
        val groups = entries.groupBy { if (linked) it.data.text("title_id") else it.groupId }
            .map { (id, records) -> SourceGroup("$path\u0000$id", records) }
        SourceFolder(path, label, groups)
    }
}

@Composable
private fun DriveCard(drive: JSONObject, roots: List<JSONObject>, actions: Actions,
                      deleted: () -> Unit, edit: () -> Unit, add: () -> Unit,
                      remove: (String) -> Unit, jump: (String) -> Unit, tree: (@Composable () -> Unit)? = null) {
    val route = DRIVES + Uri.encode(drive.text("mount")) + "/"
    val enabled = drive.optBoolean("enabled")
    val delegated = drive.optBoolean("delegated")
    var removing by remember { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    fun update(action: String) = actions.post(route + action)
    val menu = buildList {
        if (tree != null) add(MenuAction("连接设置", "pencil", run = edit))
        add(MenuAction("检测连接", "refresh") {
            actions.run {
                try { actions.toast(actions.api.request(route + "test", JSONObject()).text("status")) }
                finally { actions.refresh() }
            }
        })
        add(MenuAction(if (enabled) "停用" else "启用", "plug") { update("toggle") })
        if (delegated || drive.optBoolean("can_delegate")) add(MenuAction(
            if (delegated) "改回由本网盘提供" else "改由透传提供", "network"
        ) { update(if (delegated) "reclaim" else "delegate") })
        add(MenuAction("移除网盘", "trash-2") { removing = true })
    }
    @Composable
    fun Controls(modifier: Modifier) {
        val summary = when (roots.size) {
            0 -> "未选择"
            1 -> roots.first().text("path").substringAfterLast('/')
            else -> "${roots.size} 个"
        }
        OutlinedButton({ managing = true }, modifier, contentPadding = PaddingValues(horizontal = 14.dp)) {
            Text("扫描目录 · $summary", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(edit) { Text("连接设置") }
    }
    Block("") {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wide = maxWidth >= 600.dp && LocalDensity.current.fontScale <= 1.3f
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)) {
                    DriveLogo(drive, 38.dp)
                    Column(Modifier.weight(1f)) {
                        Text(drive.text("display_name"), style = MaterialTheme.typography.titleMedium)
                        Text(listOf(drive.text("status_text"), drive.text("account"), drive.text("keepalive_text"))
                            .filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                            color = if (drive.optBoolean("has_problem")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (wide && tree == null) Controls(Modifier.widthIn(max = 218.dp))
                    MenuButton(actions = menu)
                }
                if (!wide && tree == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Controls(Modifier.weight(1f)) }
            }
        }
        drive.strings("status_notes").forEach { Muted(it) }
        tree?.invoke()
    }
    if (managing) AlertDialog(onDismissRequest = { managing = false }, title = { Text("扫描目录") },
        text = {
            LazyColumn {
                if (roots.isEmpty()) item { Muted("还没有选择扫描目录") }
                items(roots) { root ->
                    val target = root.text("path")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            Link(target.substringAfterLast('/'), target) { managing = false; jump(target) }
                        }
                        if (root.optBoolean("auto")) Muted("自动识别")
                        else TextButton({ managing = false; remove(target) }, enabled = !actions.busy) { Text("移除") }
                    }
                }
            }
        }, dismissButton = { TextButton({ managing = false }) { Text("关闭") } },
        confirmButton = { Button({ managing = false; add() }, enabled = enabled && !delegated && !actions.busy) {
            Text("添加目录")
        } })
    if (removing) Confirm("移除 ${drive.text("display_name")}？", "只清除本机连接配置，不删除网盘文件。",
        { removing = false }) {
        removing = false
        actions.post(route + "delete") { actions.refresh(); deleted() }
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
        if (LocalPageActive.current) LinearProgressIndicator(Modifier.fillMaxWidth())
        else Spacer(Modifier.height(4.dp))
    }
    if (scan.text("status") == "cancelled") Muted("扫描已停止")
    if (scan.text("error").isNotBlank()) Text(scan.text("error"), color = MaterialTheme.colorScheme.error)
    scan.strings("warnings").take(if (compact) 1 else 5).forEach { Muted(it) }
    if (pollError.isNotBlank()) Muted(pollError)
}

@Composable
internal fun Sources(page: JSONObject, actions: Actions, split: Boolean, onEditor: (Boolean) -> Unit, back: (() -> Unit)? = null) {
    val types = remember(page) { page.rows("types") }
    val drives = remember(page) { page.rows("drives") }
    val enabled = drives.filter { it.optBoolean("enabled") }
    val lists = rememberSaveableStateHolder()
    var showIgnored by rememberSaveable { mutableStateOf(false) }
    var showTree by rememberSaveable { mutableStateOf(false) }
    var chooseDrive by remember { mutableStateOf(false) }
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
    var tab by rememberSaveable { mutableStateOf("review") }
    var query by rememberSaveable { mutableStateOf("") }
    var linkedQuery by rememberSaveable { mutableStateOf("") }
    var selectedId by rememberSaveable { mutableStateOf("") }
    var collapsed by rememberSaveable(source, tab) { mutableStateOf(listOf<String>()) }
    var jumpTarget by remember { mutableStateOf<String?>(null) }
    var unfolded by rememberSaveable(source, tab) { mutableStateOf(listOf<String>()) }
    var linked by remember { mutableStateOf<List<JSONObject>?>(null) }
    var scan by remember(page) { mutableStateOf(page.optJSONObject("scan")) }
    var remove by remember { mutableStateOf("") }
    val close = { subpage = ""; kind = ""; mount = ""; record = null }
    val type = types.find { it.text("kind") == kind }
    fun selectSource(path: String) {
        focus.clearFocus()
        chooseDrive = false
        selectedId = ""
        source = path
        showIgnored = false
        showTree = false
        jumpTarget = null
        filesState.requestScrollToItem(0)
        linkedState.requestScrollToItem(0)
    }
    fun openDrive(drive: JSONObject) = selectSource(drive.text("source_path"))
    LaunchedEffect(page) {
        if (addedPath.isNotEmpty() && drives.any { it.text("source_path") == addedPath }) {
            selectSource(addedPath)
            addedPath = ""
        }
    }
    SideEffect { onEditor(type != null || subpage.isNotEmpty() || record != null) }
    if (type != null) {
        Drive(type, drives.find { it.text("mount") == mount }, actions,
            back = { kind = ""; mount = "" }, saved = { connected, name ->
                val added = mount.isEmpty()
                close()
                if (connected && added) addedPath = if (name == "*") "*" else "/$name"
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
    fun rescan() {
        actions.run {
            try { scan = actions.api.request(DISCOVERY, JSONObject()) }
            catch (e: Exception) { actions.toast("变更已保存，启动扫描失败。${e.feedback()}"); actions.refresh() }
        }
    }
    if (subpage == "browse") {
        Browser(source, drives, scan?.rows("roots").orEmpty(), actions,
            back = close,
            added = { target ->
                close()
                tab = "review"; query = ""
                jumpTarget = target
                rescan()
            })
    }
    record?.let { Match(it, actions, close); return }
    val current = scan
    val running = current?.text("status").orEmpty() in listOf("running", "recognizing")
    val pending = remember(current) { current?.strings("pending_paths").orEmpty().toSet() }
    var pollError by remember { mutableStateOf("") }
    ActivePageEffect(current, actions.busy) {
        if (current == null || actions.busy) return@ActivePageEffect
        pollError = ""
        if (!running && pending.isEmpty()) return@ActivePageEffect
        try {
            delay(if (running) 2200L else 3000L)
            scan = actions.api.request(DISCOVERY)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { pollError = e.feedback() }
    }
    val roots = remember(current, page) {
        if (current?.text("status") == "idle") page.strings("roots").map { json("path" to it) }
        else current?.rows("roots").orEmpty()
    }
    val ignored = remember(current) { current?.rows("ignored").orEmpty() }
    val folders = remember(roots, drives) {
        roots.groupBy { owner(it.text("path"), drives)?.text("source_path") ?: "/" }
    }
    val drive = drives.find { it.text("source_path") == source }
    LaunchedEffect(page, roots, running, actions.busy) {
        if (running || actions.busy) return@LaunchedEffect
        if (source != "/" && drive == null) selectSource("/")
        if (ignored.isEmpty()) showIgnored = false
    }
    val records = remember(current, pending) {
        current?.rows("records").orEmpty().mapNotNull { entry ->
            if (running && entry.optJSONObject("recognition")?.text("status") == "ready") return@mapNotNull null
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
    ActivePageEffect(page, pending, running) {
        linkedError = ""
        try { linked = actions.api.request("/manager/association/linked").rows("records") }
        catch (e: CancellationException) { throw e }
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
    val grouped = remember(matching) { matching.groupBy { it.state } }
    val counts = remember(grouped) { grouped.mapValues { (_, rows) -> rows.distinctBy { it.groupId }.size } }
    val isLinked = tab == "linked"
    val scopeName = drive?.text("display_name") ?: "全部来源"
    val listState = if (isLinked) linkedState else filesState
    val activeRoots = if (source == "/") roots else folders[source].orEmpty()
    val visibleRecords = if (isLinked) associated else grouped[tab].orEmpty()
    val sections = remember(activeRoots, visibleRecords, isLinked) {
        sourceFolders(activeRoots.map { it.text("path") }, visibleRecords, isLinked)
    }
    val warning = !isLinked && !running && current != null && (pollError.isNotEmpty() ||
        current.text("error").isNotEmpty() || current.text("status") == "cancelled" || current.strings("warnings").isNotEmpty())
    val starts = remember(sections, collapsed, source, warning) {
        var index = (if (drive != null) 1 else 0) + (if (warning) 1 else 0)
        sections.associate { section ->
            val start = index++
            if (section.path !in collapsed) index += section.groups.size
            section.path to start
        }
    }
    val activeFolder by remember(listState, starts) {
        derivedStateOf {
            val first = listState.firstVisibleItemIndex
            starts.entries.lastOrNull { it.value <= first }?.key ?: starts.keys.firstOrNull()
        }
    }
    // 记录已测量的行高，未进入视口的作品按标准海报行估算。索引变化时丢弃旧尺寸。
    val density = LocalDensity.current
    val rowHeight = with(density) { 82.dp.roundToPx() }
    val measured = remember(starts, sections, tab, density) { mutableMapOf<Int, Int>() }
    fun folderProgress(path: String): Float {
        val header = starts[path] ?: return 0f
        val layout = listState.layoutInfo
        if (!listState.canScrollBackward) return 0f
        if (!listState.canScrollForward) return 1f
        // 第一个目录从网盘卡片开始计量。中间目录的终点是下一个标题，末目录的终点是实际滚动下限。
        val start = if (header == starts.values.first()) 0 else header
        val next = starts.values.firstOrNull { it > header }
        val gap = layout.mainAxisItemSpacing
        for (item in layout.visibleItemsInfo) measured[item.index] = item.size
        val first = listState.firstVisibleItemIndex
        fun distance(from: Int, to: Int) = (from until to).sumOf { (measured[it] ?: rowHeight) + gap }
        val offset = distance(start, first) + listState.firstVisibleItemScrollOffset
        val range = if (next != null) distance(start, next) else {
            // 末尾的 FolderEndSpace 是顶对齐留白，不是一行作品。
            val content = distance(start, layout.totalItemsCount - 1)
            maxOf(distance(start, header), content + layout.afterContentPadding - layout.viewportEndOffset)
        }
        return (offset.toFloat() / range.coerceAtLeast(1)).coerceIn(0f, 1f)
    }
    fun jump(path: String) {
        focus.clearFocus()
        selectedId = ""
        showTree = false
        showIgnored = false
        collapsed = collapsed - path
        jumpTarget = path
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
        SourceSidebar(drives, folders, if (showIgnored) null else source, ignored.size, missing, activeFolder, sidebarState,
            if (split) null else ({ showTree = false }), add = { subpage = "add" },
            select = ::selectSource, jump = ::jump, progress = ::folderProgress,
            scan = scanAll, showIgnored = {
                selectedId = ""; showTree = false; showIgnored = true
            })
    }
    @Composable
    fun Filters() {
        if (!split) MovieFilter(source != "/", scopeName, dropdown = true) { focus.clearFocus(); showTree = true }
        Options {
            associationFilters.forEach { (key, label) ->
                val count = if (key == "linked") {
                    if (linked == null) "" else " ${associated.size}"
                } else " ${counts[key] ?: 0}"
                MovieFilter(tab == key, label + count) {
                    if (tab != key && key != "linked") filesState.requestScrollToItem(0)
                    jumpTarget = null
                    tab = key
                }
            }
        }
        if (running && current != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { ScanStatus(current, true, pollError, compact = true) }
            TextButton({ actions.post(DISCOVERY, json("action" to "cancel")) { scan = it } },
                enabled = !actions.busy) { Text("停止扫描") }
        }
    }
    fun LazyListScope.folderRows(section: SourceFolder) {
        val path = section.path
        val closed = path in collapsed
        item(key = "folder:$path") {
            SourceFolderHeader(section.label, section.groups.size, !closed, Modifier.animateItem()) {
                if (listState.firstVisibleItemIndex == starts[path]) jumpTarget = path
                collapsed = if (closed) collapsed - path else collapsed + path
            }
        }
        if (closed) return
        items(section.groups, key = { it.key }) { group ->
            val entries = group.records
            val id = group.key
            val entry = entries.first()
            val open = id in unfolded
            Column(Modifier.animateItem()) {
                if (isLinked) {
                    val first = entry.files.first().text("path")
                    AssociationRow(entry.data, "", if (entry.files.size == 1) first else first.substringBeforeLast('/'),
                        entry.files.size) { selectedId = id }
                } else {
                    AssociationRow(localPosters[entry.groupId] ?: entry.title, entry.data.text("name"),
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
            isLinked -> SourceEmpty("film", "当前范围没有已关联文件", action = "查看待识别项") { tab = "review" }
            scoped.isNotEmpty() -> {
                val next = associationFilters.first { !grouped[it.first].isNullOrEmpty() }
                SourceEmpty("check", "当前范围没有${associationFilters.first { it.first == tab }.second}的文件",
                    action = "查看${next.second}") { tab = next.first }
            }
            pending.isNotEmpty() -> SourceEmpty("hourglass", "正在导入媒体库", action = "查看任务") { actions.open("/tasks") }
            enabled.isEmpty() -> SourceEmpty("hard-drive", "尚未连接网盘",
                page.strings("missing").joinToString("、").let { if (it.isEmpty()) "" else "请连接 $it 后再扫描" },
                if (drives.isEmpty()) "添加网盘" else "管理网盘") {
                if (drives.isEmpty()) subpage = "add" else if (drives.size == 1) openDrive(drives.first()) else chooseDrive = true
            }
            activeRoots.isEmpty() -> SourceEmpty("folder", "选择要扫描的目录", action = if (target == null) "选择网盘" else "添加目录") {
                if (target != null) { openDrive(target); subpage = "browse" } else chooseDrive = true
            }
            else -> SourceEmpty("check", "当前范围没有待关联文件", action = "查看已关联") { tab = "linked" }
        }
    }
    ManagementColumns(split, showTree, listOf(source, showIgnored, selectedId), sidebar = { Sidebar() }) {
        val selected = if (selectedId.isEmpty()) null else sections.firstNotNullOfOrNull { folder ->
            folder.groups.find { it.key == selectedId }?.records?.first()
        }
        when {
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
                item { Link("作品详情", "${selected.data.displayTitle()} · ${selected.data.text("title_id")} · ${selected.files.size} 个文件",
                    { AssociationPoster(selected.data) }) { actions.open(selected.data.text("detail_url")) } }
                items(selected.files) { file ->
                    Block(file.text("position") + "  " + file.text("target"), "video") {
                        Text(file.text("name")); Muted(file.text("path"))
                    }
                }
            }
            else -> {
                val ready = !isLinked || (linked != null && linkedError.isEmpty())
                val target = jumpTarget?.let { starts[it] }
                LaunchedEffect(target, jumpTarget, ready) {
                    if (!ready || target == null) return@LaunchedEffect
                    withFrameNanos { }
                    listState.animateScrollToItem(target)
                    if (listState.firstVisibleItemIndex < target) {
                        withFrameNanos { }
                        listState.animateScrollToItem(target)
                    }
                    jumpTarget = null
                }
                Pane("文件关联", back = back, menu = menu,
                    state = if (ready) listState else null,
                    search = { modifier ->
                        SearchField(if (isLinked) linkedQuery else query,
                            if (isLinked) "搜索片名、IMDb ID 或路径" else "搜索片名或目录", modifier) {
                            if (isLinked) { linkedQuery = it; linkedState.requestScrollToItem(0) }
                            else { query = it; filesState.requestScrollToItem(0) }
                        }
                    }, toolbar = { Filters() }) {
                    if (drive != null) item(key = "drive:$source") {
                        DriveCard(drive, activeRoots, actions, deleted = { selectSource("/") },
                            edit = { mount = drive.text("mount"); kind = drive.text("kind") },
                            add = { subpage = "browse" }, remove = { remove = it }, jump = ::jump)
                    }
                    if (warning) item { Column { ScanStatus(current!!, false, pollError, compact = true) } }
                    when {
                        !ready && linkedError.isNotEmpty() -> item { Link("重新加载", linkedError, action = actions.refresh) }
                        !ready -> item { if (LocalPageActive.current) LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        else -> {
                            sections.forEach { folderRows(it) }
                            if (sections.all { it.groups.isEmpty() } && (!running || isLinked)) item { Empty() }
                            if (sections.isNotEmpty() && (drive != null || sections.size > 1)) {
                                item { FolderEndSpace(listState, sections.last().path) }
                            }
                        }
                    }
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
            try { scan = actions.api.request(DISCOVERY, JSONObject()) }
            catch (e: Exception) { actions.refresh(); throw e }
        }
    }
}

// 只补齐最后一个短目录缺少的高度，让它的标题也能滚到顶部。
@Composable
private fun FolderEndSpace(state: LazyListState, path: String) {
    val height by remember(state, path) {
        derivedStateOf {
            val layout = state.layoutInfo
            val start = layout.visibleItemsInfo.find { it.key == "folder:$path" } ?: return@derivedStateOf 0
            val end = layout.visibleItemsInfo.find { it.index == layout.totalItemsCount - 2 } ?: return@derivedStateOf 0
            (layout.viewportEndOffset - layout.afterContentPadding - layout.mainAxisItemSpacing -
                (end.offset + end.size - start.offset)).coerceAtLeast(0)
        }
    }
    Spacer(Modifier.height(with(LocalDensity.current) { height.toDp() }))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Browser(initial: String, drives: List<JSONObject>, roots: List<JSONObject>, actions: Actions, back: () -> Unit, added: (String) -> Unit) {
    val boundary = if (initial == "*") "/" else initial
    val form = sourceForm()
    val existing = roots.filterNot { it.optBoolean("auto") }.map { it.text("path") }
    var selected by rememberSaveable(initial) { mutableStateOf(arrayListOf<String>()) }
    val expanded = remember(initial) { mutableStateMapOf(boundary to true) }
    val children = remember(initial) { mutableStateMapOf<String, List<JSONObject>>() }
    val errors = remember(initial) { mutableStateMapOf<String, String>() }
    var automatic by rememberSaveable { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    fun load(path: String) {
        errors.remove(path)
        scope.launch {
            try {
                children[path] = actions.api.request("$DISCOVERY/browse?path=" + Uri.encode(path))
                    .rows("folders").filter { matchesSource(it.text("path"), initial, drives) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { errors[path] = e.feedback() }
        }
    }
    LaunchedEffect(boundary) { load(boundary) }
    val drive = drives.find { it.text("source_path") == initial }
    val covered = existing.filter { child -> selected.any { child.startsWith("$it/") } }
    fun LazyListScope.tree(path: String, depth: Int) {
        val rows = children[path]
        val error = errors[path]
        when {
            error != null -> item { TextButton({ load(path) }) { Text("$error · 重试") } }
            rows == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            rows.isEmpty() -> item { Muted("没有子目录") }
            else -> for (folder in rows) {
                val target = folder.text("path")
                val open = expanded[target] == true
                item(key = target) {
                    val included = target in existing || (existing + selected).any { target.startsWith("$it/") }
                    val state = when {
                        included || target in selected -> ToggleableState.On
                        (existing + selected).any { it.startsWith("$target/") } -> ToggleableState.Indeterminate
                        else -> ToggleableState.Off
                    }
                    Row(Modifier.padding(start = (depth.coerceAtMost(6) * 16).dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        IconButton({
                            expanded[target] = !open
                            if (!open && target !in children) load(target)
                        }, enabled = !form.busy) {
                            Glyph(if (open) "chevron-down" else "next", LocalContentColor.current)
                        }
                        Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(enabled = !included && !form.busy) {
                            selected = ArrayList(if (target in selected) selected - target else
                                selected.filterNot { it.startsWith("$target/") } + target)
                        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TriStateCheckbox(state, onClick = null, enabled = !included)
                            Text(folder.text("name"), Modifier.weight(1f))
                            if (included) Muted(if (target in existing) "已添加" else "已包含")
                        }
                    }
                }
                if (open) tree(target, depth + 1)
            }
        }
    }
    ModalBottomSheet(onDismissRequest = { if (!form.busy) back() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (drive != null) DriveLogo(drive)
                Column {
                    Text(drive?.text("display_name") ?: "全部网盘", style = MaterialTheme.typography.titleMedium)
                    Muted("选择影视目录，扫描时会包含所有子目录")
                }
            }
            LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth().padding(vertical = 12.dp)) { tree(boundary, 0) }
            if (covered.isNotEmpty()) Muted("会合并 " + covered.joinToString("、", limit = 3) { it.substringAfterLast('/') })
            Feedback(form)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(enabled = !form.busy) { automatic = !automatic },
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(automatic, onCheckedChange = null)
                    Text("自动导入", Modifier.padding(start = 6.dp))
                }
                TextButton(back, enabled = !form.busy) { Text("取消") }
                Button({ form.run {
                    actions.api.request("$DISCOVERY/roots", json("paths" to JSONArray(selected), "auto_import" to automatic))
                    added(selected.first())
                } }, enabled = selected.isNotEmpty() && !form.busy) {
                    Text(if (selected.size > 1) "添加 ${selected.size} 个目录" else "添加目录")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Drive(type: JSONObject, existing: JSONObject?, actions: Actions, back: () -> Unit, onboarding: Boolean = false, saved: (Boolean, String) -> Unit) {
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
    val startLogin = {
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
    }
    val webLogin = oauth.startsWith("https://")
    val alternate = type.optJSONObject("alternate")
    val otherLogin = alternate != null || qr.isNotBlank() || webLogin
    val dialogTitle = if (otherLogin) "其他登录方式" else "高级设置"
    fun save(name: String, values: Map<String, String>, driver: String = kind) {
        form.run {
            val body = payload().put("kind", driver).put("mount", name.trim()).put("config", JSONObject(values))
            val result = actions.api.request(DRIVES + "save", body)
            mount = name.trim()
            done(result, existing?.optBoolean("enabled") != false)
        }
    }
    fun authorize() {
        form.run { done(actions.api.request(DRIVES + "oauth", payload().put("url", returned.trim()))) }
    }
    if (onboarding && advanced) {
        var useAlternate by remember { mutableStateOf(alternate != null) }
        val driver = if (useAlternate && alternate != null) alternate else type
        val primaryDraft = remember { mutableStateMapOf<String, String>().apply { putAll(changes) } }
        val alternateDraft = remember { mutableStateMapOf<String, String>() }
        val draft = if (useAlternate) alternateDraft else primaryDraft
        var name by remember { mutableStateOf(mount) }
        val allowed = passthrough || (name.trim() !in listOf("", ".", "..", "*") && '/' !in name)
        fun dismiss() {
            if (!form.busy) { advanced = false; form.error = "" }
        }
        Dialog(::dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            val floating = WindowInsets.isImeVisible && WindowInsets.ime.getBottom(LocalDensity.current) == 0
            BoxWithConstraints(Modifier.fillMaxSize().imePadding().padding(16.dp), contentAlignment = Alignment.Center) {
                val shift = if (floating && maxWidth >= 1040.dp) -maxWidth * .24f else 0.dp
                Surface(Modifier.offset(x = shift).widthIn(max = 512.dp).fillMaxWidth().heightIn(max = minOf(736.dp, maxHeight * .90f)),
                    shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.padding(horizontal = 24.dp)) {
                        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(dialogTitle, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                            IconButton(::dismiss, enabled = !form.busy) {
                                Glyph("x", LocalContentColor.current, Modifier.size(20.dp))
                            }
                        }
                        if (alternate != null) Options {
                            MovieFilter(useAlternate, type.text("alternate_label")) {
                                if (!form.busy) { useAlternate = true; form.error = "" }
                            }
                            MovieFilter(!useAlternate, "手动填写凭据") {
                                if (!form.busy) { useAlternate = false; form.error = "" }
                            }
                        }
                        key(driver.text("kind")) {
                            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                                .padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (!passthrough) {
                                    Input("挂载名", name) { name = it; form.error = "" }
                                    if (!allowed) Muted("请填写有效的挂载名，不能包含 /。")
                                }
                                Fields(driver.rows("fields").sortedBy { it.optBoolean("advanced") }, null, null, draft)
                            }
                        }
                        Feedback(form)
                        Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 18.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
                            TextButton(::dismiss, enabled = !form.busy) { Text("取消") }
                            Button({ save(name, draft.toMap(), driver.text("kind")) }, enabled = allowed && !form.busy) { Text("检测并保存") }
                        }
                    }
                }
            }
        }
    }
    val editor: LazyListScope.() -> Unit = {
        if (onboarding) item {
            val label = type.text("label").substringBefore("（")
            SetupHeading("连接$label", when {
                qr.isNotBlank() -> "使用 $qr 扫描二维码，在手机上确认后自动连接。"
                oauth.isNotBlank() -> "打开授权页并按照提示完成网盘授权。"
                else -> "填写连接信息，检测通过后即可选择影视目录。"
            })
        } else item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)) {
                DriveLogo(type, 32.dp)
                Text(existing?.text("display_name") ?: type.text("label"), style = listTitleStyle)
            }
        }
        if (existing == null && !passthrough && !onboarding) item {
            Input("挂载名", mount) { if (!form.busy) { mount = it; login = ""; picture = null; form.error = "" } }
            if (!valid) Muted("请填写有效的挂载名，不能包含 /。")
        }
        if (passthrough) item { Muted("未匹配其他挂载的路径由透传提供。若服务运行在其他设备，请填写该设备的地址。") }
        if (qr.isNotBlank()) item {
            val content: @Composable ColumnScope.() -> Unit = {
                val canStart = valid && !form.busy && changes.isEmpty()
                if (onboarding && login.isEmpty()) SetupPrimary("获取二维码", canStart, startLogin)
                else Options {
                    Button(startLogin, enabled = canStart) { Text(if (login.isEmpty()) "获取二维码" else "重新获取") }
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
            }
            if (onboarding) Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, content = content)
            else Block("扫码登录", content = content)
        }
        if (webLogin && (!onboarding || qr.isBlank())) item { Block("网页授权") {
            TextButton({ runCatching { uri.openUri(oauth) }.onFailure { actions.toast("无法打开浏览器") } }) { Text("打开授权页") }
            Input("Refresh Token 或授权结果网址", returned, true) { returned = it }
            if (!onboarding) Button(::authorize,
                enabled = valid && returned.isNotBlank() && !form.busy && changes.isEmpty()) { Text("完成授权") }
        } }
        if (onboarding && qr.isBlank() && !webLogin) item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Fields(fields.filterNot { it.optBoolean("advanced") }, null, null, changes)
            }
        }
        if (!onboarding || !advanced) item { Feedback(form) }
        if (onboarding) item {
            TextButton({
                login = ""; picture = null
                form.error = ""; advanced = true
            }, enabled = !form.busy) { Text(dialogTitle) }
        }
        if (!onboarding && login.isEmpty()) item { Block("连接配置") {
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
                Button({ save(mount, changes.toMap()) }, enabled = !form.busy && valid && (existing == null || changes.isNotEmpty())) { Text("检测并保存") }
                if (changes.isNotEmpty()) TextButton({ changes.clear(); form.error = "" }, enabled = !form.busy) { Text("放弃修改") }
            }
            if (form.error.isNotBlank() && changes.isNotEmpty()) Muted(form.error)
        } }
    }
    if (onboarding) {
        BackHandler { if (!form.busy) back() }
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp), content = editor)
            }
            val canContinue = valid && login.isEmpty() && (qr.isNotBlank() || !webLogin || returned.isNotBlank())
            SetupNavigation(back, !form.busy, canContinue) {
                when {
                    qr.isNotBlank() -> startLogin()
                    webLogin -> authorize()
                    else -> save(mount, changes.toMap())
                }
            }
        }
    } else Pane(type.text("label"), { if (!form.busy) back() }, content = editor)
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
    LaunchedEffect(Unit) { if (validTitleId.matches(id)) form.run { choose(id) } }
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
                    if (result.optBoolean("auto_submitted")) {
                        actions.toast("已自动加入入库队列")
                        close()
                        return@run
                    }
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
            Input("作品编号（IMDb / TMDB / 本地）", id) { if (!form.busy) { id = it.trim(); title = null; issuesOnly = false } }
            if (selected == null) TextButton({ form.run { choose(id) } }, enabled = validTitleId.matches(id) && !form.busy) { Text("读取作品和季集") }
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
                        else if (target == null) Muted("此季集暂未匹配到外站分集，可改用 AI 导入助手自动补齐。")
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

@Composable
internal fun SourcesSettingsSection(
    page: JSONObject,
    actions: Actions,
    back: (() -> Unit)?,
    onEditor: (Boolean) -> Unit
) {
    val types = remember(page) { page.rows("types") }
    val drives = remember(page) { page.rows("drives") }
    val enabled = drives.filter { it.optBoolean("enabled") }
    val lists = rememberSaveableStateHolder()
    var subpage by rememberSaveable { mutableStateOf("") }
    var kind by remember { mutableStateOf("") }
    var mount by remember { mutableStateOf("") }
    var browseScope by remember { mutableStateOf("/") }
    var scan by remember(page) { mutableStateOf(page.optJSONObject("scan")) }
    var removeRoot by remember { mutableStateOf("") }
    val close = { subpage = ""; kind = ""; mount = ""; browseScope = "/" }
    val type = types.find { it.text("kind") == kind }

    val editing = type != null || subpage.isNotEmpty()
    SideEffect { onEditor(editing) }
    DisposableEffect(Unit) { onDispose { onEditor(false) } }

    fun rescan() {
        actions.run {
            try { scan = actions.api.request(DISCOVERY, JSONObject()) }
            catch (e: Exception) { actions.toast("启动扫描失败。${e.feedback()}"); actions.refresh() }
        }
    }

    if (type != null) {
        Drive(type, drives.find { it.text("mount") == mount }, actions,
            back = { kind = ""; mount = "" }, saved = { _, _ ->
                close()
                actions.refresh()
            })
        return
    }
    if (subpage == "import") {
        DriveImport(actions) { subpage = "add"; actions.refresh() }
        return
    }
    if (subpage == "add") {
        lists.SaveableStateProvider("settings_add_drive") {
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
    if (subpage == "browse") {
        Browser(browseScope, drives, scan?.rows("roots").orEmpty(), actions,
            back = close,
            added = {
                close()
                rescan()
            })
    }

    val current = scan
    val running = current?.text("status").orEmpty() in listOf("running", "recognizing")
    var pollError by remember { mutableStateOf("") }
    ActivePageEffect(current, actions.busy) {
        if (current == null || actions.busy || !running) return@ActivePageEffect
        pollError = ""
        try {
            delay(2200L)
            scan = actions.api.request(DISCOVERY)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { pollError = e.feedback() }
    }
    val roots = remember(current, page) {
        if (current?.text("status") == "idle") page.strings("roots").map { json("path" to it) }
        else current?.rows("roots").orEmpty()
    }
    val ignored = remember(current) { current?.rows("ignored").orEmpty() }
    val folders = remember(roots, drives) {
        roots.groupBy { owner(it.text("path"), drives)?.text("source_path") ?: "/" }
    }

    val automatic = remember(current) { current?.strings("auto_import_roots").orEmpty().toSet() }
    val skipped = remember(ignored, drives) {
        ignored.groupBy { owner(it.text("path"), drives)?.text("source_path") ?: "/" }
    }
    fun mode(path: String, enabled: Boolean) = actions.run {
        actions.api.request("$DISCOVERY/roots", json("action" to "mode", "path" to path, "auto_import" to enabled))
        scan = actions.api.request(DISCOVERY, JSONObject())
    }
    fun restore(entry: JSONObject) = actions.run {
        actions.api.request("$DISCOVERY/ignore", json("path" to entry.text("path"), "name" to entry.text("name"), "ignored" to false))
        scan = actions.api.request(DISCOVERY, JSONObject())
    }

    // 层级：网盘是一张卡片，影视目录用连线挂在下面，已忽略的目录再挂在所属目录下。
    Pane("片源与网盘", back) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val pending = current?.rows("records")?.size ?: 0
                Muted(if (drives.isEmpty()) "还没有连接网盘"
                    else listOf("${enabled.size} 个网盘", "${roots.size} 个影视目录", if (pending > 0) "$pending 项待确认" else "")
                        .filter(String::isNotBlank).joinToString(" · "))
                if (current != null) ScanStatus(current, running, pollError, compact = true)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ subpage = "add" }) { Text("添加网盘") }
                    if (enabled.isNotEmpty()) {
                        if (running) OutlinedButton({
                            actions.post(DISCOVERY, json("action" to "cancel")) { scan = it }
                        }) { Text("停止更新") }
                        else OutlinedButton({ rescan() }, enabled = roots.isNotEmpty()) { Text("更新网盘") }
                    }
                    Spacer(Modifier.weight(1f))
                    MenuButton(actions = listOf(
                        MenuAction("AI 导入助手", "sparkles") { actions.open("/tasks") },
                        MenuAction("手动关联文件", "link") { actions.open(SOURCES) },
                        MenuAction("从 AList 导入网盘", "download") { subpage = "import" }
                    ))
                }
            }
        }
        items(drives, key = { it.text("mount") }) { drive ->
            val scopePath = drive.text("source_path")
            val own = folders[scopePath].orEmpty()
            val edit = { mount = drive.text("mount"); kind = drive.text("kind") }
            val add = { browseScope = scopePath; subpage = "browse" }
            DriveCard(
                drive = drive,
                roots = own,
                actions = actions,
                deleted = { actions.refresh() },
                edit = edit,
                add = add,
                remove = { removeRoot = it },
                jump = { actions.open(SOURCES) },
                tree = {
                    SourceTree(scopePath, own, skipped[scopePath].orEmpty(), automatic, actions.busy,
                        canAdd = drive.optBoolean("enabled") && !drive.optBoolean("delegated"),
                        mode = ::mode, remove = { removeRoot = it }, restore = ::restore, add = add)
                }
            )
        }
        val strayRoots = folders["/"].orEmpty()
        val strayIgnored = skipped["/"].orEmpty()
        if (strayRoots.isNotEmpty() || strayIgnored.isNotEmpty()) item {
            Block("其他目录", "folder") {
                Muted("没有找到所属的网盘，可能已删除或改名")
                SourceTree("/", strayRoots, strayIgnored, automatic, actions.busy, canAdd = false,
                    mode = ::mode, remove = { removeRoot = it }, restore = ::restore, add = null)
            }
        }
    }

    if (removeRoot.isNotEmpty()) Confirm("移除扫描目录？", "$removeRoot\n已入库的作品不会删除。", { removeRoot = "" }) {
        val target = removeRoot
        removeRoot = ""
        actions.run {
            actions.api.request("$DISCOVERY/roots", json("action" to "remove", "path" to target))
            scan = actions.api.request(DISCOVERY)
            actions.refresh()
        }
    }
}
