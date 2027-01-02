package io.moviedb.standalone

import android.widget.Toast
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.chaquo.python.Python
import kotlinx.coroutines.*
import org.json.JSONObject

internal val LocalPageActive = compositionLocalOf { true }

// 把可见性读取限于副作用，切换标签时不用重组整个列表。
@Composable
internal fun ActivePageEffect(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    if (LocalPageActive.current) LaunchedEffect(*keys, block = block)
}

internal const val HOME = "/"
internal const val DISCOVER = "/discover"
internal const val SOURCES = "/media/sources"
internal const val SETUP = "/setup"
internal fun isTab(path: String) = path in mainTabs || path.startsWith("/collection/")
private fun isLibrary(path: String) = path.startsWith("/collection/") || path.startsWith("/shelves/") ||
    path == DISCOVER || path.startsWith("/discover") ||
    path.startsWith("/tv/charts") || path.startsWith("/tv/awards") ||
    path in listOf("/catalog", "/favorites")

private class Navigation(start: String) {
    var current by mutableStateOf(start)
    private val history = mutableListOf<String>()
    val visitedTabs = mainTabs.filterTo(linkedSetOf()) { it == start }
    val previous get() = history.lastOrNull() ?: HOME
    var artwork: ArtworkOrigin? = null
        private set
    fun open(path: String, origin: ArtworkOrigin? = null) {
        if (path == current) return
        if (path == SETUP) visitedTabs.clear()
        if (path in mainTabs) visitedTabs.add(path)
        artwork = origin
        if (isTab(path) || path == SETUP) history.clear() else history.add(current)
        current = path
    }
    fun back() {
        artwork = null
        current = history.removeLastOrNull() ?: HOME
    }
}

internal suspend fun nativeCall(method: String, vararg args: Any) = withContext(Dispatchers.IO) {
    Python.getInstance().getModule("native_library").callAttr(method, *args)
}

