package io.moviedb.standalone

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.Shader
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
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Random
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val posterEaseOut = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private val posterBg = Color(0xff101114)
private val sCurveT = floatArrayOf(0f, 0.2f, 0.4f, 0.6f, 0.8f, 1f)
private val sCurveV = floatArrayOf(0f, 0.10f, 0.35f, 0.65f, 0.90f, 1f)

// 屏幕分辨率静态颗粒噪点（2% 不透明度），消除深紫氛围渐变的 8-bit 色带。
private val ambientNoisePaint: AndroidPaint by lazy {
    val size = 128
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(size * size)
    val rng = Random(20270101L)
    for (i in pixels.indices) {
        val v = rng.nextInt(256)
        pixels[i] = AndroidColor.argb(255, v, v, v)
    }
    bmp.setPixels(pixels, 0, size, 0, 0, size, size)
    AndroidPaint().apply {
        shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        alpha = 5 // ~2% opacity
        isFilterBitmap = false
    }
}

private fun sCurveMaskStops(transparentToOpaque: Boolean): Array<Pair<Float, Color>> =
    Array(sCurveT.size) { i ->
        val a = if (transparentToOpaque) sCurveV[i] else (1f - sCurveV[i])
        sCurveT[i] to Color.Black.copy(alpha = a)
    }

private enum class FocusShape { Circle, Pill, Rect }
private enum class TagSide { Top, Bottom, Left, Right }
private enum class ZoneAxis { Vertical, Horizontal }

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

private data class PosterZone(val x: Float, val y: Float, val label: String, val axis: ZoneAxis)

private data class PosterSlide(
    val assetPath: String,
    val title: String,
    val body: String,
    val alt: String,
    val dimAlpha: Float = 0.36f,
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
            PosterFocus(0.3055f, 0.9050f, 0.3886f, 0.0694f, FocusShape.Pill, "", TagSide.Top),
            PosterFocus(0.9406f, 0.9050f, 0.0437f, 0.0700f, FocusShape.Circle, "全局搜索", TagSide.Left),
        ),
    ),
    PosterSlide(
        assetPath = "guide/tablet_island.webp",
        title = "AI 导入助手",
        body = "点左上角灵动岛查看进度，认错的影片也在这里改。",
        alt = "平板展开的灵动岛面板，可更新网盘与纠正误识别作品",
        focuses = listOf(
            PosterFocus(0.0156f, 0.0125f, 0.3028f, 0.7988f, FocusShape.Rect, "", TagSide.Right, cornerDp = 22f),
        ),
    ),
    PosterSlide(
        assetPath = "guide/tablet_player.webp",
        title = "播放与换图",
        body = "播放时可开画中画，海报和背景图在「个性化」里换。",
        alt = "平板播放器控制层，标出右上角画中画按钮",
        focuses = listOf(
            PosterFocus(0.8891f, 0.0225f, 0.0422f, 0.0675f, FocusShape.Circle, "画中画", TagSide.Left),
        ),
    ),
)

private val phonePosterSlides = listOf(
    PosterSlide(
        assetPath = "guide/phone_nav.webp",
        title = "导航与搜索",
        body = "底部导航切换页面，右上角搜索媒体库。",
        alt = "手机首页界面，标出底部导航胶囊与右上角全局搜索按钮",
        focuses = listOf(
            PosterFocus(0.0521f, 0.8292f, 0.8941f, 0.1277f, FocusShape.Pill, "", TagSide.Top),
            PosterFocus(0.6979f, 0.0167f, 0.1250f, 0.1000f, FocusShape.Circle, "全局搜索", TagSide.Bottom),
        ),
    ),
    PosterSlide(
        assetPath = "guide/phone_island.webp",
        title = "AI 导入助手",
        body = "点左上角灵动岛查看进度，认错的影片也在这里改。",
        alt = "手机展开的灵动岛面板，可更新网盘与纠正误识别作品",
        focuses = listOf(
            PosterFocus(0.0417f, 0.0208f, 0.9149f, 0.7848f, FocusShape.Rect, "", TagSide.Bottom, cornerDp = 22f),
        ),
    ),
    PosterSlide(
        assetPath = "guide/phone_gestures.webp",
        title = "播放手势",
        body = "左侧调亮度，右侧调音量，横滑调进度。",
        alt = "手机播放器控制层，标出亮度、进度与音量三个手势区域",
        dimAlpha = 0.20f,
        zones = listOf(
            PosterZone(0.17f, 0.40f, "亮度", ZoneAxis.Vertical),
            PosterZone(0.50f, 0.40f, "进度", ZoneAxis.Horizontal),
            PosterZone(0.83f, 0.40f, "音量", ZoneAxis.Vertical),
        ),
    ),
)

