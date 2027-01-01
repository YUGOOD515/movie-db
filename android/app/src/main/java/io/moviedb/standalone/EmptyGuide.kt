package io.moviedb.standalone

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val guideEaseOut = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

private enum class FocusShape { Circle, Pill, Rect }
private enum class TagSide { Top, Bottom, Left, Right }

private data class GuideFocus(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val shape: FocusShape,
    val label: String,
    val tagSide: TagSide,
    val cornerDp: Float = 16f
)

private data class GuideZone(
    val x: Float,
    val y: Float,
    val label: String
)

private data class GuideSlide(
    val asset: String,
    val title: String,
    val body: String,
    val alt: String,
    val focuses: List<GuideFocus> = emptyList(),
    val zones: List<GuideZone> = emptyList()
)

private val tabletSlides = listOf(
    GuideSlide(
        asset = "file:///android_asset/guide/tablet_nav.webp",
        title = "导航与搜索",
        body = "用底部导航切换页面，点右下角搜索整个媒体库。",
        alt = "平板首页界面，标出底部导航胶囊与右下角全局搜索按钮",
        focuses = listOf(
            GuideFocus(0.3238f, 0.9169f, 0.3676f, 0.0462f, FocusShape.Pill, "底部导航", TagSide.Top),
            GuideFocus(0.9406f, 0.9050f, 0.0437f, 0.0700f, FocusShape.Circle, "全局搜索", TagSide.Left),
        ),
    ),
    GuideSlide(
        asset = "file:///android_asset/guide/tablet_island.webp",
        title = "AI 导入助手",
        body = "点左上角灵动岛查看进度，认错的影片也在这里改。",
        alt = "平板展开的灵动岛面板，可更新网盘与纠正误识别作品",
        focuses = listOf(
            GuideFocus(0.0180f, 0.0640f, 0.3000f, 0.7560f, FocusShape.Rect, "灵动岛面板", TagSide.Right, cornerDp = 22f),
        ),
    ),
    GuideSlide(
        asset = "file:///android_asset/guide/tablet_player.webp",
        title = "播放与换图",
        body = "播放时可开启画中画，海报和背景图在「个性化」里更换。",
        alt = "平板播放器控制层，标出右上角画中画按钮",
        focuses = listOf(
            GuideFocus(0.8891f, 0.0175f, 0.0406f, 0.0650f, FocusShape.Circle, "画中画", TagSide.Left),
        ),
    ),
)

private val phoneSlides = listOf(
    GuideSlide(
        asset = "file:///android_asset/guide/phone_nav.webp",
        title = "导航与搜索",
        body = "用底部导航切换页面，片源在「设置」里管理，搜索在右上角。",
        alt = "手机首页界面，标出底部导航胶囊与右上角全局搜索按钮",
        focuses = listOf(
            GuideFocus(0.0580f, 0.8320f, 0.8840f, 0.1220f, FocusShape.Pill, "底部导航", TagSide.Top),
            GuideFocus(0.6979f, 0.0750f, 0.1250f, 0.1000f, FocusShape.Circle, "全局搜索", TagSide.Bottom),
        ),
    ),
    GuideSlide(
        asset = "file:///android_asset/guide/phone_island.webp",
        title = "AI 导入助手",
        body = "点左上角灵动岛查看进度，认错的影片也在这里改。",
        alt = "手机展开的灵动岛面板，可更新网盘与纠正误识别作品",
        focuses = listOf(
            GuideFocus(0.0450f, 0.0780f, 0.9100f, 0.7360f, FocusShape.Rect, "灵动岛面板", TagSide.Bottom, cornerDp = 22f),
        ),
    ),
    GuideSlide(
        asset = "file:///android_asset/guide/phone_gestures.webp",
        title = "播放手势",
        body = "左侧上下滑调亮度，右侧调音量；横滑快进或后退，双击中间暂停。",
        alt = "手机播放器控制层，标出亮度、进度与音量三个手势区域",
        zones = listOf(
            GuideZone(0.17f, 0.50f, "亮度"),
            GuideZone(0.50f, 0.50f, "进度"),
            GuideZone(0.83f, 0.50f, "音量"),
        ),
    ),
)

