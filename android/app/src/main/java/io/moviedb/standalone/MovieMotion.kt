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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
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
internal fun rememberBackProgress(enabled: Boolean, onBack: () -> Unit): State<Float> {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val animate = motionEnabled()
    PredictiveBackHandler(enabled) { events ->
        try {
            events.collect { if (animate) progress.snapTo(it.progress) }
            onBack()
            progress.snapTo(0f)
        } catch (e: CancellationException) {
            scope.launch { progress.animateTo(0f, tween(150)) }
            throw e
        }
    }
    return progress.asState()
}

// Keep the panel mounted until its exit ends. Reversals start at the current value.
@Composable
internal fun rememberPanelProgress(open: Boolean, island: Boolean, close: () -> Unit): State<Float> {
    val progress = remember { Animatable(0f) }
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
        if (open) progress.animateTo(1f, if (island) spring(.82f, 430f) else tween(200))
        else if (progress.value != 0f) progress.animateTo(0f, tween(if (island) 180 else 130))
    }
    return progress.asState()
}

// Clip the already measured glass rather than reflowing the task list on every frame.
internal fun Modifier.islandReveal(progress: State<Float>, pill: IntSize, offset: Float) = drawWithContent {
    val p = progress.value.coerceIn(0f, 1f)
    if (p == 1f) {
        drawContent()
    } else {
        val start = (1f - p) * offset
        val w = (pill.width.takeIf { it > 0 }?.toFloat() ?: 88.dp.toPx()).coerceAtMost(size.width)
        val h = MovieLayout.circle.toPx()
        val r = h / 2 + (26.dp.toPx() - h / 2) * p
        val path = Path().apply {
            addRoundRect(RoundRect(start, 0f, start + w + (size.width - w) * p,
                h + (size.height - h) * p, CornerRadius(r)))
        }
        clipPath(path) { this@drawWithContent.drawContent() }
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
