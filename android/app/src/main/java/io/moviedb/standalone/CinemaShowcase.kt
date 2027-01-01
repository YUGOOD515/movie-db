package io.moviedb.standalone

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val ShowcaseDissolveEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val ShowcaseDriftEasing = CubicBezierEasing(0f, 0f, 0.58f, 1f)
private val ShowcaseGold = Color(0xFFF5C518)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun shuffledDeck(items: List<JSONObject>, avoidId: String? = null): List<JSONObject> {
    if (items.size <= 1) return items
    val deck = items.shuffled().toMutableList()
    if (avoidId != null && deck.first().text("title_id") == avoidId) {
        val swap = 1 + kotlin.random.Random.nextInt(deck.size - 1)
        val first = deck[0]
        deck[0] = deck[swap]
        deck[swap] = first
    }
    return deck
}

private data class ShowcaseSlide(
    val step: Int,
    val item: JSONObject,
    val driftIn: Boolean
)

/**
 * 全屏沉浸式海报墙：循环播放全库带横版背景图的作品，仅展示 Logo、星级与多平台评分；
 * 屏幕默认无任何交互控件，点击画面后才在右上角浮出磨砂退出按钮。
 */
@Composable
internal fun CinemaShowcaseOverlay(
    visible: Boolean,
    fallback: List<JSONObject>,
    onClose: () -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(380)),
        exit = fadeOut(tween(260))
    ) {
        CinemaShowcaseContent(fallback = fallback, onClose = onClose)
    }
}

