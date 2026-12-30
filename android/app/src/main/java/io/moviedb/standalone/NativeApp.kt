package io.moviedb.standalone

import android.widget.Toast
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.chaquo.python.Python
import kotlinx.coroutines.*
import org.json.JSONObject

internal const val HOME = "/"
internal const val SOURCES = "/media/sources"
internal const val SETUP = "/setup"
internal fun isTab(path: String) = path in mainTabs || path.startsWith("/collection/")
private fun isLibrary(path: String) = path.startsWith("/collection/") || path.startsWith("/shelves/") ||
    path in listOf("/catalog", "/favorites", "/recent", "/unwatched", "/top")

private class Navigation(start: String) {
    var current by mutableStateOf(start)
    private val history = mutableListOf<String>()
    val previous get() = history.lastOrNull() ?: HOME
    var artwork: ArtworkOrigin? = null
        private set
    fun open(path: String, origin: ArtworkOrigin? = null) {
        if (path == current) return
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
    val scroll = rememberLazyListState()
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
    var sourceEditor by remember(path) { mutableStateOf(false) }
    val toast = { text: String -> Toast.makeText(host, text, Toast.LENGTH_SHORT).show() }
    val island = remember(service, scope) {
        TaskIslandController(service, scope, toast) { refreshing++ }
    }

    val systemDark = isSystemInDarkTheme()
    val light = when (themeMode) {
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

    val pendingCloudCode = host.cloudAuthCode.value
    LaunchedEffect(pendingCloudCode) {
        val code = pendingCloudCode ?: return@LaunchedEffect
        host.cloudAuthCode.value = null
        runCatching {
            service.request("/cloud/pair", json("code" to code))
        }.onSuccess {
            toast("云服务登录成功")
            cloudRevision++
            refreshing++
        }.onFailure { err ->
            toast(if (err is ServiceError) err.message.orEmpty() else "云服务绑定失败，请重试或手动输入配对码")
        }
    }

    // The player may finish writing its final position after the Activity resumes.
    LaunchedEffect(refreshing, path == HOME, foreground, host.playbackRevision.intValue) {
        if (!foreground || (path != HOME && home != null && !home!!.optBoolean("setup"))) return@LaunchedEffect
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
    LaunchedEffect(ready, foreground) {
        if (!ready || !foreground) return@LaunchedEffect
        while (isActive) {
            island.pollOnce()
            val fast = island.active || island.expanded || island.hasActivity()
            if (!fast) {
                delay(12000)
            } else {
                // Coalesce bursts without querying the entire library on every tick.
                repeat(5) {
                    delay(500)
                    if (runCatching { nativeCall("consume_poster_update").toBoolean() }.getOrDefault(false)) {
                        refreshing++
                    }
                }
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

    val back = rememberBackProgress(path != HOME && !island.expanded && !searchOpen, pages::back)
    val title = remember(path) { if (path.startsWith("/title/")) TitleMotion(pages.artwork) else null }

    MovieTheme(light) {
        val background = MaterialTheme.colorScheme.background
        val imageHeader = path.startsWith("/title/") || (path == HOME && ready && home?.optBoolean("empty_library") == false)

        LaunchedEffect(light, imageHeader) {
            val window = host.window
            window.decorView.setBackgroundColor(background.toArgb())
            @Suppress("DEPRECATION")
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = light && !imageHeader
                isAppearanceLightNavigationBars = light
            }
        }

        val density = LocalDensity.current
        val safe = WindowInsets.safeDrawing.asPaddingValues()
        val keyboard = WindowInsets.ime.getBottom(density) > 0
        val systemBottom = safe.calculateBottomPadding()
        val top = safe.calculateTopPadding()
        var rootPos by remember { mutableStateOf(Offset.Zero) }

        BoxWithConstraints(
            Modifier.fillMaxSize()
                .background(background)
                .onGloballyPositioned { rootPos = it.positionInRoot() }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        ) {
            val wide = maxWidth >= MovieLayout.wide
            val short = maxHeight < 480.dp
            val isPrimaryTab = ready && isTab(path) && !sourceEditor
            val navigation = isPrimaryTab
            val hasSearchFab = navigation && wide
            val dockHeight = if (wide || short) 56.dp else 62.dp
            val dockBottom = maxOf(systemBottom, if (short) 6.dp else 20.dp)
            val bottom = if (navigation && !keyboard) dockBottom + dockHeight else systemBottom
            // Decide columns before the keyboard changes the usable list height.
            val split = maxWidth >= MovieLayout.splitWidth && maxHeight - top >= MovieLayout.splitHeight
            // Keep tablet forms above the keyboard. The floating dock only needs scrollable end padding.
            val insetForKeyboard = keyboard && isPrimaryTab && path != HOME && wide && !short
            val layer = if (ready && android.os.Build.VERSION.SDK_INT >= 31)
                rememberGraphicsLayer() else null
            val edge = if (wide) MovieLayout.wideEdge else MovieLayout.compactEdge
            val islandSlot = when {
                !ready || imageHeader || path == HOME -> IslandSlot.None
                isPrimaryTab -> IslandSlot.Leading
                island.hasActivity() || island.moment != null -> IslandSlot.AfterBack
                else -> IslandSlot.None
            }

            val open: (String) -> Unit = { route ->
                if (route == "/tasks") {
                    island.openPanel()
                } else {
                    island.closePanel()
                    searchOpen = false
                    if (route == HOME && path == HOME) scope.launch { scroll.animateScrollToItem(0) }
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
                LocalRootPosition provides rootPos
            ) {
                Box(Modifier.fillMaxSize().drawWithContent {
                    if (layer == null) drawContent() else {
                        layer.record { this@drawWithContent.drawContent() }
                        drawLayer(layer)
                    }
                }.background(background)) {
                    // Retain the measured home, including pager, rail positions and decoded artwork.
                    // Unplaced children are neither drawn nor touch targets on the other tabs.
                    val library = home
                    if (ready && library != null && !library.optBoolean("empty_library") && !error) {
                        val homeInput = if (path == HOME) Modifier else Modifier.clearAndSetSemantics {}
                        Box(homeInput.layout { measurable, constraints ->
                            val child = measurable.measure(constraints)
                            layout(child.width, child.height) {
                                if (pages.current == HOME ||
                                    (pages.previous == HOME && (back.value > 0f || title?.moving == true))) {
                                    child.placeRelative(0, 0)
                                }
                            }
                        }) {
                            LibraryHome(
                                home = library,
                                scroll = scroll,
                                width = contentWidth,
                                height = contentHeight,
                                bottom = bottom,
                                autoPlay = motionEnabled() && foreground && path == HOME && !island.expanded && !searchOpen && !playing,
                                service = service,
                                open = open,
                                play = play,
                                openArtwork = pages::open,
                                onSearch = openSearch,
                                onRefresh = { refreshing++ },
                                onOpenIsland = { island.openPanel() }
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
                            home == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                            !ready || home!!.optBoolean("empty_library") -> Welcome(ready, short) {
                                pages.open(if (ready) SOURCES else SETUP)
                            }
                            else -> Unit
                        }
                    } else if (title != null) {
                        // Reopening a title must resolve the latest watched episode, not a stale selection.
                        // Prevent taps reaching the retained homepage between detail controls.
                        Box(screen.pointerInput(Unit) {}) {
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
                    } else Box(screen.background(background).padding(top = top, bottom = if (insetForKeyboard) systemBottom else 0.dp)) {
                        libraryState.SaveableStateProvider(path) {
                            if (isLibrary(path)) {
                                Box(if (isTab(path)) Modifier else Modifier.paneEntrance(path, false)) {
                                    LibraryPage(path, host.playbackRevision.intValue, open, pages::back, play, toast)
                                }
                            } else {
                                Management(
                                    path = path,
                                    service = service,
                                    host = host,
                                    open = open,
                                    back = pages::back,
                                    toast = toast,
                                    split = split,
                                    onSourceEditor = { sourceEditor = it },
                                    themeMode = themeMode,
                                    onThemeChange = updateTheme,
                                    changed = { refreshing++ },
                                    externalRevision = cloudRevision
                                )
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
                if (playing) CircularProgressIndicator(Modifier.align(Alignment.Center))

                // Bottom floating dock + tablet bottom-right search button
                AnimatedVisibility(
                    visible = navigation && !island.expanded && !searchOpen && !keyboard,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(100))
                ) {
                    NativeDock(path, wide, contentWidth, light, dockHeight, dockBottom, layer, hasSearchFab, open)
                }
                AnimatedVisibility(
                    visible = hasSearchFab && !island.expanded && !searchOpen && !keyboard,
                    modifier = Modifier.align(Alignment.BottomEnd),
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(100))
                ) {
                    SearchFab(light, dockHeight, dockBottom, layer, openSearch)
                }

                // Top-left frosted Dynamic Island pill
                AnimatedVisibility(
                    visible = ready && !island.expanded && !searchOpen,
                    modifier = Modifier.align(Alignment.TopStart),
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
    }
}