@Composable
internal fun NativeApp(host: MainActivity, service: LocalService, start: String) {
    val pages = remember { Navigation(start) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val focus = LocalFocusManager.current
    var lastPayload by remember { mutableStateOf("") }
    var home by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf(false) }
    var refreshing by remember { mutableIntStateOf(0) }
    var cloudRevision by remember { mutableIntStateOf(0) }
    var themeMode by remember { mutableStateOf("system") }
    var themeLoaded by remember { mutableStateOf(false) }
    var pillSize by remember { mutableStateOf(IntSize.Zero) }
    var searchOpen by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    val libraryState = rememberSaveableStateHolder()
    var foreground by remember { mutableStateOf(true) }
    val path = pages.current
    var sourceEditor by remember { mutableStateOf(false) }
    var settingsSection by remember { mutableStateOf("") }
    val toast = { text: String -> Toast.makeText(host, text, Toast.LENGTH_SHORT).show() }
    val island = remember(service, scope) {
        TaskIslandController(service, scope, toast) { refreshing++ }
    }

    val systemDark = isSystemInDarkTheme()
    val light = path != SETUP && when (themeMode) {
        "light" -> true
        "dark" -> false
        else -> !systemDark
    }

    val updateTheme: (String) -> Unit = { mode ->
        val normalized = if (mode in setOf("system", "light", "dark")) mode else "system"
        themeMode = normalized
        scope.launch {
            runCatching { nativeCall("set_theme", normalized) }
                .onFailure { toast("外观未能保存") }
        }
    }

    DisposableEffect(host) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { foreground = true; refreshing++ }
                Lifecycle.Event.ON_PAUSE -> foreground = false
                else -> Unit
            }
        }
        host.lifecycle.addObserver(observer)
        onDispose { host.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(host, service) {
        for (auth in host.cloudReturns) {
            try {
                if (auth == null) {
                    if (!service.request("/cloud/login/resume", JSONObject()).optBoolean("completed")) continue
                } else {
                    service.request("/cloud/login/finish", json("code" to auth.code, "state" to auth.state))
                }
                toast("云服务登录成功")
                cloudRevision++
                refreshing++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ServiceError) toast(e.message.orEmpty())
                else if (auth != null) toast("云服务绑定失败，请重试或手动输入配对码")
            }
        }
    }

    // The player may finish writing its final position after the Activity resumes.
    LaunchedEffect(refreshing, path == HOME, foreground, host.playbackRevision.intValue) {
        if (!foreground || (path != HOME && home != null && !home!!.optBoolean("setup"))) return@LaunchedEffect
        // 引导结束会重查首页，期间无需重复查询，也避免旧数据覆盖完成状态。
        if (home?.optBoolean("show_guide") == true) return@LaunchedEffect
        try {
            val payload = nativeCall("home").toString()
            if (payload == lastPayload) {
                error = false
                return@LaunchedEffect
            }
            val data = withContext(Dispatchers.Default) { JSONObject(payload) }
            if (!themeLoaded) {
                val saved = data.text("theme")
                themeMode = if (saved in setOf("system", "light", "dark")) saved else "system"
                themeLoaded = true
            }
            if (data.optBoolean("setup") && path == HOME) pages.open(SETUP)
            home = data
            lastPayload = payload
            error = false
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            error = true
            android.util.Log.e("MovieDB", "读取原生媒体库失败", e)
        }
    }

    val ready = home?.optBoolean("setup") == false
    val showGuide = ready && path == HOME && home?.optBoolean("show_guide") == true
    LaunchedEffect(ready, foreground) {
        if (!ready || !foreground) return@LaunchedEffect
        while (isActive) {
            island.pollOnce()
            val fast = island.active || island.expanded || island.hasActivity()
            // 最后一张横图可能在任务刚结束时发布，空闲轮询也要接收更新。
            repeat(if (fast) 5 else 1) {
                if (runCatching { nativeCall("consume_poster_update").toBoolean() }.getOrDefault(false)) {
                    refreshing++
                }
                delay(if (fast) 500L else 12000L)
            }
        }
    }

    val play: (String) -> Unit = { target ->
        if (!playing) {
            playing = true
            scope.launch {
                try {
                    if (!nativeCall("play", target).toBoolean()) toast("找不到可播放的文件")
                } catch (e: Exception) {
                    if (e !is CancellationException) toast("无法播放，请检查片源和网盘连接")
                } finally { playing = false }
            }
        }
    }

    val back = remember { Animatable(0f) }
    var showcaseOpen by remember { mutableStateOf(false) }
    PageBackHandler(path != SETUP && path != HOME && !searchOpen && !showcaseOpen, island, back, pages::back)
    val title = remember(path) { if (path.startsWith("/title/")) TitleMotion(pages.artwork) else null }

    MovieTheme(light) {
        val background = MaterialTheme.colorScheme.background
        val imageHeader = path.startsWith("/title/") || (path == HOME && !showGuide && (home?.optJSONArray("featured")?.length() ?: 0) > 0)

        LaunchedEffect(light, imageHeader, showcaseOpen, showGuide) {
            val window = host.window
            window.decorView.setBackgroundColor(if (showGuide) android.graphics.Color.parseColor("#101114") else background.toArgb())
            @Suppress("DEPRECATION")
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            WindowCompat.getInsetsController(window, window.decorView).apply {
                if (showGuide) {
                    systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(androidx.core.view.WindowInsetsCompat.Type.statusBars())
                } else if (!showcaseOpen) {
                    show(androidx.core.view.WindowInsetsCompat.Type.statusBars())
                }
                isAppearanceLightStatusBars = light && !imageHeader && !showcaseOpen && !showGuide
                isAppearanceLightNavigationBars = light && !showcaseOpen && !showGuide
            }
        }

        val density = LocalDensity.current
        val safe = WindowInsets.safeDrawing.asPaddingValues()
        val keyboard = WindowInsets.ime.getBottom(density) > 0
        val systemBottom = safe.calculateBottomPadding()
        val top = safe.calculateTopPadding()
        var rootPos by remember { mutableStateOf(Offset.Zero) }

        Box(Modifier.fillMaxSize().background(background)) {
            BoxWithConstraints(
                Modifier.fillMaxSize()
                    .background(background)
                    .then(if (showcaseOpen) Modifier.clearAndSetSemantics {} else Modifier)
                    .onGloballyPositioned { rootPos = it.positionInRoot() }
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            ) {
            val wide = maxWidth >= MovieLayout.wide
            val short = maxHeight < 480.dp
            val isPrimaryTab = ready && isTab(path) && !sourceEditor && !showGuide
            val navigation = isPrimaryTab
            val hasSearchFab = navigation && wide
            val dockHeight = if (wide || short) 56.dp else 62.dp
            val dockBottom = maxOf(systemBottom, if (short) 6.dp else 20.dp)
            val bottom = if (navigation && !keyboard) dockBottom + dockHeight else systemBottom
            // 详情查询及入场期间，来源页沿用原来的底栏留白，避免首页末尾的卡片跳位。
            val detailSource = if (title != null) pages.previous else null
            val sourceBottom = if (detailSource != null && isTab(detailSource)) dockBottom + dockHeight else bottom
            // Decide columns before the keyboard changes the usable list height.
            val split = maxWidth >= MovieLayout.splitWidth && maxHeight - top >= MovieLayout.splitHeight
            // Keep tablet forms above the keyboard. The floating dock only needs scrollable end padding.
            val insetForKeyboard = keyboard && isPrimaryTab && path != HOME && wide && !short
            val layer = if (ready && android.os.Build.VERSION.SDK_INT >= 31)
                rememberGraphicsLayer() else null
            val edge = if (wide) MovieLayout.wideEdge else MovieLayout.compactEdge
            val islandVisible = isPrimaryTab || island.hasActivity() || island.pendingIssues > 0 || island.moment != null
            val islandSlot = when {
                !ready || imageHeader || path == HOME || !islandVisible -> IslandSlot.None
                isPrimaryTab -> IslandSlot.Leading
                else -> IslandSlot.AfterBack
            }

            val open: (String) -> Unit = { route ->
                if (route == "/tasks") {
                    island.openPanel()
                } else if (route == "/settings/sources" || route == "/settings/cloud") {
                    island.closePanel()
                    searchOpen = false
                    settingsSection = route.substringAfterLast("/")
                    focus.clearFocus()
                    pages.open("/settings")
                } else {
                    island.closePanel()
                    searchOpen = false
                    if (route != pages.current) focus.clearFocus()
                    if (route == HOME && pages.current == HOME) scope.launch { scroll.animateScrollTo(0) }
                    else pages.open(route)
                }
            }
            val openSearch: () -> Unit = {
                island.closePanel()
                searchOpen = true
            }
            val contentWidth = maxWidth
            val contentHeight = maxHeight

            CompositionLocalProvider(
                LocalListBottom provides (if (insetForKeyboard) 0.dp else bottom),
                LocalPageEdge provides edge,
                LocalIslandSlot provides islandSlot,
                LocalRootPosition provides rootPos,
                LocalRecService provides service
            ) {
                Box(Modifier.fillMaxSize().drawWithContent {
                    if (layer == null) drawContent() else {
                        layer.record { this@drawWithContent.drawContent() }
                        drawLayer(layer)
                    }
                }.background(background)) {
                    // Retain the measured home, including pager, rail positions and decoded artwork.
                    val library = home
                    if (ready && library != null && !library.optBoolean("empty_library") && !showGuide && !error) {
                        val homeInput = if (path == HOME) Modifier else Modifier.clearAndSetSemantics {}
                        Box(homeInput.tabLayer {
                            pages.current == HOME || (pages.previous == HOME && (back.value > 0f || title?.moving == true))
                        }) {
                            val motion = motionEnabled()
                            LibraryHome(
                                home = library,
                                scroll = scroll,
                                width = contentWidth,
                                height = contentHeight,
                                bottom = sourceBottom,
                                autoPlay = { motion && foreground && pages.current == HOME && !island.expanded && !searchOpen && !showcaseOpen && !playing },
                                service = service,
                                open = open,
                                play = play,
                                toast = toast,
                                openArtwork = pages::open,
                                onSearch = openSearch,
                                onRefresh = { refreshing++ },
                                onOpenIsland = { island.openPanel() },
                                onOpenShowcase = {
                                    island.closePanel()
                                    searchOpen = false
                                    showcaseOpen = true
                                }
                            )
                        }
                    }
                    val screen = Modifier.fillMaxSize().graphicsLayer {
                        val p = back.value
                        scaleX = 1f - p * (if (wide) .035f else .07f)
                        scaleY = scaleX
                        // Keep type legible over the previous screen during a partial back swipe.
                        shadowElevation = 14.dp.toPx() * p
                        clip = p > 0f
                        if (clip) shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp * p)
                    }
                    if (path == HOME) {
                        when {
                            error -> Button({ refreshing++ }, Modifier.align(Alignment.Center)) { Text("读取失败，重试") }
                            !ready -> {
                                // 延续启动画面的文字，短查询不插入整页骨架。
                                Text("正在打开 MovieDB…", Modifier.align(Alignment.Center))
                                DelayedSkeleton(Modifier.fillMaxSize().background(background)) { HomeSkeleton() }
                            }
                            ready && !showGuide && home!!.optBoolean("empty_library") -> EmptyFallbackHome(
                                home = home!!,
                                island = island,
                                foreground = foreground,
                                onAutoRefresh = { refreshing++ },
                                onOpenSources = { open("/settings/sources") },
                                onOpenDiscover = { open(DISCOVER) },
                                onOpenIsland = { island.openPanel() }
                            )
                            else -> Unit
                        }
                    } else if (title != null) {
                        // Reopening a title must resolve the latest watched episode, not a stale selection.
                        // Prevent taps reaching the retained homepage between detail controls.
                        Box(screen.zIndex(1f).pointerInput(Unit) {}) {
                            key(path) {
                                var editing by remember { mutableStateOf<JSONObject?>(null) }
                                var artworkRevision by remember { mutableIntStateOf(0) }
                                val detailScope = rememberCoroutineScope()
                                val actions = remember {
                                    Actions(service, detailScope, open, pages::back, toast) { artworkRevision++ }
                                }
                                LibraryPage(path, host.playbackRevision.intValue + artworkRevision, open, pages::back, play, toast, title) { id ->
                                    actions.run {
                                        val entries = withContext(Dispatchers.IO) {
                                            JSONObject(nativeCall("management", "/media", id).toString()).rows("media_items")
                                        }
                                        editing = entries.first { it.text("media_id") == id }
                                    }
                                }
                                editing?.let { ArtworkDialog(it, actions, host, fromDetail = true) { editing = null } }
                            }
                        }
                    }

                    // 保留访问过的主标签和详情来源页。来源页只在转场时可见，不接收输入。
                    val routes = when {
                        detailSource != null && isLibrary(detailSource) -> pages.visitedTabs + detailSource
                        path in mainTabs || title != null -> pages.visitedTabs
                        else -> pages.visitedTabs + path
                    }
                    // 网盘登录和编辑有独立的生命周期，离开时仍按原逻辑释放。
                    val retained = if (sourceEditor && path != SOURCES && path != "/settings") routes - SOURCES else routes
                    for (route in retained) if (route != HOME) key(route) {
                        val active = path == route
                        val slot = if (route in mainTabs && !active) (if (islandVisible) IslandSlot.Leading else IslandSlot.None) else islandSlot
                        val input = if (active) Modifier else Modifier.clearAndSetSemantics {}
                        Box(input.tabLayer {
                            active || (route == detailSource && (title?.moving == true || back.value > 0f))
                        }.then(screen).background(background)
                            .padding(top = if (route == SETUP) 0.dp else top, bottom = if (insetForKeyboard) systemBottom else 0.dp)) {
                            CompositionLocalProvider(LocalPageActive provides active, LocalIslandSlot provides slot,
                                LocalListBottom provides if (route == detailSource) sourceBottom else LocalListBottom.current) {
                                libraryState.SaveableStateProvider(route) {
                                    if (isLibrary(route)) {
                                        Box(if (isTab(route)) Modifier else Modifier.paneEntrance(route, false)) {
                                            LibraryPage(route, host.playbackRevision.intValue, open, pages::back, play, toast)
                                        }
                                    } else {
                                        Management(
                                            path = route,
                                            service = service,
                                            host = host,
                                            open = open,
                                            back = pages::back,
                                            toast = toast,
                                            split = split,
                                            onSourceEditor = { if (pages.current == route) sourceEditor = it },
                                            themeMode = themeMode,
                                            onThemeChange = updateTheme,
                                            changed = { refreshing++ },
                                            externalRevision = cloudRevision,
                                            initialSection = if (route == "/settings") settingsSection else "",
                                            onSectionConsumed = { if (route == "/settings") settingsSection = "" }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // System icons stay readable over artwork even while the list scrolls.
                if (imageHeader) {
                    Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(top + 28.dp)
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(.48f), Color.Transparent))))
                }
                if (systemBottom > 0.dp && !keyboard) {
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(systemBottom + 8.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, background.copy(.8f)))))
                }
                if (playing) Surface(Modifier.align(Alignment.Center), shape = MaterialTheme.shapes.large) {
                    Text("正在打开视频…", Modifier.padding(16.dp, 10.dp), style = MaterialTheme.typography.labelLarge)
                }

                // Bottom floating dock + tablet bottom-right search button
                AnimatedVisibility(
                    visible = navigation && !searchOpen && !keyboard,
                    modifier = Modifier.align(Alignment.BottomCenter).islandChrome(island),
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(100))
                ) {
                    NativeDock(path, wide, contentWidth, light, dockHeight, dockBottom, layer, hasSearchFab, open)
                }
                AnimatedVisibility(
                    visible = hasSearchFab && !searchOpen && !keyboard,
                    modifier = Modifier.align(Alignment.BottomEnd).islandChrome(island),
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(100))
                ) {
                    SearchFab(light, dockHeight, dockBottom, layer, openSearch)
                }

                // Top-left frosted Dynamic Island pill (only shown when tasks or live moments are active)
                AnimatedVisibility(
                    visible = ready && path != SETUP && !showGuide && !searchOpen && islandVisible,
                    modifier = Modifier.align(Alignment.TopStart).islandChrome(island, pill = true),
                    enter = fadeIn(tween(90, delayMillis = 90)),
                    exit = fadeOut(tween(70))
                ) {
                    val pillStart = if (isPrimaryTab) edge else edge + MovieLayout.islandSlot
                    DynamicIslandPill(
                        controller = island,
                        compact = islandSlot != IslandSlot.None,
                        isPrimaryTab = isPrimaryTab,
                        light = light,
                        backdrop = layer,
                        modifier = Modifier
                            .topSafePadding()
                            .padding(start = pillStart, top = MovieLayout.circleTop)
                            .onSizeChanged { pillSize = it }
                    )
                }

                // Expanded Dynamic Island panel
                DynamicIslandOverlay(
                    controller = island,
                    currentPath = path,
                    pillSize = pillSize,
                    pillInset = if (isPrimaryTab) 0.dp else MovieLayout.islandSlot,
                    light = light,
                    edge = edge,
                    backdrop = layer,
                    open = open
                )

                // In-place global search overlay
                GlobalSearchOverlay(
                    visible = searchOpen,
                    wide = wide,
                    light = light,
                    backdrop = layer,
                    open = open,
                    close = { searchOpen = false }
                )
            }
            }

            // 全屏三页电影海报引导（铺满整块屏幕、隐藏状态栏与一切外围控件）
            // 先把首页放到引导下方，再淡出。查询期间仍显示最后一页。
            AnimatedVisibility(
                visible = showGuide,
                enter = EnterTransition.None,
                exit = fadeOut(tween(if (motionEnabled()) 240 else 0))
            ) {
                PosterGuideOverlay {
                    try {
                        val payload = nativeCall("complete_guide").toString()
                        val data = withContext(Dispatchers.Default) { JSONObject(payload) }
                        home = data
                        lastPayload = payload
                        error = false
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        toast("打开媒体库失败，请重试")
                        false
                    }
                }
            }

            // 全屏沉浸式海报墙（位于安全边距与所有浮层之上，铺满整块屏幕）
            CinemaShowcaseOverlay(
                visible = showcaseOpen,
                fallback = remember(home) { home?.rows("featured").orEmpty() },
                onClose = { showcaseOpen = false }
            )
        }
    }
}

// 隐藏时把图层移出触控范围，避免再进入时逐个放置海报和嵌套列表。
private fun Modifier.tabLayer(visible: () -> Boolean) = graphicsLayer {
    val show = visible()
    translationX = if (show) 0f else size.width * 2f
    alpha = if (show) 1f else 0f
}

// 展开时保留导航控件的布局。浮层拦截点击，收回时直接恢复已有图层。
private fun Modifier.islandChrome(island: TaskIslandController, pill: Boolean = false) =
    graphicsLayer {
        val p = island.reveal.value
        alpha = if (pill) ((.35f - p) / .19f).coerceIn(0f, 1f)
            else (1f - p / .65f).coerceIn(0f, 1f)
    }
