package io.moviedb.standalone

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal data class ArtworkOrigin(val image: String, val bounds: Rect)

// Read coordinates on click, not on every scroll event.
@Composable
internal fun rememberArtworkClick(item: org.json.JSONObject, open: (String, ArtworkOrigin?) -> Unit):
    Pair<(LayoutCoordinates) -> Unit, () -> Unit> {
    val root = LocalRootPosition.current
    val coords = remember { mutableStateOf<LayoutCoordinates?>(null) }
    return Pair({ coords.value = it }, {
        val origin = coords.value?.takeIf { it.isAttached }?.let {
            val pos = it.positionInRoot() - root
            ArtworkOrigin(item.text("backdrop"), Rect(pos.x, pos.y, pos.x + it.size.width, pos.y + it.size.height))
        }
        open(item.text("detail_url"), origin)
    })
}

internal class TitleMotion(val origin: ArtworkOrigin?) {
    val entered = Animatable(0f)
    val skeletonOpacity = Animatable(0f)
    val moving by derivedStateOf { entered.value < 1f }
}

// Only the image is resized. Coil crops the original artwork at each aspect ratio.
internal fun Modifier.expandArtwork(from: Rect, height: Int, motion: TitleMotion) = layout { child, constraints ->
    val p = motion.entered.value
    val w = (from.width + (constraints.maxWidth - from.width) * p).roundToInt()
    val h = (from.height + (height - from.height) * p).roundToInt()
    val photo = child.measure(Constraints.fixed(w, h))
    layout(constraints.maxWidth, constraints.maxHeight) {
        photo.place((from.left * (1f - p)).roundToInt(), (from.top * (1f - p)).roundToInt())
    }
}

@Composable
internal fun motionEnabled() =
    rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor != 0f

internal fun Modifier.pressable(role: Role? = null, onClick: () -> Unit) = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .97f else 1f, tween(if (pressed) 80 else 130), label = "press")
    graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(source, LocalIndication.current, role = role, onClick = onClick)
}

// A cancelled system gesture must return to the current screen without popping its route.
@Composable
internal fun PageBackHandler(enabled: Boolean, island: TaskIslandController,
                             progress: Animatable<Float, AnimationVector1D>, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val animate = motionEnabled()
    PredictiveBackHandler(enabled && !island.expanded) { events ->
        try {
            events.collect { if (animate) progress.snapTo(it.progress) }
            onBack()
            progress.snapTo(0f)
        } catch (e: CancellationException) {
            scope.launch { progress.animateTo(0f, tween(150)) }
            throw e
        }
    }
}

// Keep the panel mounted until its exit ends. Reversals start at the current value.
@Composable
internal fun rememberPanelProgress(
    open: Boolean, island: Boolean, close: () -> Unit,
    progress: Animatable<Float, AnimationVector1D> = remember { Animatable(0f) }
): State<Float> {
    val scope = rememberCoroutineScope()
    val animate = motionEnabled()
    val stillOpen by rememberUpdatedState(open)
    PredictiveBackHandler(open) { events ->
        val start = progress.value
        try {
            events.collect { if (animate) progress.snapTo(start * (1f - it.progress * .82f)) }
            close()
        } catch (e: CancellationException) {
            if (stillOpen) scope.launch { progress.animateTo(1f, tween(150)) }
            throw e
        }
    }
    LaunchedEffect(open) {
        if (open) {
            progress.animateTo(1f, if (island) spring(.88f, 390f) else tween(200))
        } else if (progress.value != 0f) {
            // 反向或手势中途松开时只走剩余距离。
            val duration = (280 * progress.value.coerceIn(0f, 1f)).roundToInt().coerceAtLeast(80)
            progress.animateTo(0f, if (island) tween(duration, easing = CubicBezierEasing(.30f, .08f, .18f, 1f)) else tween(130))
        }
    }
    return progress.asState()
}

// 让 RenderNode 裁切已经排好的面板，轮廓与底栏、胶囊共用同一进度。
internal class IslandOutline(
    private val progress: Float, private val pill: IntSize, private val inset: Float
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val start = (1f - progress) * inset
        val w = (pill.width.takeIf { it > 0 }?.toFloat() ?: 88.dp.toPx()).coerceAtMost(size.width)
        val h = pill.height.takeIf { it > 0 }?.toFloat() ?: MovieLayout.circle.toPx()
        val r = h / 2 + (26.dp.toPx() - h / 2) * progress
        Outline.Rounded(RoundRect(start, 0f, start + w + (size.width - w) * progress,
            h + (size.height - h) * progress, CornerRadius(r)))
    }
}

// Animate only the new pane. Retaining the old composable would duplicate its effects.
internal fun Modifier.paneEntrance(page: Any, split: Boolean) = composed {
    val progress = remember(page) { Animatable(0f) }
    LaunchedEffect(progress) { progress.animateTo(1f, tween(if (split) 140 else 190)) }
    graphicsLayer {
        alpha = progress.value
        if (!split) translationX = 16.dp.toPx() * (1f - progress.value)
    }
}
