package io.moviedb.standalone

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val DISCOVER_TABS = listOf("charts" to "剧集热度", "awards" to "权威获奖", "picks" to "为你推荐")

@Composable
internal fun DiscoverPage(
    path: String,
    revision: Int,
    open: (String) -> Unit,
    back: (() -> Unit)?,
    toast: (String) -> Unit
) {
    val initialTab = remember(path) {
        if (Uri.parse(path).getQueryParameter("tab") == "picks") "picks"
        else if (path.startsWith("/tv/awards") || Uri.parse(path).getQueryParameter("tab")?.trim().equals("awards", true))
            "awards" else "charts"
    }
    var activeTab by rememberSaveable(path) { mutableStateOf(initialTab) }
    val pages = remember(path) { mutableStateMapOf<String, JSONObject>() }
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember(activeTab, retry) { mutableStateOf(false) }
    val tab = activeTab
    val data = pages[tab]
    // 回到发现页后刷新库内状态。页内切换复用已加载的数据，慢请求不会覆盖另一个标签。
    val loaded = remember(path, revision, LocalPageActive.current) { mutableSetOf<String>() }
    ActivePageEffect(tab, revision, retry) {
        if (tab == "picks" || tab in loaded) return@ActivePageEffect
        failed = false
        val route = if (tab == initialTab) path else "/tv/$tab"
        try {
            pages[tab] = withContext(Dispatchers.IO) {
                JSONObject(nativeCall("browse", route).toString())
            }
            loaded.add(tab)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (data == null) failed = true else toast("更新失败，已保留上次内容")
        }
    }

    val edge = LocalPageEdge.current
    val inset = MovieLayout.touchInset
    val slot = LocalIslandSlot.current

    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .padding(vertical = MovieLayout.headerInset)
        ) {
            val inlineTabs = maxWidth >= 520.dp && LocalDensity.current.fontScale <= 1.25f
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MovieLayout.headerHeight)
                        .padding(start = if (back != null) edge - inset else edge, end = edge),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)
                ) {
                    if (slot == IslandSlot.Leading) Spacer(Modifier.width(MovieLayout.islandSlot))
                    if (back != null) {
                        CircleAction("back", "返回", onClick = back)
                        if (slot == IslandSlot.AfterBack) Spacer(Modifier.width(MovieLayout.islandSlot))
                    }
                    Text(
                        "发现",
                        style = if (back == null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (inlineTabs) {
                        SegmentedTabs(DISCOVER_TABS, activeTab, { activeTab = it })
                    }
                }
                if (!inlineTabs) {
                    Box(Modifier.padding(horizontal = edge)) {
                        SegmentedTabs(DISCOVER_TABS, activeTab, { activeTab = it })
                    }
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                tab == "picks" -> PicksPage(open, toast)
                failed -> Button({ retry++ }, Modifier.align(Alignment.Center)) { Text("加载失败，重试") }
                data == null -> if (LocalPageActive.current) key(tab) {
                    DelayedSkeleton { DiscoverSkeleton(tab == "awards") }
                }
                tab == "awards" -> TvAwardsPage(data, open, back = null, toast = toast, showBack = false)
                else -> TvChartsPage(data, open, back = null, toast = toast, showHeader = false)
            }
        }
    }
}
