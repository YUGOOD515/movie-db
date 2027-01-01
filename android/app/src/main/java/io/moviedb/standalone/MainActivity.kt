package io.moviedb.standalone

import android.app.Application
import android.content.Intent
import android.content.Context
import android.net.ConnectivityManager
import android.content.ActivityNotFoundException
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.Window
import android.webkit.MimeTypeMap
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.ComposeView
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.channels.Channel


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
            // A process kill can interrupt cleanup of a private import preview.
            File(app.cacheDir, "drive-import").listFiles()?.forEach { file ->
                if (file.name.startsWith("backup-") && file.isFile) file.delete()
            }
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
            page = runtime.callAttr("start", this, app.filesDir.path, bundle.path, token, smoke, true).toString()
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
    internal data class CloudReturn(val code: String, val state: String)
    internal val cloudReturns = Channel<CloudReturn?>(Channel.BUFFERED)
    private var pendingArtwork: File? = null

    private fun handleCloudAuthIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW) return
        // HTTPS 和备用的无参数协议只负责唤起，授权结果统一在 onResume 查询。
        if (data.scheme != "moviedb" || data.encodedAuthority != "cloud-auth" || !data.path.isNullOrEmpty()) return
        intent.data = null
        if (data.query == null) return
        val code = data.getQueryParameter("code").orEmpty()
        val state = data.getQueryParameter("state").orEmpty()
        if (code.length != 8 || state.length !in 1..128) {
            Toast.makeText(this, "登录信息不完整，请重新登录或使用配对码", Toast.LENGTH_LONG).show()
            return
        }
        cloudReturns.trySend(CloudReturn(code, state))
    }

    internal fun exportArtwork(path: String) {
        if (!path.startsWith("images/")) return
        val root = File(filesDir, "library/static/images").canonicalFile
        val file = File(root, path.removePrefix("images/")).canonicalFile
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
        handleCloudAuthIntent(intent)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        status(if (BuildConfig.BUILD_TYPE == "smoke") "正在验证网盘读取与视频入库…" else "正在打开 MovieDB…")
        Backend.start(this)
    }

    override fun onResume() {
        super.onResume()
        cloudReturns.trySend(null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleCloudAuthIntent(intent)
    }

    fun status(message: String) {
        setContentView(TextView(this).apply {
            gravity = Gravity.CENTER
            text = message
        })
    }

    fun display(page: String, token: String) {
        val sample = intent.getIntExtra("sample", 0)
        val start = if (BuildConfig.BUILD_TYPE == "smoke" && sample in listOf(1080, 2160))
            "/title/tt900$sample" else "/"
        val service = LocalService(page, token)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(ComposeView(this).apply {
            setContent { NativeApp(this@MainActivity, service, start) }
        })
    }
}
