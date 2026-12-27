package io.moviedb.standalone

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.Context
import android.net.ConnectivityManager
import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.Window
import android.view.WindowInsets
import android.view.View
import android.webkit.*
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.ComposeView
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.Executors

internal val nativeShell = BuildConfig.BUILD_TYPE in setOf("nativePreview", "smoke")

internal fun Activity.showContent(child: View) {
    val root = FrameLayout(this)
    if (android.os.Build.VERSION.SDK_INT >= 30) {
        window.setDecorFitsSystemWindows(false)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or
                WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
    }
    root.addView(child)
    setContentView(root)
}

internal data class Playback(
    val url: String, val startMs: Long, val save: PyObject, val subtitles: String
)

object Backend {
    fun saveLoginImage(encoded: String): String =
        host.get()?.let { saveLoginImage(it.applicationContext, encoded) } ?: "请回到 MovieDB 后再试。"

    private val worker = Executors.newSingleThreadExecutor()
    private val token = UUID.randomUUID().toString()
    private var page: String? = null
    private lateinit var context: Application
    private val smoke = BuildConfig.BUILD_TYPE == "smoke"
    var host = WeakReference<MainActivity>(null)
    internal var pending: Playback? = null

    fun scheduleRecovery() = RecoveryJob.schedule(context)

    private fun ensure(app: Context, foreground: Boolean): Boolean {
        context = app.applicationContext as Application
        if (!Python.isStarted()) Python.start(AndroidPlatform(app))
        val runtime = Python.getInstance().getModule("android_runtime")
        if (page == null) {
            val bundle = File(app.cacheDir, "backend.zip")
            app.assets.open("backend.zip").use { src ->
                bundle.outputStream().use { src.copyTo(it) }
            }
            if (smoke) {
                for (name in listOf("Test-1080p.mkv", "Test-2160p.mkv")) {
                    app.assets.open(name).use { src ->
                        File(app.filesDir, name).outputStream().use { src.copyTo(it) }
                    }
                }
            }
            page = runtime.callAttr("start", this, app.filesDir.path, bundle.path, token, smoke, nativeShell).toString()
        }
        val online = app.getSystemService(ConnectivityManager::class.java).activeNetwork != null
        return runtime.callAttr("resume", online, foreground, smoke).toBoolean()
    }

    internal fun recover(context: Context, done: (Boolean?) -> Unit) {
        worker.execute {
            val pending = try { ensure(context, false) } catch (e: Exception) {
                Log.e("MovieDB", "恢复后台任务失败", e)
                null
            }
            done(pending)
        }
    }

    fun start(activity: MainActivity) {
        host = WeakReference(activity)
        worker.execute {
            try {
                ensure(activity.applicationContext, true)
                if (smoke && activity.intent.getBooleanExtra("testRecovery", false))
                    Python.getInstance().getModule("verification").callAttr("interruptible_work")
                activity.runOnUiThread {
                    if (!activity.isDestroyed) activity.display(checkNotNull(page), token)
                }
            } catch (e: Exception) {
                Log.e("MovieDB", "启动失败", e)
                activity.runOnUiThread { activity.status("启动失败，请查看 MovieDB 日志") }
            }
        }
    }

    // Called by the Python connector only. No JavaScript interface is exposed.
    fun openMedia(url: String, startMs: Long, save: PyObject, subtitles: String) {
        val activity = checkNotNull(host.get())
        activity.runOnUiThread {
            pending = Playback(url, startMs, save, subtitles)
            activity.startActivity(Intent(activity, PlayerActivity::class.java))
        }
    }

