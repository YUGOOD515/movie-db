package io.moviedb.standalone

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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val DISCOVER_TABS = listOf("charts" to "剧集热度", "awards" to "权威获奖")

@Composable
internal fun DiscoverPage(
    initialPage: JSONObject,
    path: String,
    open: (String) -> Unit,
    back: (() -> Unit)?,
    toast: (String) -> Unit
) {
    val initialTab = remember(initialPage, path) {
        when {
            initialPage.text("discover_tab") == "awards" || path.startsWith("/tv/awards") -> "awards"
            else -> "charts"
        }
    }
    var activeTab by rememberSaveable(path) { mutableStateOf(initialTab) }
    var chartsPage by remember(path, initialPage) {
        mutableStateOf(if (initialTab == "charts") initialPage else null)
    }
    var awardsPage by remember(path, initialPage) {
        mutableStateOf(if (initialTab == "awards") initialPage else null)
    }
    var loadingTab by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun selectTab(next: String) {
        if (next == activeTab) return
        activeTab = next
        val cached = if (next == "awards") awardsPage else chartsPage
        if (cached != null) return
        scope.launch {
            loadingTab = true
            try {
                val route = if (next == "awards") "/tv/awards" else "/tv/charts"
                val loaded = withContext(Dispatchers.IO) {
                    JSONObject(nativeCall("browse", route).toString())
                }
                if (next == "awards") awardsPage = loaded else chartsPage = loaded
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                toast("加载失败，请重试")
            } finally {
                loadingTab = false
            }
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
            val inlineTabs = maxWidth >= 420.dp && LocalDensity.current.fontScale <= 1.25f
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
                        SegmentedTabs(DISCOVER_TABS, activeTab, ::selectTab)
                    }
                    Spacer(Modifier.weight(1f))
                    if (loadingTab) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    }
                }
                if (!inlineTabs) {
                    Box(Modifier.padding(horizontal = edge)) {
                        SegmentedTabs(DISCOVER_TABS, activeTab, ::selectTab)
                    }
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                "awards" -> {
                    val data = awardsPage
                    if (data == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        TvAwardsPage(data, open, back = null, toast = toast, showBack = false)
                    }
                }
                else -> {
                    val data = chartsPage
                    if (data == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        TvChartsPage(data, open, back = null, toast = toast, showHeader = false)
                    }
                }
            }
        }
    }
}
