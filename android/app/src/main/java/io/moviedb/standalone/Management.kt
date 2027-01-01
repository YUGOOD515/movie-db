package io.moviedb.standalone

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import org.json.JSONArray
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONObject

internal fun json(vararg values: Pair<String, Any>) = JSONObject(mapOf(*values))

internal class Actions(val api: LocalService, private val scope: CoroutineScope,
                       val open: (String) -> Unit, val back: () -> Unit, val toast: (String) -> Unit, val refresh: () -> Unit) {
    var busy by mutableStateOf(false)
    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { toast(if (e is ServiceError) e.message.orEmpty() else "操作失败，请检查配置和网络") }
            finally { busy = false }
        }
    }
    fun post(path: String, payload: JSONObject = JSONObject(), done: (JSONObject) -> Unit = {
        toast(it.text("message").ifBlank { "操作已完成" }); refresh()
    }) = run { done(api.request(path, payload)) }
}

@Composable
internal fun Management(path: String, service: LocalService, host: MainActivity,
                        open: (String) -> Unit, back: () -> Unit, toast: (String) -> Unit,
                        split: Boolean, onSourceEditor: (Boolean) -> Unit,
                        themeMode: String, onThemeChange: (String) -> Unit,
                        changed: () -> Unit, externalRevision: Int = 0,
                        initialSection: String = "", onSectionConsumed: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var failure by remember { mutableStateOf(false) }
    val actions = remember { Actions(service, scope, open, back, toast) { revision++; changed() } }
    ActivePageEffect(revision, externalRevision) {
        failure = false
        try {
            do {
                val result = if (path == "/tasks") service.request("/manager/tasks") else
                    withContext(Dispatchers.IO) { JSONObject(nativeCall("management", path).toString()) }
                if (path == "/settings") {
                    result.put("state", service.request("/settings/state"))
                    result.optJSONObject("sources")?.let { sourcesData ->
                        runCatching { service.request("/manager/discovery") }.getOrNull()?.let {
                            sourcesData.put("scan", it)
                        }
                    }
                }
                if (path == SOURCES) result.put("scan", service.request("/manager/discovery"))
                // 重访时先展示原内容，数据未变则保留列表、海报和表单。
                val previous = data
                if (previous == null || withContext(Dispatchers.Default) { result.toString() != previous.toString() }) {
                    data = result
                }
                if (path != "/tasks" || !result.optBoolean("active")) break
                delay(2500)
            } while (isActive)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            android.util.Log.e("MovieDB", "管理页面加载失败 " + e.javaClass.simpleName)
            failure = true
        }
    }
    Box(Modifier.fillMaxSize()) {
        val page = data
        when {
            failure -> Button({ revision++ }, Modifier.align(Alignment.Center)) { Text("加载失败，重试") }
            page == null -> if (LocalPageActive.current) CircularProgressIndicator(Modifier.align(Alignment.Center))
            path == "/media" -> ArtworkEditor(page, actions, host)
            path == "/settings" -> Preferences(page, actions, themeMode, onThemeChange, split, onSourceEditor, initialSection, onSectionConsumed)
            path == "/tasks" -> TaskList(page, actions)
            path == SETUP -> FirstRun(page, actions, host)
            else -> Sources(page, actions, split, onSourceEditor, back = back)
        }
        if (actions.busy && LocalPageActive.current) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun Pane(title: String, back: (() -> Unit)? = null, menu: List<MenuAction> = emptyList(),
                  state: LazyListState? = null, search: (@Composable (Modifier) -> Unit)? = null,
                  toolbar: (@Composable ColumnScope.() -> Unit)? = null,
                  content: LazyListScope.() -> Unit) {
    if (back != null) BackHandler(enabled = LocalPageActive.current) { back() }
    val edge = LocalPageEdge.current
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeader(title, back, menu, modifier = Modifier.widthIn(max = MovieLayout.panelWidth), search = search)
        if (toolbar != null) Column(Modifier.widthIn(max = MovieLayout.panelWidth).fillMaxWidth()
            .padding(horizontal = edge), content = toolbar)
        key(title) {
            LazyColumn(Modifier.widthIn(max = MovieLayout.panelWidth).fillMaxWidth(), state = state ?: rememberLazyListState(),
                contentPadding = PaddingValues(edge, MovieLayout.controlGap, edge, LocalListBottom.current + 28.dp),
                verticalArrangement = Arrangement.spacedBy(MovieLayout.gap), content = content)
        }
    }
}

@Composable
internal fun Block(title: String, icon: String = "", content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge)
        .background(MaterialTheme.colorScheme.surfaceContainer).padding(MovieLayout.panelInset),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (title.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (icon.isNotBlank()) Glyph(icon, MaterialTheme.colorScheme.onSurface)
            Text(title, style = MaterialTheme.typography.titleMedium)
        }
        content()
    }
}