@Composable
private fun CinemaShowcaseContent(
    fallback: List<JSONObject>,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val motion = motionEnabled()
    var exitVisible by remember { mutableStateOf(false) }

    BackHandler(enabled = true) { onClose() }

    // 沉浸式隐藏系统栏并保持屏幕常亮，退出时还原。
    DisposableEffect(context) {
        val activity = context.findActivity()
        val window = activity?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (window != null) {
            if (Build.VERSION.SDK_INT >= 30) {
                window.insetsController?.apply {
                    systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsets.Type.systemBars())
                }
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (window != null) {
                if (Build.VERSION.SDK_INT >= 30) {
                    window.insetsController?.show(WindowInsets.Type.systemBars())
                } else {
                    @Suppress("DEPRECATION")
                    window.decorView.systemUiVisibility = 0
                }
            }
        }
    }

    // 浮出的退出按钮在 3 秒无操作后自动淡出。
    LaunchedEffect(exitVisible) {
        if (!exitVisible) return@LaunchedEffect
        delay(3000)
        exitVisible = false
    }

    var allItems by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        allItems = try {
            withContext(Dispatchers.IO) {
                JSONObject(nativeCall("browse", "/showcase").toString()).rows("items")
            }.ifEmpty { fallback }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            fallback
        }
        loaded = true
    }

    var current by remember { mutableStateOf<ShowcaseSlide?>(null) }
    var previous by remember { mutableStateOf<ShowcaseSlide?>(null) }
    val dissolve = remember { Animatable(1f) }

    LaunchedEffect(loaded, allItems) {
        if (!loaded) return@LaunchedEffect
        if (allItems.isEmpty()) {
            onClose()
            return@LaunchedEffect
        }
        var deck = shuffledDeck(allItems)
        var cursor = 0
        var step = 0

        suspend fun preload(item: JSONObject) {
            val path = item.text("backdrop")
            if (!path.startsWith("images/") || ".." in path || '\\' in path) return
            val file = File(context.filesDir, "library/static/$path")
            if (!file.isFile) return
            try {
                context.imageLoader.execute(
                    ImageRequest.Builder(context).data(file).build()
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }

        val first = deck[cursor++]
        preload(first)
        current = ShowcaseSlide(step = step++, item = first, driftIn = false)
        dissolve.snapTo(1f)

        if (deck.size <= 1) return@LaunchedEffect

        while (true) {
            val nextIdx = if (cursor < deck.size) cursor else 0
            val peek = deck[nextIdx]
            preload(peek)
            delay(9500)
            if (cursor >= deck.size) {
                deck = shuffledDeck(allItems, avoidId = current?.item?.text("title_id"))
                cursor = 0
            }
            val next = deck[cursor++]
            preload(next)
            previous = current
            current = ShowcaseSlide(step = step++, item = next, driftIn = step % 2 == 1)
            if (motion) {
                dissolve.snapTo(0f)
                dissolve.animateTo(1f, tween(1350, easing = ShowcaseDissolveEasing))
            } else {
                dissolve.snapTo(1f)
            }
            previous = null
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures { exitVisible = !exitVisible }
            }
    ) {
        val wide = maxWidth >= MovieLayout.wide
        val hInset = if (wide) 52.dp else 24.dp
        val bInset = if (wide) 46.dp else 38.dp

        // 退场图垫在底层，进场图从 0 -> 1 溶解叠加，零黑底闪断。
        previous?.let { slide ->
            key("prev-${slide.step}") {
                ShowcaseBackdrop(slide = slide, alpha = 1f, motion = motion, wide = wide)
            }
        }
        current?.let { slide ->
            key("curr-${slide.step}") {
                ShowcaseBackdrop(slide = slide, alpha = dissolve.value, motion = motion, wide = wide)
            }
        }

        // 影院暗角与左下角渐变衬托，保证 Logo 与金星在任意明暗画面上都干净通透。
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                Brush.verticalGradient(
                    0f to Color.Black.copy(.14f),
                    .42f to Color.Transparent,
                    .76f to Color.Black.copy(.42f),
                    1f to Color.Black.copy(.82f)
                )
            )
            val rx = maxOf(size.width * .68f, 420.dp.toPx())
            drawCircle(
                brush = Brush.radialGradient(
                    0f to Color.Black.copy(.58f),
                    .58f to Color.Black.copy(.20f),
                    1f to Color.Transparent,
                    center = Offset(0f, size.height),
                    radius = rx
                ),
                radius = rx,
                center = Offset(0f, size.height)
            )
        }

        // 纯展示左下角元信息：仅 Logo（或片名）、五星级与多平台评分，无任何交互控件。
        current?.let { slide ->
            val metaAlpha = if (previous != null) ((dissolve.value - 0.18f) / 0.82f).coerceIn(0f, 1f) else 1f
            val metaShift = (1f - metaAlpha) * 14f
            ShowcaseMeta(
                item = slide.item,
                wide = wide,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = hInset, end = hInset, bottom = bInset)
                    .widthIn(max = if (wide) 560.dp else 400.dp)
                    .graphicsLayer {
                        alpha = metaAlpha
                        translationY = metaShift
                    }
            )
        }

        // 仅在点击画面后浮出的磨砂退出按钮。
        AnimatedVisibility(
            visible = exitVisible,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .topSafePadding()
                .padding(top = 18.dp, end = if (wide) 28.dp else 18.dp),
            enter = fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 0.92f),
            exit = fadeOut(tween(300)) + scaleOut(tween(300), targetScale = 0.94f)
        ) {
            Row(
                Modifier
                    .height(42.dp)
                    .clip(CircleShape)
                    .background(Color(0x94101014))
                    .border(1.dp, Color.White.copy(.18f), CircleShape)
                    .clickable(role = Role.Button, onClick = onClose)
                    .padding(start = 13.dp, end = 16.dp)
                    .semantics { contentDescription = "退出沉浸式海报墙" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Glyph("close", Color.White, Modifier.size(16.dp))
                Text(
                    "退出",
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun ShowcaseBackdrop(
    slide: ShowcaseSlide,
    alpha: Float,
    motion: Boolean,
    wide: Boolean
) {
    val drift = remember(slide.step) { Animatable(0f) }
    LaunchedEffect(slide.step, motion) {
        if (!motion) {
            drift.snapTo(1f)
            return@LaunchedEffect
        }
        drift.animateTo(1f, tween(18_000, easing = ShowcaseDriftEasing))
    }
    Artwork(
        path = slide.item.text("backdrop"),
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                this.alpha = alpha
                val p = if (motion) drift.value else 1f
                val scale = if (slide.driftIn) 1.03f + 0.09f * p else 1.12f - 0.09f * p
                val shiftX = if (slide.driftIn) (-0.008f + 0.020f * p) else (0.015f - 0.021f * p)
                transformOrigin = TransformOrigin(0.58f, 0.42f)
                scaleX = scale
                scaleY = scale
                translationX = shiftX * size.width
            },
        align = if (wide) androidx.compose.ui.BiasAlignment(0f, -.45f) else Alignment.Center
    )
}

@Composable
private fun ShowcaseMeta(
    item: JSONObject,
    wide: Boolean,
    modifier: Modifier = Modifier
) {
    val title = item.text("title")
    val logo = item.text("logo")
    val stars = item.optDouble("stars", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }?.toFloat()
        ?: item.optDouble("rating", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }?.let {
            (kotlin.math.round(it) / 2.0).toFloat().coerceIn(0.5f, 5f)
        }
    val ratings = remember(item) { item.rows("ratings") }
    val fallbackRating = item.optDouble("rating", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (logo.isNotBlank()) {
            Artwork(
                path = logo,
                modifier = Modifier
                    .widthIn(max = if (wide) 360.dp else 280.dp)
                    .fillMaxWidth()
                    .height(if (wide) 104.dp else 76.dp)
                    .semantics { contentDescription = title },
                logo = true,
                align = Alignment.CenterStart
            )
        } else {
            Text(
                title,
                color = Color.White,
                fontSize = if (wide) 40.sp else 28.sp,
                lineHeight = if (wide) 44.sp else 32.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (stars != null || ratings.isNotEmpty() || fallbackRating != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                if (stars != null) {
                    ShowcaseStarRow(stars = stars, starSize = if (wide) 18.dp else 15.dp)
                }
                if (ratings.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        ratings.forEach { rating ->
                            ShowcaseRatingItem(rating = rating, iconHeight = if (wide) 16.dp else 14.dp)
                        }
                    }
                } else if (fallbackRating != null) {
                    Text(
                        String.format(java.util.Locale.US, "%.1f", fallbackRating),
                        color = Color.White.copy(.94f),
                        style = (if (wide) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium).tabular,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun ShowcaseStarRow(stars: Float, starSize: Dp) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier.semantics { contentDescription = "$stars 星" }
    ) {
        for (i in 1..5) {
            val fill = (stars - (i - 1)).coerceIn(0f, 1f)
            Canvas(Modifier.size(starSize)) {
                val path = starPath(size.width, size.height)
                drawPath(path, Color.White.copy(alpha = 0.22f))
                if (fill >= 0.99f) {
                    drawPath(path, ShowcaseGold)
                } else if (fill >= 0.25f) {
                    clipRect(right = size.width * 0.5f) {
                        drawPath(path, ShowcaseGold)
                    }
                }
            }
        }
    }
}

private fun starPath(width: Float, height: Float): Path {
    val cx = width / 2f
    val cy = height / 2f
    val outer = minOf(width, height) * 0.48f
    val inner = outer * 0.42f
    val path = Path()
    for (i in 0 until 10) {
        val radius = if (i % 2 == 0) outer else inner
        val angle = (-90.0 + i * 36.0) * PI / 180.0
        val x = cx + (radius * cos(angle)).toFloat()
        val y = cy + (radius * sin(angle)).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}

@Composable
private fun ShowcaseRatingItem(rating: JSONObject, iconHeight: Dp) {
    val context = LocalContext.current
    val icon = rating.text("icon")
    val request = remember(icon, context) {
        ImageRequest.Builder(context).data(File(context.filesDir, "backend/static/$icon")).apply {
            if (icon.endsWith(".svg")) decoderFactory(SvgDecoder.Factory())
        }.build()
    }
    val width = when (rating.text("key")) {
        "imdb", "letterboxd" -> iconHeight * 2
        else -> iconHeight
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (icon.isNotBlank()) {
            AsyncImage(request, rating.text("name"), Modifier.size(width, iconHeight))
        }
        Text(
            rating.text("score"),
            color = Color.White.copy(.94f),
            style = MaterialTheme.typography.bodyMedium.tabular,
            fontWeight = FontWeight.SemiBold
        )
    }
}