private data class GuideButton(
    val label: String,
    val primary: Boolean,
    val onClick: () -> Unit
)

private data class GuideStatusState(
    val phase: String,
    val icon: String,
    val warning: Boolean,
    val title: String,
    val desc: String,
    val progress: Float?,
    val buttons: List<GuideButton>
)

@Composable
internal fun EmptyGuide(
    home: JSONObject,
    island: TaskIslandController,
    onEnterLibrary: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenDiscover: () -> Unit,
    onOpenIsland: () -> Unit
) {
    val context = LocalContext.current
    val light = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val ink = MaterialTheme.colorScheme.onSurface
    val emptyKind = home.text("empty_state_kind").ifBlank { "no_drive" }
    val hasLibraryItems = !home.optBoolean("empty_library", true)

    var selected by rememberSaveable { mutableIntStateOf(0) }
    var direction by remember { mutableIntStateOf(1) }
    var maxTitles by rememberSaveable { mutableIntStateOf(0) }

    // 记录已见过的最大入库部数，任务结束 pipeline 消失后也不回退。
    val liveTitles = remember(island.pipeline, island.tasks, hasLibraryItems, home) {
        val fromPipeline = island.pipeline?.optInt("titles", 0) ?: 0
        val fromTasks = island.tasks.sumOf { if (it.text("kind") == "import") it.optInt("core", 0) else 0 }
        val fromHome = if (hasLibraryItems) max(1, home.rows("recent_added").size) else 0
        max(fromPipeline, max(fromTasks, fromHome))
    }
    LaunchedEffect(liveTitles) {
        if (liveTitles > maxTitles) maxTitles = liveTitles
    }

    val status = remember(
        island.synced, island.active, island.pipeline, island.tasks, island.pendingIssues,
        maxTitles, emptyKind
    ) {
        computeGuideStatus(
            synced = island.synced,
            active = island.active,
            pipeline = island.pipeline,
            tasks = island.tasks,
            pendingIssues = island.pendingIssues,
            maxTitles = maxTitles,
            emptyKind = emptyKind,
            onEnterLibrary = onEnterLibrary,
            onOpenSources = onOpenSources,
            onOpenDiscover = onOpenDiscover,
            onOpenIsland = onOpenIsland
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val rootWidth = maxWidth
        val tablet = rootWidth >= MovieLayout.wide
        val phoneLandscape = !tablet && maxHeight < 480.dp
        val slides = if (tablet) tabletSlides else phoneSlides
        val currentIdx = selected.coerceIn(0, slides.lastIndex)

        // 首张立即加载，其余两张空闲时预载进 Coil 内存缓存。
        LaunchedEffect(slides) {
            delay(500)
            slides.drop(1).forEach { slide ->
                coil.Coil.imageLoader(context).enqueue(
                    ImageRequest.Builder(context).data(slide.asset).build()
                )
            }
        }

        val topSafe = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
        val topClearance = topSafe + MovieLayout.actionTop + MovieLayout.touch + 12.dp
        val bottomClearance = LocalListBottom.current + 16.dp
        val edge = if (tablet) 20.dp else 16.dp
        val availableHeight = (maxHeight - topClearance - bottomClearance).coerceAtLeast(240.dp)

        fun switchTo(index: Int) {
            val target = index.coerceIn(0, slides.lastIndex)
            if (target == currentIdx) return
            direction = if (target > currentIdx) 1 else -1
            selected = target
        }

        val scroll = rememberScrollState()
        Box(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(start = edge, end = edge, top = topClearance, bottom = bottomClearance),
            contentAlignment = if (availableHeight >= 460.dp || phoneLandscape) Alignment.Center else Alignment.TopCenter
        ) {
            if (phoneLandscape) {
                // 横屏手机（高度 < 480dp）：左侧截图 55%，右侧状态条和 Tips
                Row(
                    Modifier.fillMaxWidth().widthIn(max = 760.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val stageMaxH = (availableHeight - 8.dp).coerceAtLeast(220.dp)
                    GuideStage(
                        slides = slides,
                        index = currentIdx,
                        direction = direction,
                        aspectRatio = 4f / 5f,
                        light = light,
                        modifier = Modifier
                            .weight(0.55f)
                            .heightIn(max = stageMaxH),
                        onSwipe = { delta -> switchTo(currentIdx + delta) }
                    )
                    Column(
                        Modifier.weight(0.45f),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        GuideStatusBar(status, stackedButtons = true, light = light)
                        PhoneTipsSwitcher(slides, currentIdx, ::switchTo)
                    }
                }
            } else if (tablet) {
                // 平板（≥600dp）：居中最大 760dp，surfaceContainer，24dp 圆角，无边框，内边距 20dp
                val maxStageW = min((rootWidth - edge * 2 - 40.dp).value, 720f)
                val targetStageH = (availableHeight.value - 200f).coerceIn(240f, 450f)
                val stageW = min(maxStageW, targetStageH * 1.6f).dp
                val stageH = (stageW.value / 1.6f).dp

                Column(
                    Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    GuideStatusBar(status, stackedButtons = false, light = light)
                    Spacer(Modifier.height(16.dp))
                    GuideStage(
                        slides = slides,
                        index = currentIdx,
                        direction = direction,
                        aspectRatio = 16f / 10f,
                        light = light,
                        modifier = Modifier.width(stageW).height(stageH),
                        onSwipe = { delta -> switchTo(currentIdx + delta) }
                    )
                    Spacer(Modifier.height(12.dp))
                    TabletTipsRow(slides, currentIdx, ::switchTo)
                }
            } else {
                // 手机竖屏（<600dp）：无底色、无外框、内边距 0，页边距 16dp，截图 4:5 最大 320×400 居中
                val maxStageW = min((rootWidth - edge * 2).value, 320f)
                val targetStageH = (availableHeight.value - 248f).coerceIn(280f, 400f)
                val stageW = min(maxStageW, targetStageH * 0.8f).dp
                val stageH = (stageW.value / 0.8f).dp

                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    GuideStatusBar(status, stackedButtons = true, light = light)
                    Spacer(Modifier.height(12.dp))
                    GuideStage(
                        slides = slides,
                        index = currentIdx,
                        direction = direction,
                        aspectRatio = 4f / 5f,
                        light = light,
                        modifier = Modifier.width(stageW).height(stageH),
                        onSwipe = { delta -> switchTo(currentIdx + delta) }
                    )
                    Spacer(Modifier.height(12.dp))
                    PhoneTipsSwitcher(slides, currentIdx, ::switchTo)
                }
            }
        }
    }
}

private fun computeGuideStatus(
    synced: Boolean,
    active: Boolean,
    pipeline: JSONObject?,
    tasks: List<JSONObject>,
    pendingIssues: Int,
    maxTitles: Int,
    emptyKind: String,
    onEnterLibrary: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenDiscover: () -> Unit,
    onOpenIsland: () -> Unit
): GuideStatusState {
    if (!synced && maxTitles == 0 && !active && pendingIssues == 0) {
        return GuideStatusState(
            phase = "INIT",
            icon = "spinner",
            warning = false,
            title = "正在读取建库状态",
            desc = "稍等片刻即可看到当前进度",
            progress = null,
            buttons = emptyList()
        )
    }

    val isActive = active || tasks.any { it.text("state") in setOf("running", "queued", "waiting") }

    if (maxTitles > 0) {
        val importPending = tasks.any {
            it.text("kind") == "import" && it.text("state") in setOf("running", "queued", "waiting") && it.optInt("core", 0) == 0
        }
        val files = pipeline?.optInt("files", 0) ?: 0
        val fileTotal = pipeline?.optInt("file_total", 0) ?: 0
        val images = pipeline?.optInt("images", 0) ?: 0
        val planned = pipeline?.optInt("planned", 0) ?: 0
        val desc = when {
            importPending || fileTotal > files -> "仍在导入，可以先进去看看"
            isActive && planned > 0 && images < planned -> "正在补充海报与剧照 · $images / $planned"
            isActive -> "仍在导入，可以先进去看看"
            else -> "海报和资料已准备好"
        }
        val buttons = buildList {
            add(GuideButton("进入媒体库", primary = true, onClick = onEnterLibrary))
            if (pendingIssues > 0) {
                add(GuideButton("${pendingIssues} 项待确认", primary = false, onClick = onOpenIsland))
            } else if (isActive) {
                add(GuideButton("查看进度", primary = false, onClick = onOpenIsland))
            }
        }
        return GuideStatusState("C", "circle-check", false, "已有 $maxTitles 部作品入库", desc, null, buttons)
    }

    if (pendingIssues > 0) {
        return GuideStatusState(
            phase = "B",
            icon = "triangle-alert",
            warning = true,
            title = "有 $pendingIssues 项需要你确认",
            desc = "其余影片会继续导入",
            progress = null,
            buttons = listOf(GuideButton("去确认", primary = true, onClick = onOpenIsland))
        )
    }

    if (isActive) {
        val files = pipeline?.optInt("files", 0) ?: 0
        val fileTotal = pipeline?.optInt("file_total", 0) ?: 0
        val recognized = pipeline?.optInt("recognized", 0) ?: 0
        val toRecognize = pipeline?.optInt("to_recognize", 0) ?: 0
        val scanned = pipeline?.optInt("scanned", 0) ?: 0
        val scanTotal = pipeline?.optInt("total", 0) ?: 0
        val scanTask = tasks.find { it.text("kind") == "scan" && it.text("state") in setOf("running", "queued", "waiting") }

        val (desc, ratio) = when {
            fileTotal > 0 -> "正在导入 · $files / $fileTotal 个视频" to (files.toFloat() / fileTotal).coerceIn(0f, 1f)
            toRecognize > 0 -> "正在识别 · $recognized / $toRecognize" to (recognized.toFloat() / toRecognize).coerceIn(0f, 1f)
            scanned > 0 -> "正在扫描 · 已发现 $scanned 项" to (if (scanTotal > 0) (scanned.toFloat() / scanTotal).coerceIn(0f, 1f) else null)
            scanTask != null && scanTask.optInt("done", 0) > 0 -> {
                val d = scanTask.optInt("done", 0)
                val t = scanTask.optInt("total", 0)
                "正在扫描 · 已发现 $d 项" to (if (t > 0) (d.toFloat() / t).coerceIn(0f, 1f) else null)
            }
            else -> "正在扫描网盘目录…" to null
        }
        return GuideStatusState(
            phase = "A",
            icon = "spinner",
            warning = false,
            title = "正在建立媒体库",
            desc = desc,
            progress = ratio,
            buttons = listOf(GuideButton("查看进度", primary = false, onClick = onOpenIsland))
        )
    }

    val (phase, icon, title, desc) = when (emptyKind) {
        "no_root" -> listOf("D2", "folder", "还没选择影视目录", "选好后会自动开始扫描")
        "empty_scan" -> listOf("D3", "folder-search", "没有找到可导入的影片", "检查所选目录，或换一个目录再试")
        else -> listOf("D1", "hard-drive", "连接网盘，开始建库", "选好影视目录后会自动识别并导入")
    }
    return GuideStatusState(
        phase = phase,
        icon = icon,
        warning = false,
        title = title,
        desc = desc,
        progress = null,
        buttons = listOf(
            GuideButton("前往片源与网盘", primary = true, onClick = onOpenSources),
            GuideButton("先去发现页逛逛", primary = false, onClick = onOpenDiscover)
        )
    )
}

@Composable
private fun GuideStatusBar(status: GuideStatusState, stackedButtons: Boolean, light: Boolean) {
    val ink = MaterialTheme.colorScheme.onSurface
    val bg = MaterialTheme.colorScheme.background
    val iconTint = if (status.warning) toneColor("warning", light, ink) else ink

    Column(
        Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        if (stackedButtons) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StatusIcon(status.icon, iconTint)
                Column(Modifier.weight(1f)) {
                    Text(
                        status.title,
                        color = ink,
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyMedium.tabular,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        status.desc,
                        color = ink.copy(.72f),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        style = MaterialTheme.typography.bodySmall.tabular,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (status.buttons.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    status.buttons.forEach { btn ->
                        GuideActionButton(btn, Modifier.weight(1f).height(44.dp), ink, bg)
                    }
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StatusIcon(status.icon, iconTint)
                Column(Modifier.weight(1f)) {
                    Text(
                        status.title,
                        color = ink,
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyMedium.tabular,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        status.desc,
                        color = ink.copy(.72f),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        style = MaterialTheme.typography.bodySmall.tabular,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (status.buttons.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        status.buttons.forEach { btn ->
                            GuideActionButton(btn, Modifier.height(38.dp), ink, bg)
                        }
                    }
                }
            }
        }

        if (status.phase == "A" && status.progress != null) {
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .clip(CircleShape)
                    .background(ink.copy(.12f))
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(status.progress.coerceIn(0.03f, 1f))
                        .fillMaxHeight()
                        .background(ink)
                )
            }
        }
    }
}

@Composable
private fun StatusIcon(kind: String, tint: Color) {
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        if (kind == "spinner") {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = tint,
                trackColor = tint.copy(.18f)
            )
        } else {
            Glyph(kind, tint, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun GuideActionButton(btn: GuideButton, modifier: Modifier, ink: Color, bg: Color) {
    if (btn.primary) {
        Button(
            onClick = btn.onClick,
            modifier = modifier,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
            colors = ButtonDefaults.buttonColors(containerColor = ink, contentColor = bg)
        ) {
            Text(btn.label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    } else {
        OutlinedButton(
            onClick = btn.onClick,
            modifier = modifier,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, ink.copy(.22f))
        ) {
            Text(btn.label, color = ink, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
private fun GuideStage(
    slides: List<GuideSlide>,
    index: Int,
    direction: Int,
    aspectRatio: Float,
    light: Boolean,
    modifier: Modifier,
    onSwipe: (Int) -> Unit
) {
    val context = LocalContext.current
    val motion = motionEnabled()
    val slideShape = RoundedCornerShape(16.dp)
    val borderColor = if (light) Color.Black.copy(.10f) else Color.White.copy(.12f)
    var dragAccum by remember { mutableFloatStateOf(0f) }

    Box(
        modifier
            .aspectRatio(aspectRatio)
            .clip(slideShape)
            .background(Color(0xff14171c))
            .pointerInput(slides.size, index) {
                detectHorizontalDragGestures(
                    onDragStart = { dragAccum = 0f },
                    onHorizontalDrag = { _, amount -> dragAccum += amount },
                    onDragEnd = {
                        if (dragAccum < -64f) onSwipe(1)
                        else if (dragAccum > 64f) onSwipe(-1)
                        dragAccum = 0f
                    },
                    onDragCancel = { dragAccum = 0f }
                )
            }
    ) {
        val shiftPx = with(LocalDensity.current) { 12.dp.roundToPx() }
        AnimatedContent(
            targetState = index,
            transitionSpec = {
                if (!motion) {
                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                } else {
                    (fadeIn(tween(240, easing = guideEaseOut)) +
                        slideInHorizontally(tween(240, easing = guideEaseOut)) { direction * shiftPx }) togetherWith
                        fadeOut(tween(200, easing = guideEaseOut))
                }
            },
            label = "guide-slide"
        ) { targetIndex ->
            val slide = slides[targetIndex]
            Box(Modifier.fillMaxSize()) {
                val request = remember(slide.asset) {
                    ImageRequest.Builder(context).data(slide.asset).build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = slide.alt,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                FocusOverlay(slide, motion)
            }
        }
        // 描边画在图片上层，避免四角露缝。
        Box(Modifier.matchParentSize().border(1.dp, borderColor, slideShape))
    }
}

@Composable
private fun FocusOverlay(slide: GuideSlide, motion: Boolean) {
    if (slide.focuses.isEmpty() && slide.zones.isEmpty()) return

    val dimAlpha = remember(slide.asset) { Animatable(if (motion) 0f else 1f) }
    val ringScale = remember(slide.asset) { Animatable(if (motion) 1.08f else 1f) }
    val ringAlpha = remember(slide.asset) { Animatable(if (motion) 0f else 1f) }
    val tagAlpha = remember(slide.asset) { Animatable(if (motion) 0f else 1f) }
    val pulseProgress = remember(slide.asset) { Animatable(if (motion) 0f else 1f) }

    LaunchedEffect(slide.asset, motion) {
        if (!motion) {
            dimAlpha.snapTo(1f)
            ringScale.snapTo(1f)
            ringAlpha.snapTo(1f)
            tagAlpha.snapTo(1f)
            pulseProgress.snapTo(1f)
            return@LaunchedEffect
        }
        launch { dimAlpha.animateTo(1f, tween(180, easing = guideEaseOut)) }
        launch { ringScale.animateTo(1f, tween(260, easing = guideEaseOut)) }
        launch { ringAlpha.animateTo(1f, tween(260, easing = guideEaseOut)) }
        launch {
            delay(80)
            tagAlpha.animateTo(1f, tween(160, easing = guideEaseOut))
        }
        delay(260)
        pulseProgress.animateTo(1f, tween(600, easing = guideEaseOut))
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val density = LocalDensity.current

        if (slide.focuses.isNotEmpty()) {
            Canvas(Modifier.fillMaxSize()) {
                val padPx = 6.dp.toPx()
                val strokePx = 1.5.dp.toPx()
                val pulseExpand = 8.dp.toPx() * pulseProgress.value
                val path = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(0f, 0f, size.width, size.height))
                    slide.focuses.forEach { f ->
                        val rect = Rect(
                            f.x * size.width,
                            f.y * size.height,
                            (f.x + f.w) * size.width,
                            (f.y + f.h) * size.height
                        )
                        when (f.shape) {
                            FocusShape.Circle -> {
                                val r = max(rect.width, rect.height) / 2f
                                addOval(Rect(rect.center.x - r, rect.center.y - r, rect.center.x + r, rect.center.y + r))
                            }
                            FocusShape.Pill -> {
                                val r = rect.height / 2f
                                addRoundRect(RoundRect(rect, CornerRadius(r, r)))
                            }
                            FocusShape.Rect -> {
                                val r = f.cornerDp.dp.toPx()
                                addRoundRect(RoundRect(rect, CornerRadius(r, r)))
                            }
                        }
                    }
                }
                drawPath(path, Color.Black.copy(alpha = 0.36f * dimAlpha.value))

                slide.focuses.forEachIndexed { idx, f ->
                    val primary = idx == 0
                    val baseAlpha = (if (primary) 0.92f else 0.60f) * ringAlpha.value
                    val cx = (f.x + f.w / 2f) * size.width
                    val cy = (f.y + f.h / 2f) * size.height
                    val bw = f.w * size.width
                    val bh = f.h * size.height

                    fun drawOutline(extraPad: Float, scale: Float, alpha: Float) {
                        if (alpha <= 0.005f) return
                        val color = Color.White.copy(alpha = alpha)
                        when (f.shape) {
                            FocusShape.Circle -> {
                                val r = (max(bw, bh) / 2f + extraPad) * scale
                                drawCircle(color, radius = r, center = Offset(cx, cy), style = Stroke(strokePx))
                            }
                            FocusShape.Pill -> {
                                val rw = (bw + extraPad * 2f) * scale
                                val rh = (bh + extraPad * 2f) * scale
                                drawRoundRect(
                                    color = color,
                                    topLeft = Offset(cx - rw / 2f, cy - rh / 2f),
                                    size = Size(rw, rh),
                                    cornerRadius = CornerRadius(rh / 2f, rh / 2f),
                                    style = Stroke(strokePx)
                                )
                            }
                            FocusShape.Rect -> {
                                val rw = (bw + extraPad * 2f) * scale
                                val rh = (bh + extraPad * 2f) * scale
                                val cr = f.cornerDp.dp.toPx() + extraPad
                                drawRoundRect(
                                    color = color,
                                    topLeft = Offset(cx - rw / 2f, cy - rh / 2f),
                                    size = Size(rw, rh),
                                    cornerRadius = CornerRadius(cr, cr),
                                    style = Stroke(strokePx)
                                )
                            }
                        }
                    }

                    drawOutline(padPx, ringScale.value, baseAlpha)
                    if (primary && motion && pulseProgress.value in 0.001f..0.999f) {
                        drawOutline(padPx + pulseExpand, 1f, 0.65f * (1f - pulseProgress.value))
                    }
                }
            }

            // 短标签（白底 #111 字、高 24dp、左右内边距 8dp、圆角 8dp，环外 8dp 靠内侧）
            slide.focuses.forEach { f ->
                val padPx = with(density) { 6.dp.toPx() }
                val gapPx = with(density) { 8.dp.toPx() }
                val tagH = with(density) { 24.dp.toPx() }
                val estW = with(density) { (f.label.length * 13 + 18).dp.toPx() }
                val rx = f.x * wPx - padPx
                val ry = f.y * hPx - padPx
                val rw = f.w * wPx + padPx * 2f
                val rh = f.h * hPx + padPx * 2f

                val (tx, ty) = when (f.tagSide) {
                    TagSide.Top -> (rx + rw / 2f - estW / 2f) to (ry - gapPx - tagH)
                    TagSide.Bottom -> (rx + rw / 2f - estW / 2f) to (ry + rh + gapPx)
                    TagSide.Left -> (rx - gapPx - estW) to (ry + rh / 2f - tagH / 2f)
                    TagSide.Right -> (rx + rw + gapPx) to (ry + gapPx)
                }
                val safeX = tx.coerceIn(gapPx, (wPx - estW - gapPx).coerceAtLeast(gapPx))
                val safeY = ty.coerceIn(gapPx, (hPx - tagH - gapPx).coerceAtLeast(gapPx))

                GuideTag(
                    label = f.label,
                    modifier = Modifier
                        .offset { IntOffset(safeX.roundToInt(), safeY.roundToInt()) }
                        .alpha(tagAlpha.value)
                )
            }
        } else if (slide.zones.isNotEmpty()) {
            // 手机手势图：不画环，用三个短标签标出「亮度」「进度」「音量」区域
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.22f * dimAlpha.value)))
            slide.zones.forEach { z ->
                val tagH = with(density) { 24.dp.toPx() }
                val estW = with(density) { (z.label.length * 13 + 18).dp.toPx() }
                val px = (z.x * wPx - estW / 2f).coerceIn(8f, (wPx - estW - 8f).coerceAtLeast(8f))
                val py = (z.y * hPx - tagH / 2f).coerceIn(8f, (hPx - tagH - 8f).coerceAtLeast(8f))
                GuideTag(
                    label = z.label,
                    modifier = Modifier
                        .offset { IntOffset(px.roundToInt(), py.roundToInt()) }
                        .alpha(tagAlpha.value)
                )
            }
        }
    }
}

@Composable
private fun GuideTag(label: String, modifier: Modifier) {
    Box(
        modifier
            .height(24.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = Color(0xff111111),
            fontSize = 12.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun TabletTipsRow(slides: List<GuideSlide>, selected: Int, onSelect: (Int) -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        slides.forEachIndexed { idx, slide ->
            val isSelected = idx == selected
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (isSelected) ink.copy(.08f) else Color.Transparent)
                    .semantics {
                        this.role = Role.Tab
                        this.selected = isSelected
                    }
                    .clickable { onSelect(idx) }
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    slide.title,
                    color = if (isSelected) ink else ink.copy(.72f),
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    slide.body,
                    color = if (isSelected) ink.copy(.90f) else ink.copy(.56f),
                    fontSize = 13.sp,
                    lineHeight = 19.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun PhoneTipsSwitcher(slides: List<GuideSlide>, selected: Int, onSelect: (Int) -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val surface = MaterialTheme.colorScheme.background
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(CircleShape)
                .background(ink.copy(.08f))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            slides.forEachIndexed { idx, slide ->
                val isSelected = idx == selected
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(if (isSelected) ink else Color.Transparent)
                        .semantics {
                            this.role = Role.Tab
                            this.selected = isSelected
                        }
                        .clickable { onSelect(idx) }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        slide.title,
                        color = if (isSelected) surface else ink.copy(.78f),
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Text(
            slides[selected].body,
            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp).padding(horizontal = 4.dp),
            color = ink.copy(.88f),
            fontSize = 14.sp,
            lineHeight = 21.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