@Composable
internal fun Link(label: String, note: String = "", leading: (@Composable () -> Unit)? = null, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = action).heightIn(min = 50.dp)
        .padding(vertical = if (leading == null) 5.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(MovieLayout.gap))
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = listTitleStyle)
            if (note.isNotBlank()) Muted(note)
        }
        Glyph("next", MaterialTheme.colorScheme.onSurface.copy(.52f), Modifier.size(17.dp))
    }
}

@Composable
internal fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun Input(label: String, value: String, secret: Boolean = false, update: (String) -> Unit) {
    OutlinedTextField(value, update, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(label) }, shape = MaterialTheme.shapes.extraSmall,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}

@Composable
internal fun Fields(fields: List<JSONObject>, base: JSONObject?, saved: JSONObject?, changes: MutableMap<String,String>) {
    fields.forEach { item ->
        val name = item.text("name")
        val label = item.text("label")
        val value = changes[name] ?: base?.text(name) ?: item.text("default")
        val choices = item.optJSONArray("options")
        when {
            item.text("kind") == "bool" -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f))
                Switch(value in listOf("true","1","on"), { changes[name] = it.toString() })
            }
            choices != null && choices.length() > 0 -> Box {
                var expanded by remember { mutableStateOf(false) }
                val entries = List(choices.length()) { i ->
                    val pair = choices.optJSONArray(i)
                    if (pair == null) choices.getString(i) to choices.getString(i)
                    else pair.optString(0) to pair.optString(1)
                }
                Link(label, entries.toMap()[value] ?: value) { expanded = true }
                DropdownMenu(expanded, { expanded = false }) {
                    entries.forEach { (key, text) ->
                        DropdownMenuItem({ Text(text) }, onClick = { changes[name] = key; expanded = false })
                    }
                }
            }
            else -> Input(label + if (saved?.optBoolean(name) == true) "（已保存，留空不改）" else "",
                value, item.text("kind") == "secret") { changes[name] = it }
        }
        if (item.text("hint").isNotBlank() && saved?.optBoolean(name) != true && name != "TMDB_TOKEN") {
            Muted(item.text("hint"))
        }
    }
}

@Composable
internal fun Confirm(title: String, message: String, cancel: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton(confirm) { Text("确认", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(cancel) { Text("取消") } })
}

@Composable
internal fun ManagementColumns(
    split: Boolean, showList: Boolean, page: Any, sidebar: @Composable () -> Unit, detail: @Composable () -> Unit
) {
    if (!split) {
        Box(Modifier.fillMaxSize().paneEntrance(showList to page, false)) {
            if (showList) sidebar() else detail()
        }
        return
    }
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.width(MovieLayout.sidebar)) { sidebar() }
        VerticalDivider(thickness = Dp.Hairline, color = MaterialTheme.colorScheme.onSurface.copy(.08f))
        Box(Modifier.weight(1f).paneEntrance(page, true)) {
            CompositionLocalProvider(LocalIslandSlot provides IslandSlot.None, content = detail)
        }
    }
}

