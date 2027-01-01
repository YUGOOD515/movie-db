package io.moviedb.standalone

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val posterEaseOut = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private val posterBg = Color(0xff101114)

private enum class FocusShape { Circle, Pill, Rect }
private enum class TagSide { Top, Bottom, Left, Right }

private data class PosterFocus(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val shape: FocusShape,
    val label: String,
    val tagSide: TagSide,
    val cornerDp: Float = 16f
)

private data class PosterZone(val x: Float, val y: Float, val label: String)

private data class PosterSlide(
    val assetPath: String,
    val title: String,
    val body: String,
    val alt: String,
    val focuses: List<PosterFocus> = emptyList(),
    val zones: List<PosterZone> = emptyList()
)

private data class DecodedSlide(val sharp: ImageBitmap, val ambient: ImageBitmap)

private val tabletPosterSlides = listOf(
    PosterSlide(
        assetPath = "guide/tablet_nav.webp",
        title = "导航与搜索",
        body = "用底部导航切换页面，点右下角搜索媒体库。",
        alt = "平板首页界面，标出底部导航胶囊与右下角全局搜索按钮",
        focuses = listOf(
            PosterFocus(0.3238f, 0.9169f, 0.3676f, 0.0462f, FocusShape.Pill, "底部导航", TagSide.Top),
            PosterFocus(0.9406f, 0.9050f, 0.0437f, 0.0700f, FocusShape.Circle, "全局搜索", TagSide.Left),
        ),
    ),
    PosterSlide(
        assetPath = "guide/tablet_island.webp",
        title = "AI 导入助手",
        body = "点左上角灵动岛查看进度，认错的影片也在这里改。",
        alt = "平板展开的灵动岛面板，可更新网盘与纠正误识别作品",
        focuses = listOf(
            PosterFocus(0.0180f, 0.0640f, 0.3000f, 0.7560f, FocusShape.Rect, "灵动岛面板", TagSide.Right, cornerDp = 22f),
        ),
    ),
    PosterSlide(
        assetPath = "guide/tablet_player.webp",
        title = "播放与换图",
        body = "播放时可开画中画，海报和背景图在「个性化」里换。",
        alt = "平板播放器控制层，标出右上角画中画按钮",
        focuses = listOf(
            PosterFocus(0.8891f, 0.0175f, 0.0406f, 0.0650f, FocusShape.Circle, "画中画", TagSide.Left),
        ),
    ),
)

private val phonePosterSlides = listOf(
    PosterSlide(
        assetPath = "guide/phone_nav.webp",
        title = "导航与搜索",
        body = "用底部导航切换页面，点右上角搜索媒体库。",
        alt = "手机首页界面，标出底部导航胶囊与右上角全局搜索按钮",
        focuses = listOf(
            PosterFocus(0.0580f, 0.8320f, 0.8840f, 0.1220f, FocusShape.Pill, "底部导航", TagSide.Top),
            PosterFocus(0.6979f, 0.0750f, 0.1250f, 0.1000f, FocusShape.Circle, "全局搜索", TagSide.Bottom),
        ),
    ),
    PosterSlide(
        assetPath = "guide/phone_island.webp",
        title = "AI 导入助手",
        body = "点左上角灵动岛查看进度，认错的影片也在这里改。",
        alt = "手机展开的灵动岛面板，可更新网盘与纠正误识别作品",
        focuses = listOf(
            PosterFocus(0.0450f, 0.0780f, 0.9100f, 0.7360f, FocusShape.Rect, "灵动岛面板", TagSide.Bottom, cornerDp = 22f),
        ),
    ),
    PosterSlide(
        assetPath = "guide/phone_gestures.webp",
        title = "播放手势",
        body = "左侧上下滑调亮度，右侧调音量；横滑快进或后退。",
        alt = "手机播放器控制层，标出亮度、进度与音量三个手势区域",
        zones = listOf(
            PosterZone(0.17f, 0.50f, "亮度"),
            PosterZone(0.50f, 0.50f, "进度"),
            PosterZone(0.83f, 0.50f, "音量"),
        ),
    ),
)

