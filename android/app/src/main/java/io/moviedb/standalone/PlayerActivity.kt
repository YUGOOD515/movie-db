package io.moviedb.standalone

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.*
import android.widget.*
import dev.jdtech.mpv.MPVLib
import org.json.JSONArray

class PlayerActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var media: Playback
    private var player: MPVLib? = null
    private val timer = Handler(Looper.getMainLooper())
    private var lastPosition = 0L
    private var lastSave = 0L
    private var dragging = false
    private lateinit var seek: SeekBar
    private lateinit var pause: Button
    private lateinit var clock: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val selection = Backend.pending
        if (selection == null) {
            finish()
            return
        }
        media = selection
        Backend.pending = null
        lastPosition = selection.startMs
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val surface = SurfaceView(this)
        surface.holder.addCallback(this)
        pause = Button(this).apply {
            text = "暂停"
            setOnClickListener { player?.command(arrayOf("cycle", "pause")) }
        }
        clock = TextView(this)
        seek = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(view: SeekBar) { dragging = true }
                override fun onProgressChanged(view: SeekBar, value: Int, user: Boolean) {}
                override fun onStopTrackingTouch(view: SeekBar) {
                    player?.command(arrayOf("seek", (view.progress / 10.0).toString(), "absolute-percent+exact"))
                    dragging = false
                }
            })
        }
        val controls = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Button(context).apply {
                text = "返回"
                setOnClickListener { finish() }
            })
            addView(clock)
            addView(seek, LinearLayout.LayoutParams(0, -2, 1f))
            addView(pause)
        }
        showContent(FrameLayout(this).apply {
            addView(surface, FrameLayout.LayoutParams(-1, -1))
            addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        })
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val mpv = MPVLib.create(this) ?: run {
            Toast.makeText(this, "播放器启动失败", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        player = mpv
        mpv.setOptionString("config", "no")
        mpv.setOptionString("msg-level", "all=no")
        mpv.setOptionString("vo", "gpu")
        mpv.setOptionString("gpu-context", "android")
        mpv.setOptionString("hwdec", if (android.os.Build.HARDWARE.startsWith("ranchu")) "no" else "mediacodec-copy")
        mpv.setOptionString("demuxer-max-bytes", "24MiB")
        mpv.setOptionString("keep-open", "yes")
        mpv.setOptionString("start", (lastPosition / 1000.0).toString())
        mpv.init()
        mpv.requestLogMessages("no")
        mpv.attachSurface(holder.surface)
        mpv.command(arrayOf("loadfile", media.url))
        val subtitles = JSONArray(media.subtitles)
        for (i in 0 until subtitles.length()) mpv.command(arrayOf("sub-add", subtitles.getString(i), "auto"))
        timer.post(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            val mpv = player ?: return
            val pos = mpv.getPropertyDouble("time-pos")
            val duration = mpv.getPropertyDouble("duration")
            pause.text = if (mpv.getPropertyBoolean("pause") == true) "继续" else "暂停"
            if (pos != null && duration != null && duration > 0.0) {
                lastPosition = (pos * 1000).toLong()
                if (!dragging) seek.progress = (1000 * pos / duration).toInt()
                clock.text = "%d:%02d".format(pos.toInt() / 60, pos.toInt() % 60)
                if (kotlin.math.abs(lastPosition - lastSave) >= 3000) {
                    save()
                    if (BuildConfig.BUILD_TYPE == "smoke") {
                        val size = mpv.getPropertyInt("width")
                        val codec = mpv.getPropertyString("audio-codec-name")
                        val drops = mpv.getPropertyInt("frame-drop-count")
                        val decoderDrops = mpv.getPropertyInt("decoder-frame-drop-count")
                        Log.i("MovieDB", "mpv $size px, audio=$codec, position=$lastPosition ms, drops=$drops, decoder=$decoderDrops")
                    }
                }
            }
            timer.postDelayed(this, 400)
        }
    }

    private fun save() {
        if (lastPosition > 0 && lastPosition != lastSave) {
            Backend.update(media, lastPosition)
            lastSave = lastPosition
        }
    }

    override fun onPause() {
        player?.setPropertyBoolean("pause", true)
        save()
        super.onPause()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        player?.setPropertyString("android-surface-size", "${width}x${height}")
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        timer.removeCallbacks(tick)
        save()
        player?.apply {
            detachSurface()
            destroy()
        }
        player = null
    }
}
