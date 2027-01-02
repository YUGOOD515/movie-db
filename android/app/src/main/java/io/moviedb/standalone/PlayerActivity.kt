package io.moviedb.standalone

import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Rational
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import dev.jdtech.mpv.MPVLib
import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private data class TrackOption(val id: String, val title: String, val detail: String = "")
private enum class PlayerSheet { Speed, Audio, Sub }

// 只认上下对称且边界明显的黑边。跳过字幕常在的中段，黑场或不确定时沿用上次结果。
private fun Bitmap.pictureAspect(original: Float): Float? {
    val row = IntArray(width)
    fun edge(bottom: Boolean): Int? {
        for (depth in 0..height / 4) {
            getPixels(row, 0, width, 0, if (bottom) height - 1 - depth else depth, width, 1)
            var lit = 0
            for (x in row.indices) {
                if (x in width / 4 until 3 * width / 4) continue
                if ((row[x] and 0x00f8f8f8) != 0 && ++lit >= width / 16) return depth
            }
        }
        return null
    }
    val top = edge(false) ?: return null
    val bottom = edge(true) ?: return null
    val border = minOf(top, bottom)
    if (border < 3) return original
    if (abs(top - bottom) > 2) return null
    return original * height / (height - 2 * border)
}

class PlayerActivity : ComponentActivity(), SurfaceHolder.Callback {
    private lateinit var media: Playback
    private lateinit var surface: SurfaceView
    private var player: MPVLib? = null
    private val timer = Handler(Looper.getMainLooper())
    private var position = 0L
    private var duration = 0L
    private var lastSave = 0L
    private var speed = 1.0
    private var volume = 100.0
    private var paused = false
    private var loaded = false
    private val tracks = mutableMapOf<String, String>()
    private val canPip get() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    private var videoAspect = 0f
    private var pipAspect = 0f
    private var sampling = false
    private val landscape get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    // Compose UI states
    private var titleText by mutableStateOf("")
    private var controlsShown by mutableStateOf(true)
    private var inPip by mutableStateOf(false)
    private var isLandscape by mutableStateOf(false)
    private var isPaused by mutableStateOf(false)
    private var isEof by mutableStateOf(false)
    private var isLoaded by mutableStateOf(false)
    private var positionMs by mutableLongStateOf(0L)
    private var durationMs by mutableLongStateOf(0L)
    private var dragging by mutableStateOf(false)
    private var dragPositionMs by mutableLongStateOf(0L)
    private var currentSpeed by mutableDoubleStateOf(1.0)
    private var holdSpeed by mutableStateOf<Double?>(null)
    private var hintText by mutableStateOf("正在加载…")
    private var hintLoading by mutableStateOf(true)
    private var activeSheet by mutableStateOf<PlayerSheet?>(null)
    private var sheetOptions by mutableStateOf<List<TrackOption>>(emptyList())
    private var sheetSelected by mutableStateOf("")
    private var stageHeightPx by mutableIntStateOf(0)
    private var panelHeightPx by mutableIntStateOf(0)
    private var controlsAlpha = 1f

    private val hide = Runnable { controls(false) }
    private val clearHint = Runnable {
        hintLoading = !loaded
        hintText = if (loaded) "" else "正在加载…"
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val selection = Backend.pending ?: run { finish(); return }
        media = selection
        Backend.pending = null
        position = media.startMs
        positionMs = position
        titleText = Uri.parse(media.url).lastPathSegment.orEmpty()
        isLandscape = landscape

        // 视频画面全屏出血延展到刘海区域，仅由 Compose 控制层做安全区避让
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.TRANSPARENT

        surface = SurfaceView(this)
        surface.holder.addCallback(this)

        val overlay = ComposeView(this).apply {
            setContent {
                MovieTheme(light = false) {
                    PlayerOverlay()
                }
            }
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(surface, FrameLayout.LayoutParams(-1, -1))
            addView(overlay, FrameLayout.LayoutParams(-1, -1))
        }
        setContentView(root)

        PlayerGestures(this, surface, { position }, ::seekTo, ::message,
            {
                if (activeSheet != null) {
                    activeSheet = null
                    controls(true)
                } else controls(!controlsShown)
            }, ::togglePause, ::holdFast) {
            volume = it.toDouble()
            player?.setPropertyDouble("volume", volume)
        }
        controls(true)
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        dragging = false
        syncSystemBars(controlsShown)
        placeSubtitles()
    }