// 逐级减半到 128px 宽 -> 压高光增饱和 -> 3 遍半径 8px 可分离盒式模糊（clamp 边缘）。
// 最低支持 API 28，不依赖 API 31+ Modifier.blur，各机型观感一致。
private fun buildAmbientBitmap(raw: Bitmap): Bitmap {
    var cur = raw
    while (cur.width / 2 >= 128) {
        val nw = (cur.width / 2).coerceAtLeast(1)
        val nh = (cur.height / 2).coerceAtLeast(1)
        val next = Bitmap.createScaledBitmap(cur, nw, nh, true)
        if (cur !== raw) cur.recycle()
        cur = next
    }
    val w = 128
    val h = max(64, (cur.height.toFloat() / max(1, cur.width) * w).roundToInt())
    val scaled = if (cur.width == w && cur.height == h) cur else Bitmap.createScaledBitmap(cur, w, h, true).also {
        if (cur !== raw) cur.recycle()
    }
    val work = if (scaled !== raw && scaled.isMutable && scaled.config == Bitmap.Config.ARGB_8888) {
        scaled
    } else {
        scaled.copy(Bitmap.Config.ARGB_8888, true).also { if (scaled !== raw) scaled.recycle() }
    }

    val pixels = IntArray(w * h)
    work.getPixels(pixels, 0, w, 0, 0, w, h)

    // 先压高光再模糊，避免白色按钮糊成灰块；饱和度乘 1.15 保持深色氛围质感。
    for (i in pixels.indices) {
        val c = pixels[i]
        val r = ((c ushr 16) and 0xff).toFloat()
        val g = ((c ushr 8) and 0xff).toFloat()
        val b = (c and 0xff).toFloat()
        val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val gain = 1f - luma / (luma + 128f)
        val rr = r * gain
        val gg = g * gain
        val bb = b * gain
        val l2 = luma * gain
        val r2 = (l2 + (rr - l2) * 1.15f).coerceIn(0f, 255f).roundToInt()
        val g2 = (l2 + (gg - l2) * 1.15f).coerceIn(0f, 255f).roundToInt()
        val b2 = (l2 + (bb - l2) * 1.15f).coerceIn(0f, 255f).roundToInt()
        pixels[i] = (0xff shl 24) or (r2 shl 16) or (g2 shl 8) or b2
    }

    // 3 遍半径 8px 可分离盒式模糊（等效高斯 sigma ≈ 6.6% 画面宽度），边缘 clamp。
    val radius = 8
    val span = radius * 2 + 1
    val tmp = IntArray(w * h)
    repeat(3) {
        // 水平方向
        for (y in 0 until h) {
            val row = y * w
            var sr = 0
            var sg = 0
            var sb = 0
            for (k in -radius..radius) {
                val c = pixels[row + k.coerceIn(0, w - 1)]
                sr += (c ushr 16) and 0xff
                sg += (c ushr 8) and 0xff
                sb += c and 0xff
            }
            for (x in 0 until w) {
                tmp[row + x] = (0xff shl 24) or ((sr / span) shl 16) or ((sg / span) shl 8) or (sb / span)
                val outC = pixels[row + (x - radius).coerceIn(0, w - 1)]
                val inC = pixels[row + (x + radius + 1).coerceIn(0, w - 1)]
                sr += ((inC ushr 16) and 0xff) - ((outC ushr 16) and 0xff)
                sg += ((inC ushr 8) and 0xff) - ((outC ushr 8) and 0xff)
                sb += (inC and 0xff) - (outC and 0xff)
            }
        }
        // 垂直方向
        for (x in 0 until w) {
            var sr = 0
            var sg = 0
            var sb = 0
            for (k in -radius..radius) {
                val c = tmp[k.coerceIn(0, h - 1) * w + x]
                sr += (c ushr 16) and 0xff
                sg += (c ushr 8) and 0xff
                sb += c and 0xff
            }
            for (y in 0 until h) {
                pixels[y * w + x] = (0xff shl 24) or ((sr / span) shl 16) or ((sg / span) shl 8) or (sb / span)
                val outC = tmp[(y - radius).coerceIn(0, h - 1) * w + x]
                val inC = tmp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                sr += ((inC ushr 16) and 0xff) - ((outC ushr 16) and 0xff)
                sg += ((inC ushr 8) and 0xff) - ((outC ushr 8) and 0xff)
                sb += (inC and 0xff) - (outC and 0xff)
            }
        }
    }

    work.setPixels(pixels, 0, w, 0, 0, w, h)
    return work
}