private suspend fun decodeAssetSlide(context: android.content.Context, path: String): DecodedSlide? =
    withContext(Dispatchers.IO) {
        runCatching {
            val raw = context.assets.open(path).use { BitmapFactory.decodeStream(it) } ?: return@runCatching null
            val aw = 32
            val ah = max(20, (raw.height.toFloat() / raw.width * aw).roundToInt())
            val tiny = Bitmap.createScaledBitmap(raw, aw, ah, true)
            DecodedSlide(raw.asImageBitmap(), tiny.asImageBitmap())
        }.getOrNull()
    }

@Composable
internal fun PosterGuideOverlay(
    visible: Boolean,
    onFinish: suspend () -> Unit
) {
    if (!visible) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val motion = motionEnabled()
    val config = LocalConfiguration.current
    val isTablet = config.smallestScreenWidthDp >= 600
    val slides = if (isTablet) tabletPosterSlides else phonePosterSlides
    val ratio = if (isTablet) 16f / 10f else 4f / 5f

    var index by rememberSaveable { mutableIntStateOf(0) }
    var lockUntil by remember { mutableLongStateOf(0L) }
    var leaving by remember { mutableStateOf(false) }
    val decoded = remember(isTablet) { mutableStateMapOf<Int, DecodedSlide>() }

    // 首次出现整页淡入 400ms；点「进入媒体库」整页淡出 240ms
    val pageAlpha = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(motion) {
        if (motion) pageAlpha.animateTo(1f, tween(400, easing = posterEaseOut))
        else pageAlpha.snapTo(1f)
    }

    // 首屏立即解码第 1 张，随后空闲预载第 2、3 张
    LaunchedEffect(slides) {
        decoded[0] = decodeAssetSlide(context, slides[0].assetPath) ?: return@LaunchedEffect
        delay(200)
        for (i in 1..slides.lastIndex) {
            if (!decoded.containsKey(i)) {
                decodeAssetSlide(context, slides[i].assetPath)?.let { decoded[i] = it }
            }
        }
    }

    fun tryGo(target: Int) {
        val next = target.coerceIn(0, slides.lastIndex)
        if (next == index || leaving) return
        val now = System.currentTimeMillis()
        if (now < lockUntil) return
        // 下一张未解码完时先停在当前页，不露空白。
        if (!decoded.containsKey(next)) {
            scope.launch {
                decodeAssetSlide(context, slides[next].assetPath)?.let {
                    decoded[next] = it
                    if (!leaving && next != index) {
                        lockUntil = System.currentTimeMillis() + 300L
                        index = next
                    }
                }
            }
            return
        }
        lockUntil = now + 300L
        index = next
    }

    fun finish() {
        if (leaving || System.currentTimeMillis() < lockUntil) return
        leaving = true
        scope.launch {
            if (motion) pageAlpha.animateTo(0f, tween(240, easing = posterEaseOut))
            onFinish()
        }
    }

    // 第 2、3 页按返回键回看上一页；第 1 页交还系统默认行为。
    BackHandler(enabled = index > 0 && !leaving) {
        tryGo(index - 1)
    }

    val currentIndex = index.coerceIn(0, slides.lastIndex)
    var dragAccum by remember { mutableFloatStateOf(0f) }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .alpha(pageAlpha.value)
            .background(posterBg)
            .pointerInput(currentIndex, slides.size) {
                detectHorizontalDragGestures(
                    onDragStart = { dragAccum = 0f },
                    onHorizontalDrag = { _, amt -> dragAccum += amt },
                    onDragEnd = {
                        // 第 3 页左滑不进入媒体库，仅允许翻页/回看
                        if (dragAccum < -64f && currentIndex < slides.lastIndex) tryGo(currentIndex + 1)
                        else if (dragAccum > 64f && currentIndex > 0) tryGo(currentIndex - 1)
                        dragAccum = 0f
                    },
                    onDragCancel = { dragAccum = 0f }
                )
            }
    ) {
        val winW = maxWidth
        val winH = maxHeight
        val safeBottom = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()
        val phoneLandscape = !isTablet && winW > winH
        val tabletPortrait = isTablet && winH > winW

        if (phoneLandscape) {
            // 手机横屏：4:5 截图贴左高度撑满，文字组在右侧剩余区域居中（最宽 360dp）
            val stageH = winH
            val stageW = min(winW.value * 0.56f, stageH.value * ratio).dp
            val realH = (stageW.value / ratio).dp
            Box(Modifier.fillMaxSize()) {
                PosterAmbientBackdrop(
                    slides = slides,
                    decoded = decoded,
                    currentIndex = currentIndex,
                    height = winH,
                    motion = motion,
                    horizontalFade = true,
                    modifier = Modifier.fillMaxWidth().height(winH)
                )
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    PosterVisualFrame(
                        slides = slides,
                        decoded = decoded,
                        currentIndex = currentIndex,
                        width = stageW,
                        height = realH,
                        fullWidth = false,
                        motion = motion
                    )
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        PosterGuideCopyAndAction(
                            slide = slides[currentIndex],
                            index = currentIndex,
                            total = slides.size,
                            isTablet = false,
                            stickBottom = false,
                            motion = motion,
                            enabled = !leaving,
                            modifier = Modifier.widthIn(max = 360.dp),
                            onNext = { if (currentIndex < slides.lastIndex) tryGo(currentIndex + 1) else finish() }
                        )
                    }
                }
            }
        } else {
            // 上图下文：平板横/竖屏、手机竖屏/矮屏
            val panelMinH = if (isTablet) 224.dp else (238.dp + safeBottom)
            val maxImgH = (winH - panelMinH).coerceAtLeast(240.dp)
            val fitByWidthH = (winW.value / ratio).dp
            val stageH = min(fitByWidthH.value, maxImgH.value).dp
            val stageW = (stageH.value * ratio).dp
            val fullWidth = stageW >= winW - 2.dp

            Box(Modifier.fillMaxSize()) {
                // 第 1 层：氛围层（从 y=0 延伸到清晰截图底边以下 96dp）
                PosterAmbientBackdrop(
                    slides = slides,
                    decoded = decoded,
                    currentIndex = currentIndex,
                    height = stageH + 96.dp,
                    motion = motion,
                    modifier = Modifier.fillMaxWidth().height(stageH + 96.dp)
                )
                Column(
                    Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // 第 2 层 + 第 3 层：贴顶居中清晰截图 + 焦点层
                    PosterVisualFrame(
                        slides = slides,
                        decoded = decoded,
                        currentIndex = currentIndex,
                        width = stageW,
                        height = stageH,
                        fullWidth = fullWidth,
                        motion = motion
                    )

                    // 下方指引区
                    val scroll = rememberScrollState()
                    if (!isTablet) {
                        // 手机竖屏：文字跟着截图，步骤条和按钮固定在底部，多余空间留在两者之间
                        Column(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(scroll)
                                .padding(
                                    start = 24.dp,
                                    end = 24.dp,
                                    top = 24.dp,
                                    bottom = 24.dp + safeBottom
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            PosterAnimatedCopy(slides[currentIndex], isTablet = false, motion = motion)
                            Spacer(Modifier.weight(1f).heightIn(min = 20.dp))
                            PosterStepsBar(currentIndex, slides.size, motion)
                            Spacer(Modifier.height(20.dp))
                            PosterPrimaryButton(
                                label = if (currentIndex == slides.lastIndex) "进入媒体库" else "下一步",
                                enabled = !leaving,
                                modifier = Modifier.fillMaxWidth().height(52.dp),
                                onClick = { if (currentIndex < slides.lastIndex) tryGo(currentIndex + 1) else finish() }
                            )
                        }
                    } else {
                        // 平板横屏：距截图 20dp；平板竖屏：在剩余区域垂直居中
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(scroll)
                                .padding(
                                    start = 24.dp,
                                    end = 24.dp,
                                    top = if (tabletPortrait) 20.dp else 20.dp,
                                    bottom = 32.dp
                                ),
                            contentAlignment = if (tabletPortrait) Alignment.Center else Alignment.TopCenter
                        ) {
                            PosterGuideCopyAndAction(
                                slide = slides[currentIndex],
                                index = currentIndex,
                                total = slides.size,
                                isTablet = true,
                                stickBottom = false,
                                motion = motion,
                                enabled = !leaving,
                                modifier = Modifier.widthIn(max = 576.dp),
                                onNext = { if (currentIndex < slides.lastIndex) tryGo(currentIndex + 1) else finish() }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PosterAmbientBackdrop(
    slides: List<PosterSlide>,
    decoded: Map<Int, DecodedSlide>,
    currentIndex: Int,
    height: Dp,
    motion: Boolean,
    horizontalFade: Boolean = false,
    modifier: Modifier
) {
    Box(modifier) {
        slides.indices.forEach { i ->
            val bmp = decoded[i]?.ambient ?: return@forEach
            val alpha by animateFloatAsState(
                targetValue = if (i == currentIndex) 1f else 0f,
                animationSpec = tween(if (motion) 320 else 0, easing = posterEaseOut),
                label = "ambient-$i"
            )
            if (alpha > 0.005f) {
                Image(
                    bitmap = bmp,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().alpha(alpha)
                )
            }
        }
        // 压黑 36%，最下面 96dp 渐隐至 #101114（横屏左图右文时右侧横向渐隐至 #101114）
        val density = LocalDensity.current
        Canvas(Modifier.fillMaxSize()) {
            if (horizontalFade) {
                drawRect(
                    Brush.horizontalGradient(
                        0f to posterBg.copy(alpha = 0.36f),
                        0.45f to posterBg.copy(alpha = 0.65f),
                        0.72f to posterBg,
                        1f to posterBg
                    )
                )
            } else {
                val fadeH = min(size.height, with(density) { 96.dp.toPx() })
                val stop = ((size.height - fadeH) / max(1f, size.height)).coerceIn(0f, 1f)
                drawRect(
                    Brush.verticalGradient(
                        0f to posterBg.copy(alpha = 0.36f),
                        stop to posterBg.copy(alpha = 0.36f),
                        1f to posterBg
                    )
                )
            }
        }
    }
}

@Composable
private fun PosterVisualFrame(
    slides: List<PosterSlide>,
    decoded: Map<Int, DecodedSlide>,
    currentIndex: Int,
    width: Dp,
    height: Dp,
    fullWidth: Boolean,
    motion: Boolean
) {
    val slide = slides[currentIndex]

    // 焦点动效时序：200ms 焦点变亮(180ms) + 白环 1.08->1(260ms) -> 280ms 标签淡入(160ms) -> 460ms 单次脉冲(600ms)
    val baseDimAlpha = remember(currentIndex) { Animatable(if (motion) 1f else 0f) }
    val ringScale = remember(currentIndex) { Animatable(if (motion) 1.08f else 1f) }
    val ringAlpha = remember(currentIndex) { Animatable(if (motion) 0f else 1f) }
    val tagAlpha = remember(currentIndex) { Animatable(if (motion) 0f else 1f) }
    val pulseProgress = remember(currentIndex) { Animatable(if (motion) 0f else 1f) }

    LaunchedEffect(currentIndex, motion) {
        if (!motion) {
            baseDimAlpha.snapTo(0f)
            ringScale.snapTo(1f)
            ringAlpha.snapTo(1f)
            tagAlpha.snapTo(1f)
            pulseProgress.snapTo(1f)
            return@LaunchedEffect
        }
        delay(200)
        launch { baseDimAlpha.animateTo(0f, tween(180, easing = posterEaseOut)) }
        launch { ringScale.animateTo(1f, tween(260, easing = posterEaseOut)) }
        launch { ringAlpha.animateTo(1f, tween(260, easing = posterEaseOut)) }
        delay(80)
        launch { tagAlpha.animateTo(1f, tween(160, easing = posterEaseOut)) }
        delay(180)
        pulseProgress.animateTo(1f, tween(600, easing = posterEaseOut))
    }

    // 外层不裁切，让靠近顶部的画中画脉冲环完整显示
    Box(Modifier.width(width).height(height)) {
        // 第 2 层：清晰截图 + 36% 压暗层一起做 6dp 羽化（顶边不羽化，满宽时左右不羽化）
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val feather = 6.dp.toPx()
                    // 底边 6dp 羽化
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Black,
                            1f to Color.Transparent,
                            startY = size.height - feather,
                            endY = size.height
                        ),
                        topLeft = Offset(0f, size.height - feather),
                        size = Size(size.width, feather),
                        blendMode = BlendMode.DstIn
                    )
                    if (!fullWidth) {
                        // 左边 6dp 羽化
                        drawRect(
                            brush = Brush.horizontalGradient(
                                0f to Color.Transparent,
                                1f to Color.Black,
                                startX = 0f,
                                endX = feather
                            ),
                            topLeft = Offset.Zero,
                            size = Size(feather, size.height),
                            blendMode = BlendMode.DstIn
                        )
                        // 右边 6dp 羽化
                        drawRect(
                            brush = Brush.horizontalGradient(
                                0f to Color.Black,
                                1f to Color.Transparent,
                                startX = size.width - feather,
                                endX = size.width
                            ),
                            topLeft = Offset(size.width - feather, 0f),
                            size = Size(feather, size.height),
                            blendMode = BlendMode.DstIn
                        )
                    }
                }
        ) {
            slides.indices.forEach { i ->
                val bmp = decoded[i]?.sharp ?: return@forEach
                val alpha by animateFloatAsState(
                    targetValue = if (i == currentIndex) 1f else 0f,
                    animationSpec = tween(if (motion) 320 else 0, easing = posterEaseOut),
                    label = "sharp-$i"
                )
                if (alpha > 0.005f) {
                    Image(
                        bitmap = bmp,
                        contentDescription = if (i == currentIndex) slides[i].alt else null,
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize().alpha(alpha)
                    )
                }
            }

            // 压暗层统一 36%，放进清晰截图内部一起羽化
            Canvas(Modifier.fillMaxSize()) {
                if (slide.focuses.isNotEmpty()) {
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
                    drawPath(path, Color.Black.copy(alpha = 0.36f))
                    // 仅在焦点洞内做由暗变亮，避免全屏闪烁
                    if (baseDimAlpha.value > 0.005f) {
                        slide.focuses.forEach { f ->
                            val rect = Rect(
                                f.x * size.width,
                                f.y * size.height,
                                (f.x + f.w) * size.width,
                                (f.y + f.h) * size.height
                            )
                            val c = Color.Black.copy(alpha = 0.36f * baseDimAlpha.value)
                            when (f.shape) {
                                FocusShape.Circle -> {
                                    val r = max(rect.width, rect.height) / 2f
                                    drawCircle(c, radius = r, center = rect.center)
                                }
                                FocusShape.Pill -> {
                                    val r = rect.height / 2f
                                    drawRoundRect(c, topLeft = rect.topLeft, size = rect.size, cornerRadius = CornerRadius(r, r))
                                }
                                FocusShape.Rect -> {
                                    val r = f.cornerDp.dp.toPx()
                                    drawRoundRect(c, topLeft = rect.topLeft, size = rect.size, cornerRadius = CornerRadius(r, r))
                                }
                            }
                        }
                    }
                } else {
                    // 手机手势页压暗统一为 36%
                    drawRect(Color.Black.copy(alpha = 0.36f))
                }
            }
        }

        // 第 3 层：白环 + 短标签，不羽化、不裁切
        val density = LocalDensity.current
        val wPx = with(density) { width.toPx() }
        val hPx = with(density) { height.toPx() }

        if (slide.focuses.isNotEmpty()) {
            Canvas(Modifier.fillMaxSize()) {
                val padPx = 6.dp.toPx()
                val strokePx = 1.5.dp.toPx()
                val pulseExpand = 8.dp.toPx() * pulseProgress.value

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
                        drawOutline(padPx + pulseExpand, 1f, 0.70f * (1f - pulseProgress.value))
                    }
                }
            }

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

                PosterTag(
                    label = f.label,
                    modifier = Modifier
                        .offset { IntOffset(safeX.roundToInt(), safeY.roundToInt()) }
                        .alpha(tagAlpha.value)
                )
            }
        } else if (slide.zones.isNotEmpty()) {
            slide.zones.forEach { z ->
                val tagH = with(density) { 24.dp.toPx() }
                val estW = with(density) { (z.label.length * 13 + 18).dp.toPx() }
                val px = (z.x * wPx - estW / 2f).coerceIn(8f, (wPx - estW - 8f).coerceAtLeast(8f))
                val py = (z.y * hPx - tagH / 2f).coerceIn(8f, (hPx - tagH - 8f).coerceAtLeast(8f))
                PosterTag(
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
private fun PosterTag(label: String, modifier: Modifier) {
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
private fun PosterAnimatedCopy(slide: PosterSlide, isTablet: Boolean, motion: Boolean) {
    var displayed by remember { mutableStateOf(slide) }
    val alpha = remember { Animatable(1f) }
    val offsetY = remember { Animatable(0f) }

    LaunchedEffect(slide, motion) {
        if (displayed == slide) return@LaunchedEffect
        if (!motion) {
            displayed = slide
            alpha.snapTo(1f)
            offsetY.snapTo(0f)
            return@LaunchedEffect
        }
        alpha.animateTo(0f, tween(120, easing = posterEaseOut))
        displayed = slide
        offsetY.snapTo(8f)
        launch { alpha.animateTo(1f, tween(240, easing = posterEaseOut)) }
        launch { offsetY.animateTo(0f, tween(240, easing = posterEaseOut)) }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                this.alpha = alpha.value
                translationY = offsetY.value.dp.toPx()
            },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            displayed.title,
            color = Color.White,
            fontSize = if (isTablet) 32.sp else 28.sp,
            lineHeight = if (isTablet) 40.sp else 36.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.5).sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            displayed.body,
            modifier = Modifier.widthIn(max = 576.dp),
            color = Color.White.copy(alpha = 0.72f),
            fontSize = 16.sp,
            lineHeight = if (isTablet) 26.sp else 25.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PosterStepsBar(current: Int, total: Int, motion: Boolean) {
    Row(
        modifier = Modifier.semantics {
            contentDescription = "第 ${current + 1} 页，共 $total 页"
            liveRegion = LiveRegionMode.Polite
        },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(total) { i ->
            val active = i == current
            val w by animateDpAsState(
                targetValue = if (active) 20.dp else 8.dp,
                animationSpec = tween(if (motion) 240 else 0, easing = posterEaseOut),
                label = "step-w-$i"
            )
            Box(
                Modifier
                    .width(w)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(if (active) Color.White else Color.White.copy(alpha = 0.24f))
            )
        }
    }
}

@Composable
private fun PosterPrimaryButton(
    label: String,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.White,
            contentColor = posterBg,
            disabledContainerColor = Color.White.copy(.7f),
            disabledContentColor = posterBg
        )
    ) {
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun PosterGuideCopyAndAction(
    slide: PosterSlide,
    index: Int,
    total: Int,
    isTablet: Boolean,
    stickBottom: Boolean,
    motion: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onNext: () -> Unit
) {
    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        PosterAnimatedCopy(slide, isTablet = isTablet, motion = motion)
        Spacer(Modifier.height(20.dp))
        PosterStepsBar(index, total, motion)
        Spacer(Modifier.height(20.dp))
        PosterPrimaryButton(
            label = if (index == total - 1) "进入媒体库" else "下一步",
            enabled = enabled,
            modifier = if (isTablet) Modifier.width(200.dp).height(48.dp) else Modifier.fillMaxWidth().height(52.dp),
            onClick = onNext
        )
    }
}

// ---------------------------------------------------------------------------
// 极简空库落点页（看完三页海报引导后，库里尚无作品时展示）
// ---------------------------------------------------------------------------

@Composable
internal fun EmptyFallbackHome(
    home: JSONObject,
    island: TaskIslandController,
    foreground: Boolean,
    onAutoRefresh: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenDiscover: () -> Unit,
    onOpenIsland: () -> Unit
) {
    val light = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val ink = MaterialTheme.colorScheme.onSurface
    val bg = MaterialTheme.colorScheme.background
    val emptyKind = home.text("empty_state_kind").ifBlank { "no_drive" }

    val isActive = island.active || island.tasks.any { it.text("state") in setOf("running", "queued", "waiting") }
    val pendingIssues = island.pendingIssues
    val liveTitles = remember(island.pipeline, island.tasks) {
        val fromPipeline = island.pipeline?.optInt("titles", 0) ?: 0
        val fromTasks = island.tasks.sumOf { if (it.text("kind") == "import") it.optInt("core", 0) else 0 }
        max(fromPipeline, fromTasks)
    }

    var maxTitles by rememberSaveable { mutableIntStateOf(0) }
    var firstImportAt by rememberSaveable { mutableLongStateOf(0L) }
    var lastRefreshAt by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(liveTitles) {
        if (liveTitles > maxTitles) maxTitles = liveTitles
        if (maxTitles > 0 && firstImportAt == 0L) firstImportAt = System.currentTimeMillis()
    }

    // 满足任一条件切到正式首页：已入库 6 部、首部入库满 15 秒、或导入结束且至少有 1 部；
    // 页面在后台或灵动岛打开时暂缓。
    LaunchedEffect(maxTitles, isActive, foreground, island.expanded, firstImportAt) {
        if (maxTitles <= 0 || !foreground || island.expanded) return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (now - lastRefreshAt < 10_000L) return@LaunchedEffect
        val elapsed = if (firstImportAt > 0L) now - firstImportAt else 0L
        if (maxTitles >= 6 || !isActive || elapsed >= 15_000L) {
            lastRefreshAt = now
            onAutoRefresh()
        } else {
            delay(max(100L, 15_000L - elapsed))
            if (foreground && !island.expanded && System.currentTimeMillis() - lastRefreshAt >= 10_000L) {
                lastRefreshAt = System.currentTimeMillis()
                onAutoRefresh()
            }
        }
    }

    val topSafe = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    Box(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = 24.dp,
                end = 24.dp,
                top = topSafe + MovieLayout.headerHeight,
                bottom = LocalListBottom.current + 24.dp
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.widthIn(max = 384.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            when {
                pendingIssues > 0 -> {
                    Glyph("triangle-alert", toneColor("warning", light, ink), Modifier.size(28.dp))
                    Spacer(Modifier.height(16.dp))
                    Text("有 $pendingIssues 项需要你确认", fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, color = ink, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text("确认后会继续入库", fontSize = 14.sp, lineHeight = 22.sp, color = ink.copy(.72f), textAlign = TextAlign.Center)
                    Spacer(Modifier.height(24.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onOpenIsland, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = ink, contentColor = bg)) {
                            Text("去确认", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(onOpenDiscover, shape = CircleShape) {
                            Text("去发现页逛逛", color = ink)
                        }
                    }
                }
                isActive -> {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.4.dp, color = ink, trackColor = ink.copy(.18f))
                    Spacer(Modifier.height(16.dp))
                    Text("正在导入影片", fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, color = ink, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text("影片入库后会自动显示在这里", fontSize = 14.sp, lineHeight = 22.sp, color = ink.copy(.72f), textAlign = TextAlign.Center)
                    Spacer(Modifier.height(24.dp))
                    OutlinedButton(onOpenDiscover, shape = CircleShape) {
                        Text("去发现页逛逛", color = ink)
                    }
                }
                else -> {
                    val (icon, title, desc) = when (emptyKind) {
                        "no_root" -> Triple("folder", "还没选择影视目录", "选好后会自动开始扫描")
                        "empty_scan" -> Triple("folder-search", "没有找到可导入的影片", "检查所选目录，或换一个目录再试")
                        else -> Triple("hard-drive", "还没有连接网盘", "连接后会自动识别并导入影片")
                    }
                    Glyph(icon, ink, Modifier.size(28.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(title, fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, color = ink, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text(desc, fontSize = 14.sp, lineHeight = 22.sp, color = ink.copy(.72f), textAlign = TextAlign.Center)
                    Spacer(Modifier.height(24.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onOpenSources, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = ink, contentColor = bg)) {
                            Text("前往片源与网盘", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(onOpenDiscover, shape = CircleShape) {
                            Text("去发现页逛逛", color = ink)
                        }
                    }
                }
            }
        }
    }
}