    private fun rotate() {
        requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private fun controls(visible: Boolean) {
        timer.removeCallbacks(hide)
        val show = visible && !isInPictureInPictureMode
        controlsShown = show
        if (show && !paused && !dragging && activeSheet == null) {
            timer.postDelayed(hide, 3600)
        }
        syncSystemBars(show)
    }

    private fun syncSystemBars(show: Boolean) {
        if (isInPictureInPictureMode) return
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.apply {
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (show && !isLandscape) show(android.view.WindowInsets.Type.systemBars())
                else hide(android.view.WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (isLandscape || !show) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else 0
        }
    }

    private fun placeSubtitles() {
        val offset = when {
            stageHeightPx <= 0 -> if (isLandscape) 80 else 84
            panelHeightPx <= 0 -> 96
            else -> (100 - panelHeightPx * 100 / stageHeightPx).coerceIn(45, 96)
        }
        val bottom = if (inPip) ceil(50f * (1f - 1f / surface.scaleY)).toInt()
            else ((100 - offset) * controlsAlpha).toInt()
        player?.setPropertyInt("sub-pos", 100 - bottom)
    }

    private fun formatTime(ms: Long): String {
        val seconds = ms.coerceAtLeast(0) / 1000
        return if (seconds < 3600) "%02d:%02d".format(seconds / 60, seconds % 60)
        else "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    private fun message(text: String) {
        if (isInPictureInPictureMode) return
        hintLoading = false
        hintText = text
        timer.removeCallbacks(clearHint)
        timer.postDelayed(clearHint, 1100)
    }

    // 长按倍速：按住期间临时改 mpv 的速度，不写入 speed；松手、暂停、离开前台都回到原来的速度。
    private fun holdFast(start: Boolean): Boolean {
        if (!start) {
            if (holdSpeed == null) return false
            holdSpeed = null
            player?.setPropertyDouble("speed", speed)
            return true
        }
        if (!loaded || paused || inPip || activeSheet != null || holdSpeed != null) return false
        val fast = if (speed < 2.0) 2.0 else 3.0
        holdSpeed = fast
        controls(false)
        timer.removeCallbacks(clearHint)
        hintText = ""
        player?.setPropertyDouble("speed", fast)
        return true
    }

    private fun togglePause() {
        val mpv = player ?: return
        if (mpv.getPropertyBoolean("eof-reached") == true) {
            seekTo(0)
            paused = true
        }
        applyPaused(!paused)
        message(if (paused) "暂停" else "播放")
        controls(true)
    }

    private fun applyPaused(value: Boolean) {
        if (value) holdFast(false)
        paused = value
        isPaused = value
        player?.setPropertyBoolean("pause", value)
        isEof = value && player?.getPropertyBoolean("eof-reached") == true
        if (value) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            save()
        } else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun seekTo(target: Long) {
        if (duration <= 0) return
        val ms = target.coerceIn(0L, duration - 1)
        position = ms
        positionMs = ms
        player?.command(arrayOf("seek", (ms / 1000.0).toString(), "absolute+exact"))
        message(formatTime(ms))
    }

    private fun openSpeedSheet() {
        val options = listOf(0.5, 0.75, 1.0, 1.25, 1.5, 2.0)
        sheetOptions = options.map { value ->
            val label = value.toString().removeSuffix(".0") + "×"
            TrackOption(value.toString(), label, if (value == 1.0) "默认" else "")
        }
        sheetSelected = speed.toString()
        activeSheet = PlayerSheet.Speed
        controls(true)
    }

    private fun openTrackSheet(type: String) {
        val mpv = player ?: return
        val subtitle = type == "sub"
        val key = if (subtitle) "sid" else "aid"
        val list = mutableListOf<TrackOption>()
        if (subtitle) list.add(TrackOption("no", "关闭字幕"))
        for (i in 0 until (mpv.getPropertyInt("track-list/count") ?: 0)) {
            val path = "track-list/$i/"
            if (mpv.getPropertyString(path + "type") != type) continue
            val id = mpv.getPropertyInt(path + "id")?.toString() ?: continue
            val name = mpv.getPropertyString(path + "title")?.takeIf { it.isNotBlank() }
            val lang = mpv.getPropertyString(path + "lang")?.takeIf { it.isNotBlank() && it != "und" }
            val codec = mpv.getPropertyString(path + "codec")?.takeIf { it.isNotBlank() }?.uppercase()
            val primary = name ?: lang ?: if (subtitle) "字幕 $id" else "音轨 $id"
            val detail = listOfNotNull(
                if (name != null) lang else null,
                codec,
                "#$id"
            ).joinToString(" · ")
            list.add(TrackOption(id, primary, detail))
        }
        if (list.size <= (if (subtitle) 1 else 0)) {
            message(if (subtitle) "没有可用字幕" else "没有可用音轨")
            return
        }
        sheetOptions = list
        sheetSelected = mpv.getPropertyString(key).orEmpty()
        activeSheet = if (subtitle) PlayerSheet.Sub else PlayerSheet.Audio
        controls(true)
    }

    private fun applySheetSelection(sheet: PlayerSheet, option: TrackOption) {
        when (sheet) {
            PlayerSheet.Speed -> {
                val value = option.id.toDoubleOrNull() ?: return
                speed = value
                currentSpeed = value
                player?.setPropertyDouble("speed", value)
            }
            PlayerSheet.Audio -> {
                tracks["aid"] = option.id
                player?.setPropertyString("aid", option.id)
            }
            PlayerSheet.Sub -> {
                tracks["sid"] = option.id
                player?.setPropertyString("sid", option.id)
            }
        }
        activeSheet = null
        controls(true)
    }

    private fun smallWindow() {
        if (!canPip || isInPictureInPictureMode || !loaded || sampling) return
        val mpv = player ?: return
        val width = mpv.getPropertyInt("dwidth") ?: 0
        val height = mpv.getPropertyInt("dheight") ?: 0
        val rotation = mpv.getPropertyInt("video-out-params/rotate") ?: 0
        videoAspect = when {
            width <= 0 || height <= 0 -> 0f
            rotation % 180 == 0 -> width.toFloat() / height
            else -> height.toFloat() / width
        }
        samplePicture { aspect ->
            pipAspect = aspect ?: videoAspect
            if (!runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false)) {
                message("请允许画中画权限")
            }
        }
    }

    private fun pipParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        if (pipAspect > 0f) {
            val ratio = Rational((pipAspect * 10000).roundToInt(), 10000)
            builder.setAspectRatio(ratio.coerceIn(Rational(100, 239), Rational(239, 100)))
        }
        return builder.build()
    }

