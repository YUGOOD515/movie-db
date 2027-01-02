package io.moviedb.standalone

import android.app.Activity
import android.provider.Settings
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.roundToInt

internal class PlayerGestures(
    activity: Activity, surface: View, position: () -> Long, seek: (Long) -> Unit,
    hint: (String) -> Unit, controls: () -> Unit, toggle: () -> Unit,
    hold: (Boolean) -> Boolean, volume: (Int) -> Unit
) {
    init {
        val slop = ViewConfiguration.get(activity).scaledTouchSlop
        // 一次触摸只归一个手势：0 未定，1 进度，2 亮度，3 音量，4 长按倍速，-1 忽略到抬手
        var axis = 0
        var doubled = false
        var start = 0L
        var target = 0L
        var brightness = 0.5f
        var level = 100
        var initialLevel = level
        surface.contentDescription = "显示或隐藏播放控制"
        surface.setOnClickListener { controls() }
        val taps = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                return surface.performClick()
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                doubled = true
                when {
                    e.x < surface.width / 3f -> seek(position() - 10000)
                    e.x > surface.width * 2f / 3 -> seek(position() + 10000)
                    else -> toggle()
                }
                return true
            }
            // 手指停住才会触发；已经判定为滑动时系统不再回调
            override fun onLongPress(e: MotionEvent) {
                if (axis != 0 || !hold(true)) return
                axis = 4
                surface.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        })
        var x = 0f
        var y = 0f
        surface.setOnTouchListener { view, event ->
            taps.onTouchEvent(event)
            val dx = event.x - x
            val dy = y - event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x = event.x
                    y = event.y
                    axis = if (doubled) -1 else 0
                    doubled = false
                    start = position()
                    initialLevel = level
                    brightness = activity.window.attributes.screenBrightness.takeIf { it >= 0 }
                        ?: (Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (axis == 0 && maxOf(abs(dx), abs(dy)) > slop) {
                        val edges = if (android.os.Build.VERSION.SDK_INT >= 30)
                            view.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.systemGestures()) else null
                        axis = when {
                            abs(dy) >= abs(dx) -> if (x < view.width / 2) 2 else 3
                            edges != null && (x < edges.left || x >= view.width - edges.right) -> -1
                            else -> 1
                        }
                    }
                    when (axis) {
                        1 -> {
                            val seconds = (dx * 120 / view.width).roundToInt()
                            target = start + seconds * 1000L
                            hint("%+d 秒".format(seconds))
                        }
                        2 -> {
                            val value = (brightness + dy / view.height).coerceIn(0.02f, 1f)
                            activity.window.attributes = activity.window.attributes.apply { screenBrightness = value }
                            hint("亮度 " + (value * 100).roundToInt() + "%")
                        }
                        3 -> {
                            level = (initialLevel + dy * 100 / view.height).roundToInt().coerceIn(0, 100)
                            volume(level)
                            hint("音量 $level%")
                        }
                    }
                }
                // 第二根手指落下：结束倍速，剩下的移动不再触发别的手势
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (axis == 4) hold(false)
                    if (axis == 0 || axis == 4) axis = -1
                }
                MotionEvent.ACTION_UP -> {
                    if (axis == 1) seek(target)
                    if (axis == 4) hold(false)
                    axis = 0
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (axis == 4) hold(false)
                    axis = 0
                }
            }
            true
        }
    }
}