private suspend fun decodeAssetSlide(context: android.content.Context, path: String): DecodedSlide? =
    withContext(Dispatchers.IO) {
        runCatching {
            val raw = context.assets.open(path).use { BitmapFactory.decodeStream(it) } ?: return@runCatching null
            val ambient = buildAmbientBitmap(raw)
            DecodedSlide(raw.asImageBitmap(), ambient.asImageBitmap())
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
            // 手机横屏：4:5 截图贴左高度撑满，右边羽化 18%（底边不羽化），文字组在右侧居中
            val stageH = winH
            val stageW = min(winW.value * 0.56f, stageH.value * ratio).dp
            val realH = (stageW.value / ratio).dp
            Box(Modifier.fillMaxSize()) {
                PosterAmbientBackdrop(
                    slides = slides,
                    decoded = decoded,
                    currentIndex = currentIndex,
                    stageHeight = realH,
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
                        landscapeSide = true,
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
                // 第 1 层：氛围层（从 y=0 延伸到清晰截图底边以下 160dp，从 70% 截图高起以 S 曲线淡出）
                PosterAmbientBackdrop(
                    slides = slides,
                    decoded = decoded,
                    currentIndex = currentIndex,
                    stageHeight = stageH,
                    motion = motion,
                    modifier = Modifier.fillMaxWidth().height(stageH + 160.dp)
                )
                Column(
                    Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // 第 2 层 + 第 3 层：贴顶居中清晰截图（压暗+长羽化） + 未羽化焦点原图 + 白环标签
                    PosterVisualFrame(
                        slides = slides,
                        decoded = decoded,
                        currentIndex = currentIndex,
                        width = stageW,
                        height = stageH,
                        fullWidth = fullWidth,
                        landscapeSide = false,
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
    stageHeight: Dp,
    motion: Boolean,
    horizontalFade: Boolean = false,
    modifier: Modifier
) {
    val alphas = slides.indices.map { i ->
        animateFloatAsState(
            targetValue = if (i == currentIndex) 1f else 0f,
            animationSpec = tween(if (motion) 320 else 0, easing = posterEaseOut),
            label = "ambient-$i"
        ).value
    }
    val density = LocalDensity.current
    Canvas(modifier) {
        val dstW = size.width.roundToInt().coerceAtLeast(1)
        val dstH = size.height.roundToInt().coerceAtLeast(1)
        slides.indices.forEach { i ->
            val bmp = decoded[i]?.ambient ?: return@forEach
            val a = alphas[i]
            if (a > 0.005f) {
                // ContentScale.Crop 中心裁切 + FilterQuality.High 高质量双三次/三线性放大
                val srcRatio = bmp.width.toFloat() / max(1, bmp.height)
                val dstRatio = size.width / max(1f, size.height)
                val srcOffset: IntOffset
                val srcSize: IntSize
                if (srcRatio > dstRatio) {
                    val cropW = (bmp.height * dstRatio).roundToInt().coerceIn(1, bmp.width)
                    srcOffset = IntOffset((bmp.width - cropW) / 2, 0)
                    srcSize = IntSize(cropW, bmp.height)
                } else {
                    val cropH = (bmp.width / dstRatio).roundToInt().coerceIn(1, bmp.height)
                    srcOffset = IntOffset(0, (bmp.height - cropH) / 2)
                    srcSize = IntSize(bmp.width, cropH)
                }
                drawImage(
                    image = bmp,
                    srcOffset = srcOffset,
                    srcSize = srcSize,
                    dstSize = IntSize(dstW, dstH),
                    alpha = a,
                    filterQuality = FilterQuality.High
                )
            }
        }

        // S 曲线渐隐遮罩：竖向从截图高度 70% 处开始，到截图底边下方 160dp 归于 #101114
        if (horizontalFade) {
            val x0 = 0.42f
            val x1 = 0.74f
            val stops = mutableListOf(0f to posterBg.copy(alpha = 0.36f))
            for (k in sCurveT.indices) {
                val pos = x0 + (x1 - x0) * sCurveT[k]
                val a = 0.36f + 0.64f * sCurveV[k]
                stops += pos to posterBg.copy(alpha = a)
            }
            stops += 1f to posterBg
            drawRect(Brush.horizontalGradient(colorStops = stops.toTypedArray()))
        } else {
            val stagePx = with(density) { stageHeight.toPx() }
            val startStop = ((stagePx * 0.70f) / max(1f, size.height)).coerceIn(0f, 0.95f)
            val stops = mutableListOf(0f to posterBg.copy(alpha = 0.36f))
            for (k in sCurveT.indices) {
                val pos = startStop + (1f - startStop) * sCurveT[k]
                val a = 0.36f + 0.64f * sCurveV[k]
                stops += pos to posterBg.copy(alpha = a)
            }
            drawRect(Brush.verticalGradient(colorStops = stops.toTypedArray()))
        }

        // 叠一层屏幕分辨率静态噪点（~2% 不透明度），消除深紫氛围渐变的 8-bit 色带
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, ambientNoisePaint)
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
    landscapeSide: Boolean,
    motion: Boolean
) {
    val slide = slides[currentIndex]

    // 焦点动效时序：200ms 焦点原图淡入(180ms) + 白环 1.08->1(260ms) -> 280ms 标签淡入(160ms) -> 460ms 单次脉冲(600ms)
    val spotAlpha = remember(currentIndex) { Animatable(if (motion) 0f else 1f) }
    val ringScale = remember(currentIndex) { Animatable(if (motion) 1.08f else 1f) }
    val ringAlpha = remember(currentIndex) { Animatable(if (motion) 0f else 1f) }
    val tagAlpha = remember(currentIndex) { Animatable(if (motion) 0f else 1f) }
    val pulseProgress = remember(currentIndex) { Animatable(if (motion) 0f else 1f) }

    LaunchedEffect(currentIndex, motion) {
        if (!motion) {
            spotAlpha.snapTo(1f)
            ringScale.snapTo(1f)
            ringAlpha.snapTo(1f)
            tagAlpha.snapTo(1f)
            pulseProgress.snapTo(1f)
            return@LaunchedEffect
        }
        delay(200)
        launch { spotAlpha.animateTo(1f, tween(180, easing = posterEaseOut)) }
        launch { ringScale.animateTo(1f, tween(260, easing = posterEaseOut)) }
        launch { ringAlpha.animateTo(1f, tween(260, easing = posterEaseOut)) }
        delay(80)
        launch { tagAlpha.animateTo(1f, tween(160, easing = posterEaseOut)) }
        delay(180)
        pulseProgress.animateTo(1f, tween(600, easing = posterEaseOut))
    }

    val featherLeftStops = remember { sCurveMaskStops(transparentToOpaque = true) }
    val featherFadeOutStops = remember { sCurveMaskStops(transparentToOpaque = false) }

    // 外层不裁切，让靠近顶部的画中画脉冲环完整显示
    Box(Modifier.width(width).height(height)) {
        // 第 2a 层：底图整体压暗并做 S 曲线长羽化（左右 8%，底边 22%；手机横屏仅右边 18%）
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    if (landscapeSide) {
                        val fR = size.width * 0.18f
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colorStops = featherFadeOutStops,
                                startX = size.width - fR,
                                endX = size.width
                            ),
                            topLeft = Offset(size.width - fR, 0f),
                            size = Size(fR, size.height),
                            blendMode = BlendMode.DstIn
                        )
                    } else {
                        // 底边 22% S 曲线羽化
                        val fB = size.height * 0.22f
                        drawRect(
                            brush = Brush.verticalGradient(
                                colorStops = featherFadeOutStops,
                                startY = size.height - fB,
                                endY = size.height
                            ),
                            topLeft = Offset(0f, size.height - fB),
                            size = Size(size.width, fB),
                            blendMode = BlendMode.DstIn
                        )
                        if (!fullWidth) {
                            // 左右各 8% S 曲线羽化（满宽时不做）
                            val fLR = size.width * 0.08f
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colorStops = featherLeftStops,
                                    startX = 0f,
                                    endX = fLR
                                ),
                                topLeft = Offset.Zero,
                                size = Size(fLR, size.height),
                                blendMode = BlendMode.DstIn
                            )
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colorStops = featherFadeOutStops,
                                    startX = size.width - fLR,
                                    endX = size.width
                                ),
                                topLeft = Offset(size.width - fLR, 0f),
                                size = Size(fLR, size.height),
                                blendMode = BlendMode.DstIn
                            )
                        }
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
                        filterQuality = FilterQuality.High,
                        modifier = Modifier.fillMaxSize().alpha(alpha)
                    )
                }
            }
            // 底图整体压暗（常规页 36%，手机手势页 20%）
            Canvas(Modifier.fillMaxSize()) {
                drawRect(Color.Black.copy(alpha = slide.dimAlpha))
            }
        }

        // 第 2b 层：未压暗、未羽化的焦点原图裁切层，保护贴边焦点（底栏/搜索等）不被羽化冲淡
        val activeBmp = decoded[currentIndex]?.sharp
        if (activeBmp != null && slide.focuses.isNotEmpty() && spotAlpha.value > 0.005f) {
            Canvas(Modifier.fillMaxSize()) {
                val clip = Path().apply {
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
                clipPath(clip) {
                    drawImage(
                        image = activeBmp,
                        dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1)),
                        alpha = spotAlpha.value,
                        filterQuality = FilterQuality.High
                    )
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

            slide.focuses.filter { it.label.isNotEmpty() }.forEach { f ->
                val padPx = with(density) { 6.dp.toPx() }
                val gapPx = with(density) { 8.dp.toPx() }
                val rx = f.x * wPx - padPx
                val ry = f.y * hPx - padPx
                val rw = f.w * wPx + padPx * 2f
                val rh = f.h * hPx + padPx * 2f

                PosterTag(
                    label = f.label,
                    modifier = Modifier
                        .alpha(tagAlpha.value)
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                            val tw = placeable.width.toFloat()
                            val th = placeable.height.toFloat()
                            val (tx, ty) = when (f.tagSide) {
                                TagSide.Top -> (rx + rw / 2f - tw / 2f) to (ry - gapPx - th)
                                TagSide.Bottom -> (rx + rw / 2f - tw / 2f) to (ry + rh + gapPx)
                                TagSide.Left -> (rx - gapPx - tw) to (ry + rh / 2f - th / 2f)
                                TagSide.Right -> (rx + rw + gapPx) to (ry + gapPx)
                            }
                            val safeX = tx.coerceIn(gapPx, (wPx - tw - gapPx).coerceAtLeast(gapPx))
                            val safeY = ty.coerceIn(gapPx, (hPx - th - gapPx).coerceAtLeast(gapPx))
                            layout(placeable.width, placeable.height) {
                                placeable.placeRelative(safeX.roundToInt(), safeY.roundToInt())
                            }
                        }
                )
            }
        } else if (slide.zones.isNotEmpty()) {
            val gapPx = with(density) { 8.dp.toPx() }
            slide.zones.forEach { z ->
                PosterTag(
                    label = z.label,
                    axis = z.axis,
                    modifier = Modifier
                        .alpha(tagAlpha.value)
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                            val tw = placeable.width.toFloat()
                            val th = placeable.height.toFloat()
                            val safeX = (z.x * wPx - tw / 2f).coerceIn(gapPx, (wPx - tw - gapPx).coerceAtLeast(gapPx))
                            val safeY = (z.y * hPx - th / 2f).coerceIn(gapPx, (hPx - th - gapPx).coerceAtLeast(gapPx))
                            layout(placeable.width, placeable.height) {
                                placeable.placeRelative(safeX.roundToInt(), safeY.roundToInt())
                            }
                        }
                )
            }
        }
    }
}

