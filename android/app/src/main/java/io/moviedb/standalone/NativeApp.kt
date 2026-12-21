package io.moviedb.standalone

import android.net.Uri
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.chaquo.python.Python
import kotlinx.coroutines.*
import org.json.JSONObject

internal const val HOME = "/"
internal const val SOURCES = "/media/sources"
private const val SETUP = "/setup#drive"
internal val primaryTabs = listOf(HOME, SOURCES, "/media", "/catalog", "/favorites")

// Only the four management tabs stay warm. A detail or settings page is temporary.
private class WebPages(private val host: MainActivity, private val origin: Uri) {
    private val tabs = mutableMapOf<String, WebView>()
    var loading by mutableStateOf(false)
    var current by mutableStateOf(HOME)
    var from = HOME
    var theme = "dark"
    var openTasks = false
    private var sourceQuery = ""
    var onSetupComplete: () -> Unit = {}

    fun open(path: String) {
        if (path == current) {
            tabs[path]?.scrollTo(0, 0)
            return
        }
        val old = current
        if (old in primaryTabs) from = old
        current = path
        loading = path != HOME && path !in tabs
    }

    private var visible: String = HOME

    fun display(holder: FrameLayout, path: String) {
        if (visible == path) return
        tabs[visible]?.let { old ->
            old.clearFocus()
            old.visibility = View.INVISIBLE
            old.onPause()
            if (visible !in primaryTabs) {
                holder.removeView(old)
                tabs.remove(visible)
                old.destroy()
            }
        }
        visible = path
        if (path == HOME) return
        val browser = tabs.getOrPut(path) {
            host.createBrowser(origin, navigate = { url ->
                when {
                    url.path == HOME -> { open(HOME); true }
                    path == SETUP && url.path == SOURCES -> {
                        sourceQuery = url.encodedQuery?.let { "?$it" }.orEmpty()
                        onSetupComplete()
                        open(SOURCES)
                        true
                    }
                    else -> false
                }
            }, loaded = { view, url ->
                if (view === tabs[current]) {
                    loading = false
                    if (url.path == HOME) open(HOME)
                    if (url.path == "/setup" && current != SETUP) open(SETUP)
                    if (path == SETUP && url.path == SOURCES) onSetupComplete()
                    applyTheme(view)
                    taskList(view)
                }
            }).apply {
                setBackgroundColor(if (theme == "dark") 0xff212529.toInt() else 0xffffffff.toInt())
                holder.addView(this)
                val query = if (path == SOURCES) sourceQuery else ""
                loadUrl("${origin.scheme}://${origin.authority}$path$query")
            }
        }
        browser.visibility = View.VISIBLE
        browser.onResume()
        if (!loading) taskList(browser)
    }

    private fun taskList(view: WebView) {
        if (openTasks && current == SOURCES) {
            openTasks = false
            view.evaluateJavascript("window.TaskCenter?.open()", null)
        }
    }

    private fun applyTheme(view: WebView) {
        view.evaluateJavascript("document.documentElement.dataset.bsTheme='$theme'", null)
    }

    fun changeTheme(name: String) {
        theme = name
        tabs.values.forEach(::applyTheme)
    }

    fun back() {
        val path = current
        val view = tabs[path] ?: return open(HOME)
        view.evaluateJavascript("window.dismissMovieDBOverlay?.()") { handled ->
            if (handled != "true" && current == path && !host.isDestroyed) {
                if (view.canGoBack()) view.goBack()
                else open(if (path in primaryTabs || path == SETUP) HOME else from)
            }
        }
    }

    fun close() {
        tabs.values.forEach {
            (it.parent as? FrameLayout)?.removeView(it)
            it.destroy()
        }
        tabs.clear()
    }
}

private suspend fun nativeCall(method: String, vararg args: Any) = withContext(Dispatchers.IO) {
    Python.getInstance().getModule("native_library").callAttr(method, *args)
}

@Composable
internal fun NativeApp(host: MainActivity, origin: Uri, start: String) {
    val pages = remember { WebPages(host, origin).apply { open(start) } }
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    var lastPayload by remember { mutableStateOf("") }
    var home by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf(false) }
    var tasks by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableIntStateOf(0) }
    var light by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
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
        pages.onSetupComplete = { refreshing++ }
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
                pages.changeTheme(if (light) "light" else "dark")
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
    val background = if (light) Color.White else Color(0xff191c20)
    val foregroundColor = if (light) Color(0xff181b20) else Color.White
    val colors = if (light) lightColorScheme(primary = foregroundColor, background = background,
        surface = background, onSurface = foregroundColor, onPrimary = Color.White)
        else darkColorScheme(primary = Color.White, background = background, surface = background,
            onSurface = Color.White, onPrimary = Color.Black)
    MaterialTheme(colorScheme = colors) {
        BoxWithConstraints(Modifier.fillMaxSize().background(background)) {
            val wide = maxWidth >= 700.dp && maxHeight >= 520.dp
            val short = maxHeight < 480.dp
            val showDock = !setup && ready
            val dockSpace = if (!showDock) 0.dp else if (short) 60.dp else 84.dp
            val open: (String) -> Unit = { route ->
                if (route == HOME && path == HOME) scope.launch { scroll.animateScrollToItem(0) }
                else pages.open(route)
            }
            AndroidView(
                modifier = Modifier.fillMaxSize().padding(bottom = dockSpace),
                factory = { ctx -> FrameLayout(ctx) },
                onRelease = { pages.close() },
                update = { holder -> pages.display(holder, path) }
            )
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
                    LibraryHome(library, scroll, this@BoxWithConstraints.maxWidth,
                        this@BoxWithConstraints.maxHeight, dockSpace, open, play)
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
                    Button({ pages.openTasks = true; pages.open(SOURCES) },
                        Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                    ) { Text("$tasks 项任务  ›") }
                }
                if (playing) CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else if (pages.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (showDock) {
                if (path == HOME) {
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(dockSpace + 14.dp)
                        .background(Brush.verticalGradient(0f to Color.Transparent,
                            .28f to background.copy(.94f), 1f to background)))
                }
                NativeDock(Modifier.align(Alignment.BottomCenter), path, wide, short, light, menu,
                    { menu = it }, open) {
                    light = !light
                    val value = light
                    pages.changeTheme(if (value) "light" else "dark")
                    scope.launch { runCatching { nativeCall("set_theme", value) }.onFailure { toast("外观未能保存") } }
                }
            }
        }
    }
}