    internal fun update(media: Playback, positionMs: Long) {
        worker.execute {
            try {
                media.save.call(positionMs, 0)
                host.get()?.let { activity ->
                    activity.runOnUiThread { activity.playbackRevision.intValue++ }
                }
            } catch (e: Exception) {
                Log.e("MovieDB", "进度写入失败", e)
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    internal val playbackRevision = mutableIntStateOf(0)
    private var browser: WebView? = null
    private var pendingArtwork: File? = null

    private fun exportArtwork(origin: Uri, url: Uri) {
        if (url.scheme != origin.scheme || url.authority != origin.authority) return
        val path = url.path ?: return
        if (!path.startsWith("/static/images/")) return
        val root = File(filesDir, "library/static/images").canonicalFile
        val file = File(root, path.removePrefix("/static/images/")).canonicalFile
        if (!file.startsWith(root) || !file.isFile) return
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: return
        if (mime !in setOf("image/jpeg", "image/png", "image/webp")) return
        val target = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            putExtra(Intent.EXTRA_TITLE, file.relativeTo(root).path.replace('/', '-'))
        }
        try {
            pendingArtwork = file
            startActivityForResult(target, EXPORT_ARTWORK)
        } catch (_: ActivityNotFoundException) {
            pendingArtwork = null
            Toast.makeText(this, "无法打开系统文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != EXPORT_ARTWORK) return
        val file = pendingArtwork ?: return
        pendingArtwork = null
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        Thread {
            val message = try {
                checkNotNull(contentResolver.openOutputStream(uri)).use { output ->
                    file.inputStream().use { it.copyTo(output) }
                }
                "原图已保存"
            } catch (_: Exception) {
                "原图保存失败"
            }
            runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
        }.start()
    }

    private companion object {
        const val EXPORT_ARTWORK = 1
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        if (!nativeShell) onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = navigateBack()
        })
        status(if (BuildConfig.BUILD_TYPE == "smoke") "正在验证网盘读取与视频入库…" else "正在打开 MovieDB…")
        Backend.start(this)
    }

    fun status(message: String) {
        setContentView(TextView(this).apply {
            gravity = Gravity.CENTER
            text = message
        })
    }

    fun display(page: String, token: String) {
        val origin = Uri.parse(page)
        CookieManager.getInstance().setCookie(page, "moviedb=$token; Path=/; HttpOnly; SameSite=Strict") {
            if (isDestroyed || isFinishing) return@setCookie
            if (nativeShell) {
                val sample = intent.getIntExtra("sample", 0)
                val start = if (BuildConfig.BUILD_TYPE == "smoke" && sample in listOf(1080, 2160))
                    "/title/tt900$sample" else "/"
                showContent(ComposeView(this).apply {
                    setContent { NativeApp(this@MainActivity, origin, start) }
                })
            } else {
                val view = createBrowser(origin)
                browser = view
                showContent(view)
                view.loadUrl(page)
            }
        }
    }

    internal fun createBrowser(
        origin: Uri,
        navigate: (Uri) -> Boolean = { false },
        loaded: (WebView, Uri) -> Unit = { _, _ -> }
    ): WebView {
        val view = WebView(this)
        view.apply {
            settings.userAgentString += " MovieDB-Android/1"
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            setDownloadListener { url, _, _, _, _ -> exportArtwork(origin, Uri.parse(url)) }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                    val url = req.url
                    if (req.isForMainFrame && url.scheme == "https" && url.authority == "api.oplist.org") {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(this@MainActivity, "没有可用的浏览器，请安装浏览器或手动填写凭据。", Toast.LENGTH_LONG).show()
                        }
                        return true
                    }
                    if (url.scheme != origin.scheme || url.authority != origin.authority) return true
                    return req.isForMainFrame && req.method == "GET" && navigate(url)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    loaded(view, Uri.parse(url))
                    if (BuildConfig.BUILD_TYPE == "smoke") Log.i("MovieDB", "WebView " + Uri.parse(url).path)
                }

                override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                    val url = req.url
                    // Cookies are scoped by host, not by port. Never forward them to a second local service.
                    if ((req.isForMainFrame || url.host == origin.host) &&
                        (url.scheme != origin.scheme || url.authority != origin.authority)) {
                        return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)
                    }
                    return null
                }
            }
        }
        return view
    }

    private fun navigateBack() {
        val view = browser ?: return finish()
        view.evaluateJavascript("window.dismissMovieDBOverlay?.()") { handled ->
            if (handled != "true" && !isDestroyed && !isFinishing) {
                if (view.canGoBack()) view.goBack() else finish()
            }
        }
    }

    override fun onDestroy() {
        browser?.destroy()
        super.onDestroy()
    }
}
