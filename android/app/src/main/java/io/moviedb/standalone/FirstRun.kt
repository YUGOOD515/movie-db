package io.moviedb.standalone

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val night = Color(0xff101114)
private val covers = listOf(
    R.drawable.welcome_00, R.drawable.welcome_01, R.drawable.welcome_02, R.drawable.welcome_03,
    R.drawable.welcome_04, R.drawable.welcome_05, R.drawable.welcome_06, R.drawable.welcome_07,
    R.drawable.welcome_08, R.drawable.welcome_09, R.drawable.welcome_10, R.drawable.welcome_11,
    R.drawable.welcome_12, R.drawable.welcome_13, R.drawable.welcome_14, R.drawable.welcome_15,
    R.drawable.welcome_16, R.drawable.welcome_17, R.drawable.welcome_18, R.drawable.welcome_19,
    R.drawable.welcome_20, R.drawable.welcome_21, R.drawable.welcome_22, R.drawable.welcome_23,
)

@Composable
private fun PosterWall(wide: Boolean, modifier: Modifier, lifecycle: Lifecycle) {
    BoxWithConstraints(modifier.clipToBounds()) {
        val tile = maxOf(maxWidth / 4.25f, maxHeight / 5.3f)
        val motion = motionEnabled()
        val drift = if (motion) rememberInfiniteTransition(label = "海报墙").animateFloat(
            0f, 1f, infiniteRepeatable(tween(32000, easing = LinearEasing), RepeatMode.Reverse), label = "移动"
        ) else null
        val faces = remember { List(36) { mutableIntStateOf((it / 6 * 5 + it % 6) % covers.size) } }
        val angles = remember { List(36) { mutableFloatStateOf(0f) } }
        // 只翻动可见区域，每列最多一张。手机顶部海报带较矮，取中间两行。
        val rows = if (maxHeight >= tile * 4) 1..4 else 2..3
        LaunchedEffect(motion, lifecycle, rows) {
            if (!motion) return@LaunchedEffect
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var previous = emptySet<Int>()
                while (isActive) {
                    delay(1750)
                    val group = (1..4).shuffled().take((3..4).random()).map { col ->
                        val slots = rows.map { col * 6 + it }
                        slots.filterNot { it in previous }.random()
                    }
                    previous = group.toSet()
                    val visible = (1..4).flatMap { col -> rows.map { faces[col * 6 + it].intValue } }
                    val choices = covers.indices.filterNot { it in visible }.shuffled()
                    group.forEachIndexed { order, slot ->
                        launch {
                            delay(order * 90L)
                            val angle = angles[slot]
                            try {
                                animate(0f, 90f, animationSpec = tween(460, easing = FastOutLinearInEasing)) { value, _ ->
                                    angle.floatValue = value
                                }
                                faces[slot].intValue = choices[order]
                                animate(-90f, 0f, animationSpec = tween(460, easing = LinearOutSlowInEasing)) { value, _ ->
                                    angle.floatValue = value
                                }
                            } finally {
                                angle.floatValue = 0f
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.wrapContentSize(Alignment.Center, unbounded = true)
            .requiredSize(tile * 6, tile * 8).graphicsLayer {
                rotationZ = -11f
                translationY = ((drift?.value ?: .5f) - .5f) * tile.toPx() * .65f
            }, horizontalArrangement = Arrangement.spacedBy(tile * .065f)) {
            repeat(6) { col ->
                Column(Modifier.width(tile * .93f).offset(y = if (col % 2 == 0) -tile * .52f else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(tile * .065f)) {
                    repeat(6) { row ->
                        val slot = col * 6 + row
                        AsyncImage(covers[faces[slot].intValue], null,
                            Modifier.requiredSize(tile * .93f, tile * 1.395f).graphicsLayer {
                                cameraDistance = tile.toPx() * 5f
                                rotationY = angles[slot].floatValue
                            }.clip(RoundedCornerShape(tile * .065f)),
                            contentScale = ContentScale.Crop)
                    }
                }
            }
        }
        val shade = if (wide) Brush.horizontalGradient(0f to night, .22f to night.copy(.78f),
            .55f to night.copy(.08f), 1f to night.copy(.03f))
        else Brush.verticalGradient(0f to night.copy(.08f), .48f to night.copy(.15f), 1f to night)
        Box(Modifier.matchParentSize().background(shade))
    }
}

private enum class Step(val index: Int) {
    Account(0), Pair(0), Redeem(0), Metadata(0), Drives(1), Authorize(1), Import(1), Folders(2)
}

@Composable
internal fun SetupHeading(title: String, subtitle: String) {
    Text(title, fontSize = 34.sp, lineHeight = 43.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.9).sp)
    Spacer(Modifier.height(12.dp))
    if (subtitle.isNotEmpty()) {
        Text(subtitle, color = Color.White.copy(.7f), fontSize = 16.sp, lineHeight = 25.sp)
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
internal fun SetupPrimary(label: String, enabled: Boolean = true, click: () -> Unit) {
    Button(click, Modifier.fillMaxWidth().heightIn(min = 54.dp), enabled = enabled) {
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun SetupNavigation(previous: (() -> Unit)?, enabled: Boolean, nextEnabled: Boolean,
                             label: String = "下一步", next: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 22.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton({ previous?.invoke() }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = enabled && previous != null) {
            Text("上一步", fontSize = 15.sp)
        }
        Button(next, Modifier.weight(1f).heightIn(min = 48.dp), enabled = enabled && nextEnabled) {
            Text(label, fontSize = 15.sp)
        }
    }
}

@Composable
internal fun FirstRun(page: JSONObject, actions: Actions, host: MainActivity) {
    val cloud = page.optJSONObject("cloud")
    val signed = cloud?.optBoolean("signed_in") == true
    val account = cloud?.optJSONObject("account")
    val drives = page.rows("drives").filter { it.optBoolean("enabled") }
    val types = page.rows("types").filter { it.optBoolean("creatable") }
    var step by rememberSaveable { mutableStateOf(if (drives.isEmpty()) Step.Account else Step.Folders) }
    var code by remember(step) { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("") }
    var root by rememberSaveable { mutableStateOf(drives.singleOrNull()?.text("source_path")?.takeUnless { it == "*" } ?: "/") }
    var path by rememberSaveable { mutableStateOf(root) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var token by remember { mutableStateOf("") }
    var proxy by remember { mutableStateOf(page.optJSONObject("values")?.text("TMDB_PROXY").orEmpty()) }
    var accelerate by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var checked by remember(signed) { mutableStateOf(false) }
    var resume by rememberSaveable { mutableStateOf(Step.Drives) }
    fun config() = json("TMDB_TOKEN" to token.trim(), "TMDB_PROXY" to proxy.trim(), "image_proxy" to accelerate)
    fun folders(source: String) {
        root = if (source == "*") "/" else source
        path = root
        step = Step.Folders
    }
    fun login() {
        actions.startCloudLogin(host) { step = Step.Pair }
    }
    val source = page.text("metadata_source")
    val hasCredentials = source.isNotEmpty()
    suspend fun checkMetadata(): String {
        return try {
            val result = actions.api.request("/setup/test/tmdb", config())
            if (!result.optBoolean("image_ok")) actions.toast("影视资料已连接，海报暂时无法加载，稍后可在设置中调整。")
            ""
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            (e as? ServiceError)?.message ?: "暂时无法获取影视资料，请检查网络。"
        }
    }
    // Keep the network probe independent of navigation within the drive picker.
    val scope = rememberCoroutineScope()
    val checking = step.index > 0 && !checked && hasCredentials
    val probe = remember(checking, signed, source) {
        if (checking) scope.async(start = CoroutineStart.LAZY) { checkMetadata() } else null
    }
    DisposableEffect(probe) {
        probe?.start()
        onDispose { probe?.cancel() }
    }
    fun verify(next: Step) {
        resume = next
        problem = ""
        actions.run {
            problem = checkMetadata()
            checked = problem.isEmpty()
            if (checked) step = next
        }
    }
    fun proceed(next: Step) {
        resume = next
        when {
            source == "cloud" && !checked -> {
                // 从手动配置改用云服务时，不提交之前试填的密钥或代理。
                token = ""
                proxy = ""
                accelerate = false
                step = next
            }
            checked || hasCredentials -> step = next
            else -> { manual = false; problem = ""; step = Step.Metadata }
        }
    }
    LaunchedEffect(signed) {
        if (signed && step in listOf(Step.Pair, Step.Metadata)) step = Step.Account
    }
    fun back() {
        if (actions.busy) return
        when (step) {
            Step.Account -> host.moveTaskToBack(true)
            Step.Pair, Step.Redeem -> step = Step.Account
            Step.Metadata -> step = if (resume == Step.Folders) Step.Folders else Step.Account
            Step.Drives -> { resume = Step.Drives; step = Step.Account }
            Step.Authorize, Step.Import -> step = Step.Drives
            Step.Folders -> step = Step.Drives
        }
    }
    BackHandler {
        if (step == Step.Folders && path != root && path != "/" && !actions.busy)
            path = path.substringBeforeLast('/').ifBlank { "/" }
        else back()
    }
    fun build(paths: List<String>) {
        actions.run {
            try {
                if (!checked) {
                    problem = probe?.await().orEmpty()
                    if (problem.isNotEmpty() || !hasCredentials) {
                        resume = Step.Folders
                        step = Step.Metadata
                        return@run
                    }
                }
                actions.api.request("/setup/save", config().put("scan_roots", JSONArray(paths)))
                actions.open(HOME)
            } catch (e: ServiceError) {
                if (!e.message.orEmpty().contains("TMDB")) throw e
                problem = e.message.orEmpty()
                resume = Step.Folders
                checked = false
                step = Step.Metadata
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(night)) {
        val wide = maxWidth >= 760.dp && maxWidth > maxHeight * .92f
        val safe = WindowInsets.safeDrawing.asPaddingValues()
        val height = maxHeight
        val width = maxWidth
        val full = step == Step.Folders || step == Step.Import
        val topArt = if (wide || height < 540.dp || safe.calculateBottomPadding() > 100.dp) 0.dp
            else height * (if (full) .15f else .32f)
        val panel = if (wide) width * (if (full) .56f else .44f) else width
        PosterWall(wide, if (wide) Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(width - panel * .78f)
            else Modifier.fillMaxWidth().height(topArt + 38.dp), lifecycle = host.lifecycle)
        Column(Modifier.width(panel).fillMaxHeight().padding(top = maxOf(topArt, safe.calculateTopPadding()),
            bottom = safe.calculateBottomPadding()).padding(horizontal = if (wide) width * .047f else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.widthIn(max = if (full) 640.dp else 432.dp).fillMaxWidth().height(68.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.app_name), fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, letterSpacing = (-.8).sp)
                Spacer(Modifier.weight(1f))
                repeat(3) { i ->
                    Box(Modifier.padding(start = 5.dp).size(24.dp, 3.dp)
                        .background(Color.White.copy(if (i <= step.index) .94f else .22f), RoundedCornerShape(2.dp)))
                }
            }
            Box(Modifier.widthIn(max = if (full) 640.dp else 432.dp).fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center) {
                when (step) {
                    Step.Authorize -> Drive(types.first { it.text("kind") == kind }, null, actions, ::back, onboarding = true) { connected, name ->
                        if (connected) folders(if (name == "*") "/" else "/$name") else step = Step.Drives
                        actions.refresh()
                    }
                    Step.Import -> DriveImport(actions, onboarding = true) { step = Step.Drives; actions.refresh() }
                    Step.Folders -> FolderPicker(actions, path, root, selected, { path = it }, { selected = it }, ::build)
                    else -> key(step, signed) {
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 20.dp)) {
                            when (step) {
                                Step.Account -> if (signed) {
                                    val plus = account?.optBoolean("active_plus") == true
                                    SetupHeading("登录成功", listOfNotNull(account?.text("display_name")?.ifBlank { null },
                                        if (plus) "MovieDB Plus" else "MovieDB 免费版").joinToString("  ·  "))
                                    TextButton({ step = Step.Redeem }, Modifier.fillMaxWidth()) { Text("兑换订阅码") }
                                } else {
                                    if (tabletLogin() && cloud?.optBoolean("enabled", true) != false) {
                                        val compact = height - topArt - safe.calculateBottomPadding() - 68.dp < 620.dp
                                        SetupHeading("微信扫码登录", if (compact) "" else "用手机微信扫一扫，确认后自动登录。")
                                        WechatLoginCard(actions, compact) { step = Step.Pair }
                                        Spacer(Modifier.height(12.dp))
                                    } else {
                                        SetupHeading("登录 MovieDB", "自动获取海报与影视资料，使用智能识别整理你的电影和剧集。")
                                        SetupPrimary("微信 / 手机号登录", !actions.busy, ::login)
                                        Spacer(Modifier.height(6.dp))
                                        TextButton({ step = Step.Pair }, Modifier.fillMaxWidth(), enabled = !actions.busy) { Text("使用配对码登录", fontSize = 15.sp) }
                                        Spacer(Modifier.height(30.dp))
                                    }
                                    TextButton({ proceed(resume) }, enabled = !actions.busy, contentPadding = PaddingValues(0.dp)) {
                                        Text("暂不登录", color = Color.White.copy(.65f))
                                        Spacer(Modifier.width(6.dp))
                                        Glyph("next", Color.White.copy(.65f), Modifier.size(15.dp))
                                    }
                                }
                                Step.Pair, Step.Redeem -> {
                                    val pair = step == Step.Pair
                                    SetupHeading(if (pair) "使用配对码登录" else "兑换订阅码",
                                        if (pair) "在已登录的账号中心获取 8 位配对码，输入后即可绑定这台设备。" else "输入内测码或订阅码，激活当前账号的权益。")
                                    Input(if (pair) "8 位配对码" else "订阅码", code) { code = it }
                                }
                                Step.Metadata -> {
                                    SetupHeading("获取影视资料", problem.ifBlank { "登录后自动获取海报和简介，也可以使用自己的 TMDB 密钥。" })
                                    if (!signed) SetupPrimary("登录 MovieDB 自动配置", !actions.busy, ::login)
                                    if (!manual) Link("手动配置影视资料") { manual = true }
                                    else {
                                        Input("TMDB 密钥", token, true) { token = it; checked = false }
                                        Input("代理地址（可选）", proxy) { proxy = it; checked = false }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text("公共图片加速（wsrv.nl）", Modifier.weight(1f))
                                            Switch(accelerate, { accelerate = it; checked = false })
                                        }
                                    }
                                }
                                Step.Drives -> {
                                    SetupHeading("连接网盘", "选择存放电影和剧集的网盘。")
                                    drives.forEach { drive ->
                                        Link(drive.text("display_name"), "已连接，选择影视目录", { DriveLogo(drive) }) {
                                            folders(drive.text("source_path"))
                                        }
                                    }
                                    var expanded by rememberSaveable { mutableStateOf(false) }
                                    val popular = listOf("quark_tv", "aliyun", "baidu", "pan115", "uc_tv", "pan123_web")
                                    val sorted = types.sortedBy { popular.indexOf(it.text("kind")).let { i -> if (i < 0) Int.MAX_VALUE else i } }
                                    fun choose(type: JSONObject) { kind = type.text("kind") }
                                    sorted.take(4).chunked(2).forEach { pair ->
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            pair.forEach { drive ->
                                                val active = kind == drive.text("kind")
                                                val shape = RoundedCornerShape(16.dp)
                                                Row(Modifier.weight(1f).clip(shape)
                                                    .background(Color.White.copy(if (active) .18f else .09f))
                                                    .then(if (active) Modifier.border(1.5.dp, Color.White, shape) else Modifier)
                                                    .clickable { choose(drive) }.padding(14.dp).heightIn(min = 40.dp),
                                                    verticalAlignment = Alignment.CenterVertically) {
                                                    DriveLogo(drive)
                                                    Spacer(Modifier.width(9.dp))
                                                    Text(drive.text("label").substringBefore("（").removeSuffix(" Open"), fontSize = 15.sp)
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(10.dp))
                                    }
                                    if (sorted.size > 4) Link(if (expanded) "收起其他网盘" else "其他网盘", if (expanded) "" else sorted.drop(4).find { it.text("kind") == kind }?.text("label").orEmpty()) { expanded = !expanded }
                                    if (expanded) sorted.drop(4).forEach { drive ->
                                        Link(drive.text("label"), if (kind == drive.text("kind")) "已选择" else "", { DriveLogo(drive) }) { choose(drive) }
                                    }
                                    Link("从 AList / OpenList 导入") { step = Step.Import }
                                }
                                else -> Unit
                            }
                            if (actions.busy) Muted("正在处理，请稍候…")
                        }
                    }
                }
            }
            Box(Modifier.widthIn(max = if (full) 640.dp else 432.dp)) {
                val available = !actions.busy
                when (step) {
                    Step.Account -> if (signed) SetupNavigation(null, available, true) { proceed(resume) }
                    Step.Pair, Step.Redeem -> {
                        val pair = step == Step.Pair
                        val value = code.trim()
                        val valid = if (pair) value.count { it.isLetterOrDigit() } == 8 else value.length >= 6
                        SetupNavigation(::back, available, valid) {
                            actions.post(if (pair) "/cloud/pair" else "/cloud/redeem", json("code" to value)) {
                                step = Step.Account
                                actions.refresh()
                            }
                        }
                    }
                    Step.Metadata -> SetupNavigation(::back, available, manual || problem.isNotBlank()) { verify(resume) }
                    Step.Drives -> SetupNavigation(::back, available, types.any { it.text("kind") == kind }) { step = Step.Authorize }
                    Step.Folders -> SetupNavigation(::back, available, selected.isNotEmpty(),
                        if (actions.busy) "正在建立…" else "开始建立媒体库") { build(selected) }
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun FolderPicker(actions: Actions, path: String, root: String, selected: List<String>, open: (String) -> Unit,
                         select: (List<String>) -> Unit, build: (List<String>) -> Unit) {
    var retry by remember { mutableIntStateOf(0) }
    var data by remember(path, retry) { mutableStateOf<JSONObject?>(null) }
    var error by remember(path, retry) { mutableStateOf("") }
    LaunchedEffect(path, retry) {
        try { data = actions.api.request("/manager/discovery/browse?path=" + Uri.encode(path)) }
        catch (e: Exception) {
            if (e is CancellationException) throw e
            error = (e as? ServiceError)?.message ?: "无法读取网盘，请重试。"
        }
    }
    fun toggle(folder: String) {
        if (actions.busy) return
        select(if (folder in selected) selected - folder else selected.filterNot { it.startsWith("$folder/") } + folder)
    }
    Column(Modifier.fillMaxSize()) {
        Text("选择影视目录", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Muted("勾选要扫描的文件夹，点击名称进入下一级。匹配明确的作品会自动入库。")
        key(path) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                item {
                    if (path != root && path != "/") Link("上级目录", path) {
                        open(path.substringBeforeLast('/').ifBlank { "/" })
                    } else Text(path, Modifier.padding(vertical = 12.dp), color = Color.White.copy(.65f))
                }
                when {
                    error.isNotBlank() -> item { Link("重新读取", error) { retry++ } }
                    data == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    else -> {
                        if (path != "/") item { FolderChoice("选择当前目录", path, selected, ::toggle, null) }
                        val folders = data!!.rows("folders")
                        items(folders) { folder ->
                            val child = folder.text("path")
                            FolderChoice(folder.text("name"), child, selected, ::toggle) { open(child) }
                        }
                        if (folders.isEmpty()) item { Muted("没有子目录") }
                    }
                }
            }
        }
        if (selected.isNotEmpty()) Text("已选 " + selected.size + " 个目录  ·  " +
            selected.joinToString("、") { it.substringAfterLast('/') }, Modifier.padding(vertical = 10.dp), maxLines = 2)
        TextButton({ build(emptyList()) }, Modifier.fillMaxWidth(), enabled = !actions.busy) { Text("稍后选择") }
    }
}

@Composable
private fun FolderChoice(name: String, path: String, selected: List<String>, toggle: (String) -> Unit, enter: (() -> Unit)?) {
    val included = selected.any { path.startsWith("$it/") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(included || path in selected, { toggle(path) }, enabled = !included)
        Row(Modifier.weight(1f).clickable(enabled = enter != null || !included) { if (enter == null) toggle(path) else enter() }
            .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph("folder", Color.White.copy(.72f))
            Text(name, Modifier.weight(1f).padding(horizontal = 12.dp))
            if (enter != null) Glyph("next", Color.White.copy(.65f), Modifier.size(17.dp))
        }
    }
}