@Composable
internal fun ManagementItem(
    icon: String, title: String, selected: Boolean, note: String = "", warning: Boolean = false,
    select: () -> Unit, trailing: @Composable () -> Unit = {}
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val tint = if (warning) MaterialTheme.colorScheme.error else ink
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
        .background(if (selected) ink.copy(.12f) else Color.Transparent)
        .selectable(selected, onClick = select).heightIn(min = MovieLayout.touch)
        .padding(horizontal = MovieLayout.gap),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)) {
        Glyph(icon, tint)
        Column(Modifier.weight(1f).padding(vertical = MovieLayout.controlGap)) {
            Text(title, color = tint, style = listTitleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (note.isNotBlank()) Muted(note)
        }
        trailing()
    }
}

@Composable
private fun Preferences(page: JSONObject, actions: Actions, themeMode: String, onThemeChange: (String) -> Unit,
                        wide: Boolean, onSourceEditor: (Boolean) -> Unit,
                        initialSection: String = "", onSectionConsumed: () -> Unit = {}) {
    val state = page.getJSONObject("state")
    var section by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(initialSection) {
        if (initialSection.isNotBlank()) {
            section = initialSection
            onSectionConsumed()
        }
    }
    val appearance = remember {
        json("id" to "appearance", "title" to "外观", "description" to "深浅色主题", "icon" to "theme")
    }
    val sections = remember(page) { listOf(appearance) + page.rows("sections") }
    val active = section.ifEmpty { if (wide) sections.first().text("id") else "" }
    val selected = sections.find { it.text("id") == active }
    ManagementColumns(wide, selected == null, active, sidebar = {
        Pane("设置") {
            items(sections) { group ->
                val id = group.text("id")
                ManagementItem(group.text("icon"), group.text("title"), id == active,
                    note = if (wide) "" else group.text("description"),
                    warning = id == "reset", select = { section = id }) {
                    if (!wide) Glyph("next", MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(16.dp))
                }
            }
        }
    }) {
        if (selected != null) key(active) {
            if (active == "appearance") {
                AppearanceSection(themeMode, onThemeChange, if (wide) null else ({ section = "" }))
            } else if (active == "sources") {
                SourcesSettingsSection(
                    page.optJSONObject("sources") ?: JSONObject(),
                    actions,
                    if (wide) null else ({ section = "" }),
                    onSourceEditor
                )
            } else if (LocalPageActive.current) {
                SettingsSection(state, selected, actions, if (wide) null else ({ section = "" }))
            }
        }
    }
}