    // 只读视频层，不包含 Compose 控件。取样范围排除播放器因适配屏幕产生的黑边。
    private fun samplePicture(done: (Float?) -> Unit) {
        val w = surface.width
        val h = surface.height
        if (videoAspect <= 0f || w == 0 || h == 0 || !surface.holder.surface.isValid) {
            done(null)
            return
        }
        val x = ((w - h * videoAspect) / 2).roundToInt().coerceAtLeast(0)
        val y = ((h - w / videoAspect) / 2).roundToInt().coerceAtLeast(0)
        val bitmap = Bitmap.createBitmap(192, 144, Bitmap.Config.ARGB_8888)
        val current = player
        sampling = true
        try {
            PixelCopy.request(surface, Rect(x, y, w - x, h - y), bitmap, { result ->
                sampling = false
                val aspect = if (result == PixelCopy.SUCCESS) bitmap.pictureAspect(videoAspect) else null
                bitmap.recycle()
                if (current === player && !isFinishing && !isDestroyed) done(aspect)
            }, timer)
        } catch (_: IllegalArgumentException) {
            sampling = false
            bitmap.recycle()
            done(null)
        }
    }

    // 只裁去已确认的对称黑边，超过系统小窗比例上限时保留余下的黑边。
    private fun fitPicture() {
        val zoom = if (inPip && videoAspect > 0f && surface.height > 0) {
            (minOf(pipAspect, surface.width.toFloat() / surface.height) / videoAspect).coerceAtLeast(1f)
        } else 1f
        surface.scaleX = zoom
        surface.scaleY = zoom
        placeSubtitles()
    }

