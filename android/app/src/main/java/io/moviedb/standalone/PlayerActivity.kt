package io.moviedb.standalone

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.util.Log
import android.util.Rational
import android.view.*
import android.widget.*
import dev.jdtech.mpv.MPVLib
import org.json.JSONArray
import kotlin.math.abs

class PlayerActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var media: Playback
    private var player: MPVLib? = null
    private val timer = Handler(Looper.getMainLooper())
    private var position = 0L
    private var duration = 0L
    private var lastSave = 0L
    private var dragging = false
    private var controlsShown = true
    private var controlsMotion: ValueAnimator? = null
    private var speed = 1.0
    private var volume = 100.0
    private var paused = false
    private var loaded = false
    private val tracks = mutableMapOf<String, String>()
    private lateinit var seek: SeekBar
    private lateinit var pause: Button
    private lateinit var clock: TextView
    private lateinit var hint: TextView
    private lateinit var panel: LinearLayout
    private lateinit var header: LinearLayout
    private lateinit var speedButton: Button
    private lateinit var stage: FrameLayout
    private lateinit var playIcon: ImageButton
    private val landscape get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private val hide = Runnable { controls(false) }
    private val clearHint = Runnable { hint.visibility = View.GONE }
    private val canPip get() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    private fun dp(size: Int) = (size * resources.displayMetrics.density).toInt()

    private fun button(label: String, click: () -> Unit) = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 14f
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(9), 0, dp(9), 0)
        setOnClickListener { controls(true); click() }
    }

    private fun row() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), 0, dp(6), 0)
    }

    private fun shade(top: Boolean) = GradientDrawable(
        if (top) GradientDrawable.Orientation.TOP_BOTTOM else GradientDrawable.Orientation.BOTTOM_TOP,
        intArrayOf(0xe6000000.toInt(), 0x66000000)
    )

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val selection = Backend.pending ?: run { finish(); return }
        media = selection
        Backend.pending = null
        position = media.startMs
        val surface = SurfaceView(this)
        surface.holder.addCallback(this)
        hint = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0xBB111111.toInt())
            setPadding(dp(16), dp(10), dp(16), dp(10))
            text = "正在加载…"
        }
        stage = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(surface, FrameLayout.LayoutParams(-1, -1))
            addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
        buildControls()
        showContent(stage)
        PlayerGestures(this, surface, { position }, ::seekTo, ::message,
            { controls(!controlsShown) }, ::togglePause) {
            volume = it.toDouble()
            player?.setPropertyDouble("volume", volume)
        }
        controls(true)
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        if (!::panel.isInitialized) return
        controlsMotion?.cancel()
        stage.removeView(header)
        stage.removeView(panel)
        dragging = false
        buildControls()
        controls(controlsShown, animate = false)
    }

    private fun rotate() {
        requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private fun buildControls() {
        val title = Uri.parse(media.url).lastPathSegment.orEmpty()
        header = if (landscape) landscapeHeader(title) else row().apply {
            background = shade(true)
            addView(button("返回") { finish() })
            addView(TextView(context).apply {
                text = title
                setSingleLine()
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setTextColor(Color.WHITE)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (canPip) addView(button("小窗") { smallWindow() })
            addView(button("旋转", ::rotate))
        }
        pause = button("暂停") { togglePause() }
        clock = TextView(this).apply { setTextColor(Color.WHITE); textSize = 12f }
        seek = SeekBar(this).apply {
            max = 10000
            contentDescription = "播放进度"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(view: SeekBar) {
                    dragging = true
                    timer.removeCallbacks(hide)
                }
                override fun onProgressChanged(view: SeekBar, value: Int, user: Boolean) {
                    if (user) clock.text = getString(R.string.playback_time, time(duration * value / max), time(duration))
                }
                override fun onStopTrackingTouch(view: SeekBar) {
                    seekTo(duration * view.progress / max)
                    dragging = false
                    controls(true)
                }
            })
        }
        speedButton = button(speed.toString().removeSuffix(".0") + "×") { speeds() }
        panel = if (landscape) landscapePanel() else LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shade(false)
            addView(row().apply {
                addView(seek, LinearLayout.LayoutParams(0, dp(40), 1f))
                addView(clock)
                setPadding(0, 0, dp(16), 0)
            })
            addView(row().apply {
                for (item in listOf(pause, speedButton, button("音轨") { selectTrack("audio") },
                        button("字幕") { selectTrack("sub") })) {
                    addView(item, LinearLayout.LayoutParams(0, dp(48), 1f))
                }
            })
        }
        updatePlayButton()
        stage.addView(header, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        stage.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeSubtitles() }
    }

    private val spacious get() = resources.configuration.screenWidthDp >= 840 &&
        resources.configuration.screenHeightDp >= 480

    private fun icon(label: String, image: Int, size: Int = 24, action: () -> Unit) =
        ImageButton(this, null, android.R.attr.borderlessButtonStyle).apply {
            contentDescription = label
            setImageResource(image)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val box = if (spacious) 56 else 48
            val inset = dp((box - size) / 2)
            setPadding(inset, inset, inset, inset)
            layoutParams = LinearLayout.LayoutParams(dp(box), dp(box))
            setOnClickListener { controls(true); action() }
        }

    private fun skipButton(seconds: Int) = FrameLayout(this).apply {
        val forward = seconds > 0
        val arrow = if (forward) R.drawable.lucide_rotate_cw else R.drawable.lucide_rotate_ccw
        val label = (if (forward) "前进" else "后退") + " ${abs(seconds)} 秒"
        val control = icon(label, arrow, 28) { seekTo(position + seconds * 1000L) }
        layoutParams = control.layoutParams
        addView(control, FrameLayout.LayoutParams(-1, -1))
        addView(TextView(context).apply {
            text = abs(seconds).toString()
            setTextColor(Color.WHITE)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10f)
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun fade(top: Boolean) = GradientDrawable(
        if (top) GradientDrawable.Orientation.TOP_BOTTOM else GradientDrawable.Orientation.BOTTOM_TOP,
        intArrayOf(0xdb000000.toInt(), 0x80000000.toInt(), Color.TRANSPARENT)
    )

    private fun landscapeHeader(title: String) = row().apply {
        background = fade(true)
        val edge = dp(if (spacious) 24 else 8)
        setPadding(edge, edge / 2, edge, edge)
        addView(icon("返回", R.drawable.lucide_chevron_left) { finish() })
        addView(TextView(context).apply {
            text = title
            textSize = if (spacious) 20f else 16f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(Color.WHITE)
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (canPip) addView(icon("小窗", R.drawable.lucide_picture_in_picture_2, action = ::smallWindow))
        addView(icon("旋转", R.drawable.lucide_rotate_cw_square, action = ::rotate))
    }

    private fun landscapePanel() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = fade(false)
        val edge = dp(if (spacious) 40 else 16)
        setPadding(edge, edge / 2, edge, if (spacious) dp(28) else dp(8))
        seek.setPadding(dp(6), 0, dp(6), 0)
        seek.thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setSize(dp(12), dp(12))
        }
        seek.thumbOffset = dp(6)
        addView(seek, LinearLayout.LayoutParams(-1, dp(44)))
        addView(row().apply {
            setPadding(0, 0, 0, 0)
            playIcon = icon("暂停", R.drawable.lucide_pause, 26, ::togglePause).apply {
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(0x44000000),
                    GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }, null)
            }
            addView(playIcon)
            if (resources.configuration.screenWidthDp >= 540) {
                addView(skipButton(-10).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginStart = dp(if (spacious) 16 else 4)
                })
                addView(skipButton(10))
            }
            clock.textSize = if (spacious) 16f else 13f
            clock.fontFeatureSettings = "tnum"
            clock.setPadding(dp(if (spacious) 16 else 6), 0, 0, 0)
            clock.setSingleLine()
            addView(clock, LinearLayout.LayoutParams(0, -2, 1f))
            speedButton.textSize = if (spacious) 18f else 15f
            speedButton.contentDescription = "播放速度"
            addView(speedButton, LinearLayout.LayoutParams(-2, dp(48)))
            fun track(label: String, image: Int, type: String) {
                if (spacious) addView(button(label) { selectTrack(type) }.apply {
                    setCompoundDrawablesWithIntrinsicBounds(image, 0, 0, 0)
                    compoundDrawablePadding = dp(8)
                    textSize = 16f
                    setPadding(dp(16), 0, dp(16), 0)
                }) else addView(icon(label, image) { selectTrack(type) })
            }
            track("音轨", R.drawable.lucide_audio_lines, "audio")
            track("字幕", R.drawable.lucide_captions, "sub")
        })
    }

    private fun updatePlayButton(replay: Boolean = player?.getPropertyBoolean("eof-reached") == true) {
        val label = if (replay) "重播" else if (paused) "继续" else "暂停"
        if (landscape) {
            playIcon.contentDescription = label
            playIcon.setImageResource(if (paused || replay) R.drawable.lucide_play else R.drawable.lucide_pause)
        } else pause.text = label
    }

    private fun controls(visible: Boolean, animate: Boolean = true) {
        timer.removeCallbacks(hide)
        val show = visible && !isInPictureInPictureMode
        val target = if (show) 1f else 0f
        val changed = show != controlsShown
        controlsShown = show
        if (!animate || isInPictureInPictureMode || !ValueAnimator.areAnimatorsEnabled()) {
            controlsMotion?.cancel()
            renderControls(target)
        } else if (changed) {
            controlsMotion?.cancel()
            controlsMotion = ValueAnimator.ofFloat(panel.alpha, target).apply {
                duration = if (show) 150L else 110L
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { renderControls(it.animatedValue as Float) }
                start()
            }
        }
        if (show && !paused && !dragging) timer.postDelayed(hide, 3600)
        if (Build.VERSION.SDK_INT >= 30 && !isInPictureInPictureMode) {
            window.insetsController?.apply {
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (show && !landscape) show(WindowInsets.Type.systemBars()) else hide(WindowInsets.Type.systemBars())
            }
        } else if (Build.VERSION.SDK_INT < 30) {
            window.decorView.systemUiVisibility = if (landscape) View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else 0
        }
    }

    private fun renderControls(amount: Float) {
        val shift = dp(8) * (1f - amount)
        header.translationY = -shift
        panel.translationY = shift
        header.alpha = amount
        panel.alpha = amount
        header.visibility = if (amount == 0f) View.INVISIBLE else View.VISIBLE
        panel.visibility = header.visibility
        placeSubtitles()
    }

    private fun placeSubtitles() {
        val offset = when {
            !landscape -> 84
            stage.height == 0 -> 80
            else -> (100 - panel.height * 100 / stage.height).coerceIn(45, 100)
        }
        player?.setPropertyInt("sub-pos", 100 - ((100 - offset) * panel.alpha).toInt())
    }

    private fun time(ms: Long): String {
        val seconds = ms.coerceAtLeast(0) / 1000
        return if (seconds < 3600) "%02d:%02d".format(seconds / 60, seconds % 60)
        else "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    private fun message(text: String) {
        if (isInPictureInPictureMode) return
        hint.text = text
        hint.visibility = View.VISIBLE
        timer.removeCallbacks(clearHint)
        timer.postDelayed(clearHint, 1100)
    }

    private fun togglePause() {
        val mpv = player ?: return
        if (mpv.getPropertyBoolean("eof-reached") == true) {
            seekTo(0)
            paused = true
        }
        setPaused(!paused)
        message(if (paused) "暂停" else "播放")
        controls(true)
    }

    private fun setPaused(value: Boolean) {
        paused = value
        player?.setPropertyBoolean("pause", value)
        updatePlayButton(value && player?.getPropertyBoolean("eof-reached") == true)
        if (value) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            save()
        } else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun seekTo(target: Long) {
        if (duration <= 0) return
        val ms = target.coerceIn(0L, duration - 1)
        player?.command(arrayOf("seek", (ms / 1000.0).toString(), "absolute+exact"))
        message(time(ms))
    }

    private fun speeds() {
        val options = listOf(0.5, 0.75, 1.0, 1.25, 1.5, 2.0)
        val labels = options.map { it.toString().removeSuffix(".0") + "×" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("播放速度")
            .setSingleChoiceItems(labels, options.indexOf(speed)) { dialog, which ->
                speed = options[which]
                player?.setPropertyDouble("speed", speed)
                speedButton.text = labels[which]
                dialog.dismiss()
                controls(true)
            }.show()
    }

    private fun selectTrack(type: String) {
        val mpv = player ?: return
        val subtitle = type == "sub"
        val key = if (subtitle) "sid" else "aid"
        val list = mutableListOf<Pair<String, String>>()
        if (subtitle) list.add("no" to "关闭字幕")
        for (i in 0 until (mpv.getPropertyInt("track-list/count") ?: 0)) {
            val path = "track-list/$i/"
            if (mpv.getPropertyString(path + "type") != type) continue
            val id = mpv.getPropertyInt(path + "id")?.toString() ?: continue
            val label = listOf("title", "lang", "codec").mapNotNull { mpv.getPropertyString(path + it) }
                .filter { it.isNotBlank() && it != "und" }.joinToString(" · ")
            list.add(id to "$id    $label")
        }
        if (list.size <= (if (subtitle) 1 else 0)) {
            message(if (subtitle) "没有可用字幕" else "没有可用音轨")
            return
        }
        val current = mpv.getPropertyString(key)
        AlertDialog.Builder(this).setTitle(if (subtitle) "字幕" else "音轨")
            .setSingleChoiceItems(list.map { it.second }.toTypedArray(), list.indexOfFirst { it.first == current }) { dialog, index ->
                tracks[key] = list[index].first
                mpv.setPropertyString(key, list[index].first)
                dialog.dismiss()
                controls(true)
            }.show()
    }

    private fun smallWindow() {
        if (!canPip || isInPictureInPictureMode || !loaded) return
        val options = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
        if (!runCatching { enterPictureInPictureMode(options) }.getOrDefault(false)) message("请允许画中画权限")
    }

    override fun onPictureInPictureModeChanged(small: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(small, config)
        if (!::panel.isInitialized) return
        if (small) hint.visibility = View.GONE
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
        setPaused(paused)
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
                    hint.visibility = View.GONE
                    val subs = JSONArray(media.subtitles)
                    for (i in 0 until subs.length()) {
                        mpv.command(arrayOf("sub-add", subs.getString(i), if (i == 0) "select" else "auto"))
                    }
                    tracks.forEach { (key, value) -> mpv.setPropertyString(key, value) }
                    placeSubtitles()
                }
                position = (pos * 1000).toLong()
                duration = (length * 1000).toLong()
                if (!dragging) {
                    seek.progress = (10000 * pos / length).toInt()
                    clock.text = getString(R.string.playback_time, time(position), time(duration))
                }
                if (mpv.getPropertyBoolean("eof-reached") == true && !paused) {
                    setPaused(true)
                    controls(true)
                }
                if (abs(position - lastSave) >= 3000) {
                    save()
                    if (BuildConfig.BUILD_TYPE == "smoke") {
                        val size = mpv.getPropertyInt("width")
                        val codec = mpv.getPropertyString("audio-codec-name")
                        val drops = mpv.getPropertyInt("frame-drop-count")
                        val decoderDrops = mpv.getPropertyInt("decoder-frame-drop-count")
                        Log.i("MovieDB", "mpv $size px, audio=$codec, position=$position ms, drops=$drops, decoder=$decoderDrops, speed=$speed, tracks=$tracks")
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

    override fun onStop() {
        if (player != null) setPaused(true)
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        if (::panel.isInitialized && paused) controls(true)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        player?.setPropertyString("android-surface-size", "${width}x${height}")
        placeSubtitles()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        timer.removeCallbacks(tick)
        save()
        val mpv = player
        player = null
        mpv?.detachSurface()
        mpv?.destroy()
    }

    override fun onDestroy() {
        controlsMotion?.cancel()
        timer.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