@Composable
private fun AppearanceSection(themeMode: String, onThemeChange: (String) -> Unit, back: (() -> Unit)?) {
    val ink = MaterialTheme.colorScheme.onSurface
    val options = listOf(
        "system" to "跟随系统",
        "light" to "浅色",
        "dark" to "深色"
    )
    Pane("外观", back) {
        item {
            Block("主题模式", "theme") {
                Muted("默认跟随设备系统外观自动切换。")
                Row(
                    Modifier
                        .widthIn(max = 360.dp)
                        .fillMaxWidth()
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(ink.copy(.07f))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    options.forEach { (key, label) ->
                        val active = themeMode == key
                        Box(
                            Modifier
                                .weight(1f)
                                .heightIn(min = 42.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .background(if (active) ink else androidx.compose.ui.graphics.Color.Transparent)
                                .clickable { onThemeChange(key) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                label,
                                color = if (active) MaterialTheme.colorScheme.background else ink,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSection(state: JSONObject, selected: JSONObject, actions: Actions, back: (() -> Unit)?) {
    val section = selected.text("id")
    val changes = remember(state, section) { mutableStateMapOf<String,String>() }
    val cleared = remember(state, section) { mutableStateListOf<String>() }
    val values = state.getJSONObject("values")
    val saved = state.getJSONObject("saved")
    var ai by remember(state, section) { mutableStateOf(state.optBoolean("ai_enabled")) }
    fun requiresNewKey() = section == "ai" && ai && saved.optBoolean("LLM_API_KEY") &&
        changes["LLM_BASE_URL"]?.trim()?.trimEnd('/')?.let { it != values.text("LLM_BASE_URL").trimEnd('/') } == true &&
        changes["LLM_API_KEY"].isNullOrBlank()
    fun payload(fields: List<JSONObject>) = JSONObject().apply {
        for (item in fields) {
            val name = item.text("name")
            put(name, changes[name] ?: values.text(name))
        }
    }
    Pane(selected.text("title"), back) {
        if (section == "reset") item {
            val info = state.getJSONObject("data")
            var confirm by remember { mutableStateOf("") }
            val parts = remember { mutableStateListOf<String>() }
            Block("永久清除 ${stringResource(R.string.app_name)} 的本机数据", "trash-2") {
                Muted("操作不可撤销，不会删除网盘原文件。" + if (info.optBoolean("cloud")) "清除媒体库后云端快照也可能被清空。" else "")
                info.rows("parts").forEach { part ->
                    val id = part.text("id")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(id in parts, { if (it) parts.add(id) else parts.remove(id) })
                        Column { Text(part.text("label"), style = listTitleStyle); Muted(part.text("hint")) }
                    }
                }
                Input("输入“" + info.text("confirm") + "”确认", confirm) { confirm = it }
                Button({ actions.post("/settings/clear", json("confirm" to confirm, "parts" to JSONArray(parts))) {
                    actions.refresh(); actions.open(HOME)
                } }, enabled = confirm == info.text("confirm") && parts.isNotEmpty()) { Text("永久清除所选数据") }
            }
        } else {
            if (section == "cloud") item {
                CloudAccountBlock(state.optJSONObject("cloud"), actions)
            }
            items(selected.rows("groups").filter { it.text("id") != "app" }) { group ->
                val id = group.text("id")
                Block(group.text("title"), group.text("icon")) {
                    val status = state.optJSONObject("status")?.optJSONObject(id)
                    Muted(listOf(status?.text("text").orEmpty(), group.text("description"))
                        .filter(String::isNotBlank).joinToString(" · "))
                    val fields = group.rows("settings").filter { id != "player" && it.text("name") != "FFPROBE_PATH" }
                    if (id == "llm") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("启用 AI 识别", Modifier.weight(1f)); Switch(ai, { ai = it })
                        }
                        if (!ai) {
                            if (state.optBoolean("ai_enabled")) Muted("保存后将清除 AI 接口地址、模型和密钥。")
                            return@Block
                        }
                        var presets by remember { mutableStateOf(false) }
                        Box {
                            Link("选择平台") { presets = true }
                            DropdownMenu(presets, { presets = false }) {
                                state.rows("presets").forEach { preset ->
                                    DropdownMenuItem({ Text(preset.text("name")) }, onClick = {
                                        changes["LLM_BASE_URL"] = preset.text("base_url")
                                        changes["LLM_MODEL"] = preset.text("model")
                                        changes.remove("LLM_API_KEY")
                                        presets = false
                                    })
                                }
                            }
                        }
                    }
                    var advanced by rememberSaveable { mutableStateOf(false) }
                    val visible = fields.filter { !it.optBoolean("advanced") || advanced }
                    Fields(visible.filterNot { it.text("name") in cleared }, values, saved, changes)
                    for (field in visible.filter { saved.optBoolean(it.text("name")) }) {
                        val name = field.text("name")
                        TextButton({ if (name in cleared) cleared.remove(name) else { changes.remove(name); cleared.add(name) } }) {
                            Text(if (name in cleared) "撤销清除密钥" else "清除已保存的密钥")
                        }
                    }
                    if (fields.any { it.optBoolean("advanced") }) TextButton({ advanced = !advanced }) {
                        Text(if (advanced) "收起高级设置" else "高级设置")
                    }
                    if (id == "imdb") TextButton({ actions.post("/settings/imdb-episodes") { actions.open("/tasks") } }) { Text("更新 IMDb 数据") }
                    if (id == "privacy") {
                        var diagPreview by remember { mutableStateOf<JSONObject?>(null) }
                        var diagNote by remember { mutableStateOf("") }
                        var diagCode by remember { mutableStateOf("") }
                        TextButton({
                            actions.run {
                                diagCode = ""
                                diagNote = ""
                                diagPreview = actions.api.request("/settings/diagnostics/preview")
                            }
                        }) { Text("预览并上报诊断日志") }
                        diagPreview?.let { preview ->
                            AlertDialog(
                                onDismissRequest = { if (!actions.busy) diagPreview = null },
                                title = { Text("上报诊断日志") },
                                text = {
                                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Muted("已自动剥离密钥、Cookie、令牌与路径（脱敏 ${preview.optInt("redactions")} 处）。上传后返回 6 位诊断码。")
                                        Input("问题描述（可选）", diagNote) { diagNote = it }
                                        if (diagCode.isNotBlank()) Text("上传成功，诊断码：$diagCode", fontWeight = FontWeight.SemiBold)
                                        Text(
                                            preview.text("log_text").ifBlank { "（当前无日志文件，可仅提交问题描述）" }.take(2000),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                },
                                confirmButton = {
                                    TextButton({
                                        actions.post("/settings/diagnostics/upload", json("note" to diagNote, "include_log" to true)) {
                                            diagCode = it.text("code")
                                            actions.toast("诊断码：$diagCode")
                                        }
                                    }, enabled = !actions.busy) { Text("确认上传") }
                                },
                                dismissButton = { TextButton({ diagPreview = null }) { Text("关闭") } },
                            )
                        }
                    }
                    if (id == "llm") {
                        if (requiresNewKey()) Muted("接口地址已变更，请填写对应平台的 API Key。")
                        var models by remember { mutableStateOf(emptyList<String>()) }
                        Box {
                            TextButton({ actions.post("/settings/test/llm-models", payload(fields)) {
                                models = it.strings("models")
                                if (models.isEmpty()) actions.toast("未获取到模型，请手动填写")
                            } }, enabled = !requiresNewKey() && "LLM_API_KEY" !in cleared) { Text("获取可用模型") }
                            DropdownMenu(models.isNotEmpty(), { models = emptyList() }) {
                                models.forEach { model -> DropdownMenuItem({ Text(model) }, onClick = {
                                    changes["LLM_MODEL"] = model; models = emptyList()
                                }) }
                            }
                        }
                    }
                    if (group.text("test").isNotEmpty()) TextButton({
                        actions.post("/settings/test/" + group.text("test"), payload(fields)) {
                            actions.toast((listOf(it.text("message")) + it.strings("details") + it.strings("warnings"))
                                .filter(String::isNotBlank).joinToString(" · ").ifBlank { "检测完成" })
                        }
                    }, enabled = !requiresNewKey() && fields.none { it.text("name") in cleared }) { Text("检测连接") }
                }
            }
            item { Button({
                val edits = JSONObject(changes)
                cleared.forEach { edits.put(it, JSONObject.NULL) }
                val body = json("values" to edits)
                if (section == "ai") body.put("ai_enabled", ai)
                actions.post("/settings/save", body) { actions.toast("已保存"); actions.refresh() }
            }, Modifier.fillMaxWidth().height(50.dp), enabled = !actions.busy && !requiresNewKey() &&
                (changes.isNotEmpty() || cleared.isNotEmpty() || ai != state.optBoolean("ai_enabled"))) { Text("保存设置") } }
        }
    }
}

internal fun Actions.startCloudLogin(context: Context, showPair: () -> Unit) {
    post("/cloud/login/start", json("callback" to "moviedb://cloud-auth")) { result ->
        val url = result.text("login_url")
        if (url.isBlank()) return@post showPair()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        runCatching { context.startActivity(intent) }
            .onFailure { toast("无法打开授权页，请使用配对码登录") }
    }
}

@Composable
internal fun CloudAccountBlock(cloud: JSONObject?, actions: Actions) {
    val context = LocalContext.current
    val signedIn = cloud?.optBoolean("signed_in") == true
    val account = cloud?.optJSONObject("account")
    var pairCode by rememberSaveable { mutableStateOf("") }
    var redeemCode by rememberSaveable { mutableStateOf("") }

    val tablet = tabletLogin()
    var scanning by remember(signedIn, tablet) { mutableStateOf(false) }
    if (scanning && LocalPageActive.current) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { scanning = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(Modifier.widthIn(max = 400.dp).fillMaxWidth(.92f), shape = MaterialTheme.shapes.extraLarge) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("微信扫码登录", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        TextButton({ scanning = false }) { Text("取消") }
                    }
                    Spacer(Modifier.height(12.dp))
                    WechatLoginCard(actions, androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 620) {
                        scanning = false
                    }
                }
            }
        }
    }
    Block("账号与订阅", "cloud-check") {
        if (!signedIn || account == null) {
            Muted("登录后可使用 TMDB 加速通道和内置 AI 识别额度。Plus 另享多平台评分。")
            if (tablet) {
                Button({ scanning = true }, Modifier.fillMaxWidth(), enabled = !actions.busy) {
                    Text("微信扫码登录")
                }
            } else {
                TextButton({
                    actions.startCloudLogin(context) {
                        actions.toast("请在账号中心获取 8 位配对码后粘贴到下方")
                    }
                }, enabled = !actions.busy) { Text("前往微信 / 手机号登录") }
            }
            Input("8 位配对码（例如 A7K9-M2PX）", pairCode) { pairCode = it }
            if (tablet) {
                OutlinedButton({
                    actions.post("/cloud/pair", json("code" to pairCode)) {
                        pairCode = ""
                        actions.toast("设备绑定成功")
                        actions.refresh()
                    }
                }, Modifier.fillMaxWidth(), enabled = !actions.busy && pairCode.trim().length >= 6) { Text("用配对码绑定设备") }
            } else {
                Button({
                    actions.post("/cloud/pair", json("code" to pairCode)) {
                        pairCode = ""
                        actions.toast("设备绑定成功")
                        actions.refresh()
                    }
                }, Modifier.fillMaxWidth(), enabled = !actions.busy && pairCode.trim().length >= 6) { Text("用配对码绑定设备") }
            }
        } else {
            val plus = account.optBoolean("active_plus")
            val name = account.text("display_name").ifBlank { account.text("wb_uid").take(8) }
            val quota = account.optJSONObject("quota")
            val remaining = quota?.optInt("remaining") ?: 0
            val used = quota?.optInt("used") ?: 0
            val limit = quota?.optInt("limit") ?: 0
            Text(
                "${if (plus) "MovieDB Plus 订阅" else "免费基础版"} · $name",
                style = listTitleStyle,
                fontWeight = FontWeight.SemiBold,
            )
            Muted("内置 AI 额度：剩余 $remaining 次（本周期已用 $used / $limit 次）")
            Input("兑换内测码 / 订阅码", redeemCode) { redeemCode = it }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    actions.post("/cloud/redeem", json("code" to redeemCode)) {
                        redeemCode = ""
                        actions.toast("兑换成功，权益已生效")
                        actions.refresh()
                    }
                }, enabled = !actions.busy && redeemCode.trim().length >= 6) { Text("兑换") }
                TextButton({
                    actions.run {
                        actions.api.request("/cloud/status?refresh=1")
                        actions.toast("已同步最新订阅与额度")
                        actions.refresh()
                    }
                }, enabled = !actions.busy) { Text("刷新") }
                TextButton({
                    actions.post("/cloud/logout") {
                        actions.toast("已退出登录")
                        actions.refresh()
                    }
                }, enabled = !actions.busy) { Text("退出") }
            }
        }

        val portal = cloud?.text("portal_url")?.let(Uri::parse)
        if (portal != null && portal.scheme in setOf("https", "http") && !portal.host.isNullOrBlank()) {
            Link("账号中心", "管理订阅和已绑定设备") {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, portal)) }
                    .onFailure { actions.toast("无法打开系统浏览器") }
            }
        }
    }
}
