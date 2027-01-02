package io.moviedb.standalone

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

// 只延迟占位，不阻塞查询。离开页面或数据到达时立即取消计时和淡入。
@Composable
internal fun DelayedSkeleton(
    modifier: Modifier = Modifier,
    waiting: Boolean = true,
    opacity: Animatable<Float, AnimationVector1D> = remember { Animatable(0f) },
    content: @Composable () -> Unit
) {
    if (waiting) LaunchedEffect(opacity) {
        delay(1_000)
        opacity.animateTo(1f, tween(180))
    }
    val visible by remember(opacity) { derivedStateOf { opacity.value > 0f } }
    if (visible) Box(modifier.graphicsLayer { alpha = opacity.value }) { content() }
}

// 一个区域共用一次明暗变化，读屏也只播报一次。已有内容刷新时保留原页面。
@Composable
internal fun Modifier.loadingPlaceholder(): Modifier {
    val region = semantics { contentDescription = "正在加载" }
    if (!motionEnabled() || !LocalPageActive.current) return region
    val pulse = rememberInfiniteTransition(label = "加载占位").animateFloat(
        .65f, 1f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "明暗"
    )
    return region.graphicsLayer { alpha = pulse.value }
}

@Composable
internal fun Placeholder(modifier: Modifier) {
    Spacer(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.small))
}

@Composable
private fun CaptionSkeleton(modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Placeholder(Modifier.fillMaxWidth(.72f).height(13.dp))
        Placeholder(Modifier.fillMaxWidth(.43f).height(10.dp))
    }
}

@Composable
internal fun PosterSkeleton(modifier: Modifier = Modifier, ratio: Float = 2f / 3f) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Placeholder(Modifier.fillMaxWidth().aspectRatio(ratio))
        CaptionSkeleton(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun HomeSkeleton() {
    val edge = LocalPageEdge.current
    BoxWithConstraints(Modifier.fillMaxSize().loadingPlaceholder()) {
        val width = MovieLayout.homePosterWidth(maxWidth)
        val hero = if (maxWidth >= MovieLayout.wide) minOf(maxWidth * .7f, maxHeight * .53f) else maxHeight * .67f
        LazyColumn(userScrollEnabled = false) {
            item { Placeholder(Modifier.fillMaxWidth().height(hero)) }
            repeat(2) {
                item { Placeholder(Modifier.padding(edge, 14.dp).size(94.dp, 16.dp)) }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = edge), userScrollEnabled = false,
                        horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)) {
                        items(12) { PosterSkeleton(Modifier.width(width)) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DiscoverSkeleton(awards: Boolean) {
    val edge = LocalPageEdge.current
    BoxWithConstraints(Modifier.fillMaxSize().loadingPlaceholder(), contentAlignment = Alignment.TopCenter) {
        val wide = if (awards) maxWidth >= 700.dp else maxWidth >= 740.dp && LocalDensity.current.fontScale <= 1.3f
        val columns = when {
            !awards -> if (wide) 6 else if (maxWidth >= 480.dp) 3 else 2
            maxWidth >= 960.dp -> 6
            maxWidth >= 640.dp -> 4
            maxWidth >= 340.dp -> 3
            else -> 2
        }
        val gap = if (awards) { if (maxWidth >= 900.dp) 18.dp else 12.dp }
            else if (maxWidth >= 992.dp) 20.dp else 14.dp
        LazyVerticalGrid(GridCells.Fixed(columns), Modifier.widthIn(max = 1320.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = edge), userScrollEnabled = false,
            horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Row(Modifier.height(44.dp), horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        repeat(5) { Placeholder(Modifier.size(44.dp, 14.dp)) }
                    }
                    if (awards) {
                        Row(Modifier.padding(top = 8.dp, bottom = 28.dp - gap), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Placeholder(Modifier.size(if (wide) 68.dp else 56.dp))
                            Box(Modifier.weight(1f)) { CaptionSkeleton(Modifier.widthIn(max = 248.dp).fillMaxWidth()) }
                            if (wide) Placeholder(Modifier.size(164.dp, 14.dp))
                        }
                        if (!wide) Placeholder(Modifier.padding(vertical = 16.dp).size(164.dp, 14.dp))
                    } else {
                        if (!wide) Placeholder(Modifier.padding(vertical = 8.dp).size(176.dp, 32.dp))
                        Placeholder(Modifier.padding(vertical = 8.dp).size(220.dp, 12.dp))
                    }
                }
            }
            items(3, span = { GridItemSpan(if (wide) columns / 3 else maxLineSpan) }) {
                if (awards) PosterSkeleton(ratio = 16f / 9f)
                else Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    Placeholder(Modifier.fillMaxWidth(.85f).aspectRatio(16f / 9f))
                }
            }
            if (awards) item(span = { GridItemSpan(maxLineSpan) }) {
                Box { Placeholder(Modifier.padding(top = 18.dp).size(82.dp, 18.dp)) }
            }
            items(columns * 2) { PosterSkeleton() }
        }
    }
}

@Composable
internal fun LoadingRows(modifier: Modifier, posters: Boolean) {
    LazyColumn(modifier.loadingPlaceholder(), userScrollEnabled = false, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(if (posters) 4 else 7) {
            Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (posters) Placeholder(Modifier.size(44.dp, 66.dp))
                CaptionSkeleton(Modifier.widthIn(max = 320.dp).fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun ManagementSkeleton(path: String, back: () -> Unit) {
    if (path == "/media") return LibrarySkeleton(path, back)
    val title = when (path) {
        "/settings" -> "设置"
        "/tasks" -> "任务中心"
        SETUP -> "MovieDB"
        else -> "片源与网盘"
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = MovieLayout.panelWidth).then(if (path == SETUP) Modifier.topSafePadding() else Modifier)) {
            PageHeader(title, back = if (path == SETUP || isTab(path)) null else back)
            DelayedSkeleton { LoadingRows(Modifier.padding(horizontal = LocalPageEdge.current), posters = false) }
        }
    }
}

@Composable
internal fun LibrarySkeleton(path: String, back: () -> Unit) {
    val edge = LocalPageEdge.current
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (path.startsWith("/title/")) {
            Column(Modifier.fillMaxSize().loadingPlaceholder()) {
                Placeholder(Modifier.fillMaxWidth().fillMaxHeight(.57f))
                CaptionSkeleton(Modifier.padding(edge).fillMaxWidth())
            }
        } else {
            val editor = path == "/media"
            val columns = when {
                editor -> GridCells.Fixed(when {
                    maxWidth >= 1240.dp -> 4
                    maxWidth >= 900.dp -> 3
                    maxWidth >= 336.dp -> 2
                    else -> 1
                })
                maxWidth >= MovieLayout.wide -> GridCells.Adaptive(110.dp)
                else -> GridCells.Fixed(if (maxWidth < 324.dp) 2 else 3)
            }
            val title = when {
                editor -> "个性化"
                path == "/favorites" || path.startsWith("/collection/") -> "收藏"
                else -> "分类"
            }
            Column {
                PageHeader(title, if (isTab(path)) null else back)
                DelayedSkeleton {
                    LazyVerticalGrid(columns, Modifier.fillMaxSize().loadingPlaceholder(),
                        contentPadding = PaddingValues(horizontal = edge), userScrollEnabled = false,
                        horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap),
                        verticalArrangement = Arrangement.spacedBy(MovieLayout.gap)) {
                        items(36) { PosterSkeleton(ratio = if (editor) 16f / 9f else 2f / 3f) }
                    }
                }
            }
        }
    }
}
