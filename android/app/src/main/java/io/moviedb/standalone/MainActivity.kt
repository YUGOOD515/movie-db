package io.moviedb.standalone

import android.app.Activity
import android.content.Intent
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
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.Executors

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
    var host = WeakReference<MainActivity>(null)
    internal var pending: Playback? = null

    fun start(activity: MainActivity) {
        host = WeakReference(activity)
        worker.execute {
            try {
                val app = activity.applicationContext
                if (page == null) {
                    if (!Python.isStarted()) Python.start(AndroidPlatform(app))
                    val bundle = File(app.cacheDir, "backend.zip")
                    app.assets.open("backend.zip").use { src ->
                        bundle.outputStream().use { src.copyTo(it) }
                    }
                    val smoke = BuildConfig.BUILD_TYPE == "smoke"
                    if (smoke) {
                        for (name in listOf("Test-1080p.mkv", "Test-2160p.mkv")) {
                            app.assets.open(name).use { src ->
                                File(app.filesDir, name).outputStream().use { src.copyTo(it) }
                            }
                        }
                    }
                    page = Python.getInstance().getModule("android_runtime").callAttr(
                        "start", this, app.filesDir.path, bundle.path, token, smoke
                    ).toString()
                }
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
            } catch (e: Exception) {
                Log.e("MovieDB", "进度写入失败", e)
            }
        }
    }
}

class MainActivity : Activity() {
    private var browser: WebView? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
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
        val view = WebView(this)
        browser = view
        view.apply {
            settings.userAgentString += " MovieDB-Android/1"
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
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
                    return url.scheme != origin.scheme || url.authority != origin.authority
                }

                override fun onPageFinished(view: WebView, url: String) {
                    Log.i("MovieDB", "WebView " + Uri.parse(url).path)
                }
            }
        }
        showContent(view)
        CookieManager.getInstance().setCookie(page, "moviedb=$token; Path=/; HttpOnly; SameSite=Strict") {
            val sample = intent.getIntExtra("sample", 0)
            if (BuildConfig.BUILD_TYPE == "smoke" && sample in listOf(1080, 2160))
                view.loadUrl("http://${origin.authority}/title/tt900$sample")
            else view.loadUrl(page)
        }
    }

    @Deprecated("WebView history")
    override fun onBackPressed() {
        val view = browser
        if (view != null && view.canGoBack()) view.goBack() else finish()
    }

    override fun onDestroy() {
        browser?.destroy()
        super.onDestroy()
    }
}