@Composable
private fun PosterTag(label: String, axis: ZoneAxis? = null, modifier: Modifier) {
    Row(
        modifier
            .height(24.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (axis != null) {
            Canvas(Modifier.size(12.dp)) {
                val stroke = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val ink = Color(0xff111111)
                val cx = size.width / 2f
                val cy = size.height / 2f
                val m = size.width * 0.14f
                val head = size.width * 0.22f
                if (axis == ZoneAxis.Vertical) {
                    drawLine(ink, Offset(cx, m), Offset(cx, size.height - m), stroke.width, StrokeCap.Round)
                    val up = Path().apply {
                        moveTo(cx - head, m + head)
                        lineTo(cx, m)
                        lineTo(cx + head, m + head)
                    }
                    val down = Path().apply {
                        moveTo(cx - head, size.height - m - head)
                        lineTo(cx, size.height - m)
                        lineTo(cx + head, size.height - m - head)
                    }
                    drawPath(up, ink, style = stroke)
                    drawPath(down, ink, style = stroke)
                } else {
                    drawLine(ink, Offset(m, cy), Offset(size.width - m, cy), stroke.width, StrokeCap.Round)
                    val left = Path().apply {
                        moveTo(m + head, cy - head)
                        lineTo(m, cy)
                        lineTo(m + head, cy + head)
                    }
                    val right = Path().apply {
                        moveTo(size.width - m - head, cy - head)
                        lineTo(size.width - m, cy)
                        lineTo(size.width - m - head, cy + head)
                    }
                    drawPath(left, ink, style = stroke)
                    drawPath(right, ink, style = stroke)
                }
            }
        }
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
    var lastRefreshAt by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(liveTitles) {
        if (liveTitles > maxTitles) maxTitles = liveTitles
    }

    // 首部作品一入库就立刻切进正式首页，不再硬等 6 部或 15 秒；前台且未展开灵动岛时即时生效。
    LaunchedEffect(maxTitles, isActive, foreground, island.expanded) {
        if (maxTitles <= 0 || !foreground || island.expanded) return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (now - lastRefreshAt < 1_500L) return@LaunchedEffect
        lastRefreshAt = now
        onAutoRefresh()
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
            // 后台仍在扫描或导入时，始终保持平静顺畅的准备态，不把零星待核对项以错误形式抛到首页。
            val preparing = isActive || emptyKind == "importing"
            when {
                preparing -> {
                    val hasImport = maxTitles > 0 || island.tasks.any {
                        it.text("kind") == "import" && it.text("state") in setOf("running", "queued", "waiting")
                    }
                    val scanTask = island.tasks.firstOrNull { it.text("kind") == "scan" }
                    val recognizing = scanTask?.text("phase") == "recognizing" || (island.pipeline?.optInt("recognized", 0) ?: 0) > 0
                    val subtitle = when {
                        hasImport -> "首批影片与海报即将呈现"
                        recognizing -> "正在识别片源并准备首批海报…"
                        else -> "正在扫描片源目录，影片入库后会立即呈现"
                    }
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.4.dp, color = ink, trackColor = ink.copy(.18f))
                    Spacer(Modifier.height(16.dp))
                    Text("正在准备你的媒体库", fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, color = ink, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text(subtitle, fontSize = 14.sp, lineHeight = 22.sp, color = ink.copy(.72f), textAlign = TextAlign.Center)
                    Spacer(Modifier.height(24.dp))
                    OutlinedButton(onOpenDiscover, shape = CircleShape) {
                        Text("先去发现页逛逛", color = ink)
                    }
                }
                pendingIssues > 0 -> {
                    Glyph("sparkles", ink, Modifier.size(28.dp))
                    Spacer(Modifier.height(16.dp))
                    Text("有 $pendingIssues 个文件需要一起确认", fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, color = ink, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text("这些文件命名较特殊，打开 AI 导入助手即可批量匹配入库", fontSize = 14.sp, lineHeight = 22.sp, color = ink.copy(.72f), textAlign = TextAlign.Center)
                    Spacer(Modifier.height(24.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onOpenIsland, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = ink, contentColor = bg)) {
                            Text("打开 AI 导入助手", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(onOpenDiscover, shape = CircleShape) {
                            Text("去发现页逛逛", color = ink)
                        }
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
