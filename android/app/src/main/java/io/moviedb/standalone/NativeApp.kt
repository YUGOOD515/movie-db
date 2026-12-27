package io.moviedb.standalone

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.background
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.chaquo.python.Python
import kotlinx.coroutines.*
import org.json.JSONObject

internal const val HOME = "/"
internal const val SOURCES = "/media/sources"
internal const val SETUP = "/setup"
private fun isTab(path: String) = path in mainTabs || path.startsWith("/collection/")
private fun isLibrary(path: String) = path.startsWith("/collection/") || path.startsWith("/shelves/") ||
    path in listOf("/catalog", "/favorites", "/recent", "/unwatched", "/top")

private class Navigation(start: String) {
    var current by mutableStateOf(start)
    private val history = mutableListOf<String>()
    fun open(path: String) {
        if (path == current) return
        if (isTab(path) || path == SETUP) history.clear() else history.add(current)
        current = path
    }
    fun back() {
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
    var tasks by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableIntStateOf(0) }
    var light by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    val libraryState = rememberSaveableStateHolder()
    var foreground by remember { mutableStateOf(true) }
    val path = pages.current
    val setup = path == SETUP
    val toast = { text: String -> Toast.makeText(host, text, Toast.LENGTH_SHORT).show() }

    DisposableEffect(host) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { foreground = true; refreshing++ }
                Lifecycle.Event.ON_PAUSE -> foreground = false
                else -> Unit
            }
        }
        host.lifecycle.addObserver(observer)
        onDispose {
            host.lifecycle.removeObserver(observer)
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
            if (home == null) {
                light = data.optBoolean("light")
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
    LaunchedEffect(ready, path, foreground) {
        if (!ready || path != HOME || !foreground) return@LaunchedEffect
        while (isActive) {
            val count = runCatching { nativeCall("task_count").toInt() }.getOrNull()
            if (count != null) {
                if (tasks != count || count > 0) refreshing++
                tasks = count
            }
            if (tasks == 0) {
                delay(12000)
            } else {
                // Coalesce bursts without querying the entire library on every tick.
                repeat(7) {
                    delay(500)
                    if (nativeCall("consume_poster_update").toBoolean()) refreshing++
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
    BackHandler(enabled = path != HOME) { pages.back() }
    val background = if (light) Color(0xfffafafa) else Color(0xff101113)
    val foregroundColor = if (light) Color(0xff181b20) else Color.White
    val colors = if (light) lightColorScheme(primary = foregroundColor, background = background,
        surface = background, onSurface = foregroundColor, onPrimary = Color.White)
        else darkColorScheme(primary = Color.White, background = background, surface = background,
            onSurface = Color.White, onPrimary = Color.Black)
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
    val panel = if (light) Color(0xffefeff0) else Color(0xff222326)
    MaterialTheme(colorScheme = colors.copy(
        primaryContainer = panel, onPrimaryContainer = foregroundColor,
        secondaryContainer = foregroundColor, onSecondaryContainer = background,
        surfaceContainer = panel, surfaceContainerHigh = panel, surfaceContainerHighest = panel,
        surfaceVariant = panel, onSurfaceVariant = foregroundColor.copy(.72f),
        outline = foregroundColor.copy(.36f), outlineVariant = foregroundColor.copy(.15f),
        secondary = foregroundColor, onSecondary = background, surfaceTint = Color.Transparent
    )) {
        CompositionLocalProvider(LocalContentColor provides foregroundColor) {
            val density = LocalDensity.current
            val safe = WindowInsets.safeDrawing.asPaddingValues()
            val keyboard = WindowInsets.ime.getBottom(density) > 0
            val systemBottom = safe.calculateBottomPadding()
            val top = safe.calculateTopPadding()
            BoxWithConstraints(Modifier.fillMaxSize().background(background)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                val wide = maxWidth >= 600.dp
                val short = maxHeight < 480.dp
                val navigation = ready && isTab(path)
                var menu by remember(navigation) { mutableStateOf(false) }
                val dockHeight = if (wide || short) 56.dp else 62.dp
                val dockBottom = maxOf(systemBottom, if (short) 6.dp else 20.dp)
                val bottom = if (navigation && !keyboard) dockBottom + dockHeight else systemBottom
                val layer = if (android.os.Build.VERSION.SDK_INT >= 31 && navigation && !keyboard)
                    rememberGraphicsLayer() else null
                val showMenu: (() -> Unit)? = if (navigation) ({ menu = true }) else null
                val open: (String) -> Unit = { route ->
                    menu = false
                    if (route == HOME && path == HOME) scope.launch { scroll.animateScrollToItem(0) }
                    else pages.open(route)
                }
                val contentWidth = maxWidth
                val contentHeight = maxHeight
                CompositionLocalProvider(LocalListBottom provides bottom, LocalOpenMenu provides showMenu) {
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
                            Box(Modifier.layout { measurable, constraints ->
                                val child = measurable.measure(constraints)
                                layout(child.width, child.height) {
                                    if (pages.current == HOME) child.placeRelative(0, 0)
                                }
                            }) {
                                LibraryHome(library, scroll, contentWidth,
                                    contentHeight, bottom, foreground && path == HOME && !menu && !playing, open, play)
                            }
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
                            if (tasks > 0 && ready) {
                                Button({ pages.open("/tasks") },
                                    Modifier.align(Alignment.TopCenter).padding(top = top + 8.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                                ) { Text("$tasks 项任务  ›") }
                            }
                        } else if (path.startsWith("/title/")) {
                            // Reopening a title must resolve the latest watched episode, not a stale selection.
                            key(path) {
                                var editing by remember { mutableStateOf<JSONObject?>(null) }
                                var artworkRevision by remember { mutableIntStateOf(0) }
                                val detailScope = rememberCoroutineScope()
                                val actions = remember {
                                    Actions(service, detailScope, open, pages::back, toast) { artworkRevision++ }
                                }
                                LibraryPage(path, host.playbackRevision.intValue + artworkRevision, open, pages::back, play, toast) { id ->
                                    actions.run {
                                        val entries = withContext(Dispatchers.IO) {
                                            JSONObject(nativeCall("management", "/media", id).toString()).rows("media_items")
                                        }
                                        editing = entries.first { it.text("media_id") == id }
                                    }
                                }
                                editing?.let { ArtworkDialog(it, actions, host, fromDetail = true) { editing = null } }
                            }
                        } else Box(Modifier.fillMaxSize().padding(top = top)) {
                            libraryState.SaveableStateProvider(path) {
                                if (isLibrary(path)) LibraryPage(path, host.playbackRevision.intValue, open, pages::back, play, toast)
                                else Management(path, service, host, open, pages::back, toast) { refreshing++ }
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
                AnimatedVisibility(navigation && !menu && !keyboard,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = fadeIn(tween(180)), exit = fadeOut(tween(100))) {
                    NativeDock(path, wide, light, dockHeight, dockBottom, layer, open)
                }
                if (menu) {
                    val collections = remember(home) {
                        home?.optJSONArray("collections")?.let { items ->
                            List(items.length()) { index ->
                                val item = items.getJSONObject(index)
                                item.optString("detail_url") to item.optString("name")
                            }
                        }.orEmpty()
                    }
                    LibraryMenu(path, light, collections, { menu = false }, open) {
                        light = !light
                        val value = light
                        scope.launch { runCatching { nativeCall("set_theme", value) }.onFailure { toast("外观未能保存") } }
                    }
                }
            }
        }
    }
}