    private val checkPicture = object : Runnable {
        override fun run() {
            if (!inPip) return
            if (loaded && !paused && !sampling) samplePicture { aspect ->
                if (isInPictureInPictureMode && aspect != null && abs(aspect - pipAspect) > .04f) {
                    pipAspect = aspect
                    fitPicture()
                    // 厂商窗口管理器可能拒绝在播放中改变小窗比例，此时保留当前窗口。
                    try {
                        setPictureInPictureParams(pipParams())
                    } catch (error: IllegalArgumentException) {
                        Log.w("MovieDB", "画中画比例调整失败", error)
                    }
                }
            }
            timer.postDelayed(this, 1500)
        }
    }

    override fun onPictureInPictureModeChanged(small: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(small, config)
        inPip = small
        if (small) holdFast(false)
        timer.removeCallbacks(checkPicture)
        fitPicture()
        if (small) {
            timer.postDelayed(checkPicture, 1500)
            activeSheet = null
            hintText = ""
            hintLoading = false
        }
        controls(!small)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val mpv = MPVLib.create(this) ?: run {
            Toast.makeText(this, "播放器启动失败", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        player = mpv
        loaded = false
        isLoaded = false
        mpv.setOptionString("config", "no")
        mpv.setOptionString("msg-level", "all=no")
        mpv.setOptionString("vo", "gpu")
        mpv.setOptionString("gpu-context", "android")
        mpv.setOptionString("hwdec", if (Build.HARDWARE.startsWith("ranchu")) "no" else "mediacodec-copy")
        mpv.setOptionString("demuxer-max-bytes", "24MiB")
        mpv.setOptionString("keep-open", "yes")
        mpv.setOptionString("start", (position / 1000.0).toString())
        mpv.init()
        mpv.requestLogMessages("no")
        mpv.addObserver(object : MPVLib.EventObserver {
            override fun eventEndFile(reason: Int, error: Int) {
                if (error < 0) timer.post {
                    if (player === mpv && !isFinishing) {
                        Toast.makeText(this@PlayerActivity, "视频读取失败，请检查网盘连接。", Toast.LENGTH_LONG).show()
                        finish()
                    }
                }
            }
        })
        mpv.attachSurface(holder.surface)
        mpv.setPropertyDouble("speed", speed)
        mpv.setPropertyDouble("volume", volume)
        applyPaused(paused)
        mpv.command(arrayOf("loadfile", media.url))
        timer.post(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            val mpv = player ?: return
            val pos = mpv.getPropertyDouble("time-pos")
            val length = mpv.getPropertyDouble("duration")
            if (pos != null && length != null && length > 0.0) {
                if (!loaded) {
                    loaded = true
                    isLoaded = true
                    if (hintLoading) {
                        hintText = ""
                        hintLoading = false
                    }
                    val subs = JSONArray(media.subtitles)
                    for (i in 0 until subs.length()) {
                        mpv.command(arrayOf("sub-add", subs.getString(i), if (i == 0) "select" else "auto"))
                    }
                    tracks.forEach { (key, value) -> mpv.setPropertyString(key, value) }
                    placeSubtitles()
                }
                position = (pos * 1000).toLong()
                duration = (length * 1000).toLong()
                positionMs = position
                durationMs = duration
                if (mpv.getPropertyBoolean("eof-reached") == true && !paused) {
                    applyPaused(true)
                    controls(true)
                }
                if (abs(position - lastSave) >= 3000) {
                    save()
                    if (BuildConfig.BUILD_TYPE == "smoke") {
                        val size = mpv.getPropertyInt("width")
                        val codec = mpv.getPropertyString("audio-codec-name")
                        val drops = mpv.getPropertyInt("frame-drop-count")
                        val decoderDrops = mpv.getPropertyInt("decoder-frame-drop-count")
                        Log.i("MovieDB", "mpv $size px, audio=$codec, position=$position ms, drops=$drops, decoder=$decoderDrops, speed=${holdSpeed ?: speed}, tracks=$tracks")
                    }
                }
            }
            timer.postDelayed(this, 350)
        }
    }

    private fun save() {
        if (loaded && position != lastSave) {
            Backend.update(media, position)
            lastSave = position
        }
    }

    override fun onPause() {
        holdFast(false)
        super.onPause()
    }

    override fun onStop() {
        if (player != null) applyPaused(true)
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        if (paused) controls(true)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        player?.setPropertyString("android-surface-size", "${width}x${height}")
        // 暂停时没有下一帧刷新 EGL 缓冲区，等尺寸稳定后用空 OSD 触发重绘，不重新读流。
        timer.removeCallbacks(refreshPausedSurface)
        if (loaded && paused) timer.postDelayed(refreshPausedSurface, 100)
        fitPicture()
    }

    private val refreshPausedSurface = Runnable {
        if (paused) player?.command(arrayOf("show-text", " ", "1"))
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        holdFast(false)
        timer.removeCallbacks(refreshPausedSurface)
        timer.removeCallbacks(tick)
        save()
        val mpv = player
        player = null
        mpv?.detachSurface()
        mpv?.destroy()
    }

    override fun onDestroy() {
        timer.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Jetpack Compose 沉浸式控制层
    // ------------------------------------------------------------------

    @Composable
    private fun PlayerOverlay() {
        val animate = motionEnabled()
        val showBars = controlsShown && !inPip
        val alphaProgress by animateFloatAsState(
            targetValue = if (showBars) 1f else 0f,
            animationSpec = tween(if (!animate) 0 else if (showBars) 150 else 110),
            label = "controls-alpha"
        )
        LaunchedEffect(alphaProgress, panelHeightPx, stageHeightPx, isLandscape) {
            controlsAlpha = alphaProgress
            placeSubtitles()
        }

        BackHandler(enabled = activeSheet != null) {
            activeSheet = null
            controls(true)
        }

        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .onSizeChanged { stageHeightPx = it.height }
        ) {
            val spacious = maxWidth >= 840.dp && maxHeight >= 480.dp
            val showSkip = maxWidth >= 540.dp
            val edge = if (spacious) 28.dp else 16.dp
            val enterDur = if (animate) 150 else 0
            val exitDur = if (animate) 110 else 0

            // 顶部沉浸栏：与底部控制栏严格共享同一左右边距 edge
            AnimatedVisibility(
                visible = showBars,
                modifier = Modifier.align(Alignment.TopCenter),
                enter = fadeIn(tween(enterDur)) + slideInVertically(tween(enterDur)) { -it / 5 },
                exit = fadeOut(tween(exitDur)) + slideOutVertically(tween(exitDur)) { -it / 5 }
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(.78f),
                                .62f to Color.Black.copy(.34f),
                                1f to Color.Transparent
                            )
                        )
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .topSafePadding()
                        .padding(horizontal = edge, vertical = if (spacious) 14.dp else 8.dp)
                        .padding(bottom = 18.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PlayerIconButton("back", "返回", spacious) { finish() }
                        Text(
                            titleText,
                            Modifier.weight(1f),
                            color = Color.White,
                            style = if (spacious) MaterialTheme.typography.titleMedium else listTitleStyle,
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis
                        )
                        if (canPip) {
                            PlayerIconButton("pip", "画中画", spacious, enabled = isLoaded) {
                                controls(true)
                                smallWindow()
                            }
                        }
                        PlayerIconButton("rotate", "旋转屏幕", spacious) {
                            controls(true)
                            rotate()
                        }
                    }
                }
            }

            // 底部沉浸控制栏
            AnimatedVisibility(
                visible = showBars,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(tween(enterDur)) + slideInVertically(tween(enterDur)) { it / 5 },
                exit = fadeOut(tween(exitDur)) + slideOutVertically(tween(exitDur)) { it / 5 }
            ) {
                val activePos = if (dragging) dragPositionMs else positionMs
                val ratio = if (durationMs > 0L) (activePos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                val totalLabel = if (durationMs > 0) formatTime(durationMs) else "--:--"
                val speedLabel = currentSpeed.toString().removeSuffix(".0") + "×"

                Column(
                    Modifier
                        .fillMaxWidth()
                        .onSizeChanged { panelHeightPx = it.height }
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                .35f to Color.Black.copy(.42f),
                                1f to Color.Black.copy(.84f)
                            )
                        )
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                        .padding(horizontal = edge)
                        .padding(top = 24.dp, bottom = if (spacious) 20.dp else 12.dp),
                    verticalArrangement = Arrangement.spacedBy(if (spacious) 8.dp else 4.dp)
                ) {
                    // 细轨进度条 + 窄屏时间行
                    if (!showSkip) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                formatTime(activePos),
                                color = Color.White,
                                style = MaterialTheme.typography.bodySmall.tabular,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                totalLabel,
                                color = Color.White.copy(.72f),
                                style = MaterialTheme.typography.bodySmall.tabular
                            )
                        }
                    }

                    Slider(
                        value = ratio,
                        onValueChange = { value ->
                            if (durationMs <= 0L) return@Slider
                            if (!dragging) {
                                dragging = true
                                timer.removeCallbacks(hide)
                            }
                            dragPositionMs = (durationMs * value.toDouble()).roundToLong()
                        },
                        onValueChangeFinished = {
                            if (dragging) {
                                seekTo(dragPositionMs)
                                dragging = false
                                controls(true)
                            }
                        },
                        enabled = durationMs > 0L,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .semantics { contentDescription = "播放进度" },
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color.White,
                            inactiveTrackColor = Color.White.copy(.28f),
                            disabledThumbColor = Color.White.copy(.45f),
                            disabledActiveTrackColor = Color.White.copy(.35f),
                            disabledInactiveTrackColor = Color.White.copy(.18f)
                        )
                    )

                    // 主操作栏
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (spacious) 10.dp else 6.dp)
                    ) {
                        // 正圆白色播放 / 暂停主钮（播放三角光学右移 1.5dp）
                        val showPlay = isPaused || isEof
                        val playLabel = if (isEof) "重播" else if (isPaused) "继续" else "暂停"
                        val playSize = if (spacious) 48.dp else 44.dp
                        Box(
                            Modifier
                                .size(MovieLayout.touch)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { togglePause() }
                                .semantics { contentDescription = playLabel },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier.size(playSize).clip(CircleShape).background(Color.White),
                                contentAlignment = Alignment.Center
                            ) {
                                Glyph(
                                    if (showPlay) "play" else "pause",
                                    Color.Black,
                                    Modifier.size(if (spacious) 22.dp else 20.dp)
                                        .offset(x = if (showPlay) 1.5.dp else 0.dp)
                                )
                            }
                        }

                        if (showSkip) {
                            PlayerSkipButton(-10, spacious) {
                                controls(true)
                                seekTo(position - 10_000L)
                            }
                            PlayerSkipButton(10, spacious) {
                                controls(true)
                                seekTo(position + 10_000L)
                            }
                            Text(
                                "${formatTime(activePos)} / $totalLabel",
                                Modifier.padding(start = if (spacious) 8.dp else 4.dp),
                                color = Color.White.copy(.92f),
                                style = (if (spacious) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodySmall).tabular,
                                maxLines = 1
                            )
                        }

                        Spacer(Modifier.weight(1f))

                        PlayerPillButton(
                            label = speedLabel,
                            description = "播放速度 $speedLabel",
                            spacious = spacious,
                            tabular = true
                        ) {
                            controls(true)
                            openSpeedSheet()
                        }

                        if (spacious) {
                            PlayerPillButton(label = "音轨", icon = "audio", description = "切换音轨", spacious = true) {
                                controls(true)
                                openTrackSheet("audio")
                            }
                            PlayerPillButton(label = "字幕", icon = "captions", description = "切换字幕", spacious = true) {
                                controls(true)
                                openTrackSheet("sub")
                            }
                        } else {
                            PlayerIconButton("audio", "音轨", spacious = false) {
                                controls(true)
                                openTrackSheet("audio")
                            }
                            PlayerIconButton("captions", "字幕", spacious = false) {
                                controls(true)
                                openTrackSheet("sub")
                            }
                        }
                    }
                }
            }

            // 长按倍速：顶部居中，不挡人脸和字幕；三个箭头依次亮起
            AnimatedVisibility(
                visible = holdSpeed != null,
                modifier = Modifier.align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    .padding(top = 20.dp),
                enter = fadeIn(tween(if (animate) 120 else 0)) + slideInVertically(tween(if (animate) 180 else 0)) { -it / 2 },
                exit = fadeOut(tween(if (animate) 140 else 0)) + slideOutVertically(tween(if (animate) 140 else 0)) { -it / 2 }
            ) {
                // 退场时 holdSpeed 已清空，保留最后一次的数字
                val shown = remember { holdSpeed ?: 2.0 }
                val phase by rememberInfiniteTransition(label = "hold").animateFloat(
                    0f, 3f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "hold-phase")
                Row(
                    Modifier
                        .clip(CircleShape)
                        .background(Color(0xff212529).copy(.88f))
                        .border(Dp.Hairline, Color.White.copy(.16f), CircleShape)
                        .padding(start = 18.dp, end = 12.dp, top = 9.dp, bottom = 9.dp)
                        .semantics { contentDescription = "正在以 ${shown.toInt()} 倍速播放，松手恢复" },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${shown.toInt()}×", color = Color.White, fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelLarge.tabular)
                    Spacer(Modifier.width(6.dp))
                    repeat(3) { index ->
                        val lit = if (animate) 1f - ((phase - index + 3f) % 3f) / 3f else 1f
                        Glyph("next", Color.White, Modifier.size(14.dp).alpha(.25f + .75f * lit))
                    }
                }
            }

            // 中央手势与加载反馈毛玻璃胶囊（tnum + 圆角）
            AnimatedVisibility(
                visible = !inPip && hintText.isNotEmpty(),
                modifier = Modifier.align(Alignment.Center),
                enter = fadeIn(tween(if (animate) 120 else 0)),
                exit = fadeOut(tween(if (animate) 120 else 0))
            ) {
                Row(
                    Modifier
                        .clip(CircleShape)
                        .background(Color(0xff212529).copy(.88f))
                        .border(Dp.Hairline, Color.White.copy(.16f), CircleShape)
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        hintText,
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge.tabular,
                        maxLines = 1
                    )
                }
            }

            // 倍速 / 音轨 / 字幕选择浮层（严格同心圆角：外 24dp - padding 16dp = 内 8dp）
            val sheet = activeSheet
            AnimatedVisibility(
                visible = !inPip && sheet != null,
                enter = fadeIn(tween(if (animate) 150 else 0)),
                exit = fadeOut(tween(if (animate) 110 else 0))
            ) {
                if (sheet != null) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(.48f))
                            .clickable(remember { MutableInteractionSource() }, null) {
                                activeSheet = null
                                controls(true)
                            }
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val sheetTitle = when (sheet) {
                            PlayerSheet.Speed -> "播放速度"
                            PlayerSheet.Audio -> "音轨"
                            PlayerSheet.Sub -> "字幕"
                        }
                        Column(
                            Modifier
                                .widthIn(max = 360.dp)
                                .fillMaxWidth()
                                .heightIn(max = 420.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(Color(0xff212529).copy(.96f))
                                .border(Dp.Hairline, Color.White.copy(.14f), RoundedCornerShape(24.dp))
                                .clickable(remember { MutableInteractionSource() }, null) {}
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    sheetTitle,
                                    Modifier.weight(1f),
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Box(
                                    Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(.10f))
                                        .clickable(role = Role.Button) {
                                            activeSheet = null
                                            controls(true)
                                        }
                                        .semantics { contentDescription = "关闭" },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Glyph("close", Color.White, Modifier.size(16.dp))
                                }
                            }
                            HorizontalDivider(thickness = Dp.Hairline, color = Color.White.copy(.10f))
                            Column(
                                Modifier.verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                sheetOptions.forEach { option ->
                                    val selected = option.id == sheetSelected
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 44.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (selected) Color.White.copy(.14f) else Color.Transparent)
                                            .clickable { applySheetSelection(sheet, option) }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                option.title,
                                                color = Color.White,
                                                style = if (sheet == PlayerSheet.Speed) MaterialTheme.typography.bodyMedium.tabular
                                                else MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (option.detail.isNotBlank()) {
                                                Text(
                                                    option.detail,
                                                    color = Color.White.copy(.68f),
                                                    style = MaterialTheme.typography.bodySmall.mono,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        if (selected) {
                                            Glyph("check", Color.White, Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun PlayerIconButton(
        icon: String,
        label: String,
        spacious: Boolean,
        enabled: Boolean = true,
        onClick: () -> Unit
    ) {
        val touchSize = if (spacious) 52.dp else MovieLayout.touch
        val circleSize = if (spacious) 44.dp else 40.dp
        Box(
            Modifier
                .size(touchSize)
                .clip(CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .size(circleSize)
                    .clip(CircleShape)
                    .background(Color.White.copy(if (enabled) .12f else .05f)),
                contentAlignment = Alignment.Center
            ) {
                Glyph(icon, Color.White.copy(if (enabled) 1f else .4f), Modifier.size(20.dp))
            }
        }
    }

    @Composable
    private fun PlayerSkipButton(seconds: Int, spacious: Boolean, onClick: () -> Unit) {
        val forward = seconds > 0
        val label = (if (forward) "前进" else "后退") + " ${abs(seconds)} 秒"
        val touchSize = if (spacious) 52.dp else MovieLayout.touch
        val numSize = with(LocalDensity.current) { 9.dp.toSp() }
        Box(
            Modifier
                .size(touchSize)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center
        ) {
            Glyph(if (forward) "skip-forward" else "skip-back", Color.White, Modifier.size(26.dp))
            Text(
                abs(seconds).toString(),
                Modifier.offset(y = 1.dp),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall.tabular.copy(
                    fontSize = numSize,
                    lineHeight = numSize,
                    fontWeight = FontWeight.Bold
                )
            )
        }
    }

    @Composable
    private fun PlayerPillButton(
        label: String,
        description: String,
        spacious: Boolean,
        icon: String = "",
        tabular: Boolean = false,
        onClick: () -> Unit
    ) {
        Row(
            Modifier
                .heightIn(min = if (spacious) 42.dp else 38.dp)
                .clip(CircleShape)
                .background(Color.White.copy(.14f))
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = if (spacious) 14.dp else 12.dp, vertical = 8.dp)
                .semantics { contentDescription = description },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (icon.isNotBlank()) {
                Glyph(icon, Color.White, Modifier.size(18.dp))
            }
            Text(
                label,
                color = Color.White,
                style = if (tabular) MaterialTheme.typography.labelLarge.tabular else MaterialTheme.typography.labelLarge,
                maxLines = 1
            )
        }
    }
}
