package io.moviedb.standalone

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas as NativeCanvas
import android.graphics.Color as Rgb
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Shader
import android.util.LruCache
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

private const val OVERLAP = 96f
private const val OPAQUE = 16f
private const val MASK_WIDTH = 192
private const val MASK_HEIGHT = 128
private val CLAMP = Shader.TileMode.CLAMP

private fun smooth(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

// 和主图共用 Crop 的可见区域。只解码一张缩略图，保留底边上方的取样余量。
private fun readBand(file: File, width: Float, height: Float, wide: Boolean, cropTop: Float): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (options.outWidth / options.inSampleSize > 1024) options.inSampleSize *= 2
    val source = BitmapFactory.decodeFile(file.path, options) ?: return null
    val scale = minOf(source.width / width, source.height / height)
    val left = (source.width - width * scale) / 2f
    val bottom = height * scale + (source.height - height * scale) * cropTop
    val pixels = if (wide) 384 else 256
    val ratio = pixels / width
    val rows = (minOf(height, maxOf(OVERLAP * 1.6f, height * .36f)) * ratio).roundToInt().coerceAtLeast(8)
    val band = Bitmap.createBitmap(pixels, rows, Bitmap.Config.ARGB_8888)
    val matrix = Matrix().apply {
        setTranslate(-left, -bottom)
        postScale(ratio / scale, ratio / scale)
        postTranslate(0f, rows.toFloat())
    }
    NativeCanvas(band).drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
    source.recycle()
    return band
}

// 在逐级缩小的图片上做两次可分离的三点滤波。处理的像素总数随层级递减。
private fun soften(bitmap: Bitmap) {
    val w = bitmap.width
    val h = bitmap.height
    val pixels = IntArray(w * h)
    val tmp = IntArray(pixels.size)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    fun mean(a: Int, b: Int, c: Int) = Rgb.rgb(
        (Rgb.red(a) + Rgb.red(b) + Rgb.red(c) + 1) / 3,
        (Rgb.green(a) + Rgb.green(b) + Rgb.green(c) + 1) / 3,
        (Rgb.blue(a) + Rgb.blue(b) + Rgb.blue(c) + 1) / 3
    )
    repeat(2) {
        for (y in 0 until h) {
            val start = y * w
            for (i in start until start + w) {
                tmp[i] = mean(pixels[maxOf(start, i - 1)], pixels[i], pixels[minOf(start + w - 1, i + 1)])
            }
        }
        for (y in 0 until h) {
            val start = y * w
            val up = if (y == 0) 0 else w
            val down = if (y == h - 1) 0 else w
            for (i in start until start + w) pixels[i] = mean(tmp[i - up], tmp[i], tmp[i + down])
        }
    }
    bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
}

// 只在生成缓存时展开各级。每一行按距底边的距离在相邻两级间连续取色。
private suspend fun buildLevels(band: Bitmap): List<IntArray> {
    val levels = mutableListOf<IntArray>()
    val w = band.width
    val h = band.height
    var layer = band
    while (true) {
        coroutineContext.ensureActive()
        if (layer !== band) soften(layer)
        val scaled = Bitmap.createScaledBitmap(layer, w, h, true)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        levels.add(pixels)
        if (scaled !== layer) scaled.recycle()
        if (layer.width <= 4) break
        val next = Bitmap.createBitmap(layer.width / 2, maxOf(1, layer.height / 2), Bitmap.Config.ARGB_8888)
        NativeCanvas(next).drawBitmap(layer, null, android.graphics.Rect(0, 0, next.width, next.height), Paint(Paint.FILTER_BITMAP_FLAG))
        if (layer !== band) layer.recycle()
        layer = next
    }
    layer.recycle()
    return levels
}

private suspend fun renderBand(
    band: Bitmap, width: Float, height: Float, extension: Float, background: Color
): Bitmap {
    val levels = buildLevels(band)
    val w = band.width
    val h = band.height
    val rows = ((OVERLAP + extension) * w / width).roundToInt().coerceAtLeast(2)
    val colors = IntArray(w * rows)
    val light = background.luminance() > .5f
    val base = background.toArgb()
    val reach = minOf(height * .18f, 108f)
    for (y in 0 until rows) {
        coroutineContext.ensureActive()
        val dy = (y + .5f) * (OVERLAP + extension) / rows - OVERLAP
        // 在原图内逐渐失焦，越过边界后只延展最底下的一小段，避免倒映整张脸。
        val depth = (dy / extension).coerceIn(0f, 1f)
        val fromEdge = if (dy < 0f) -dy else reach * smooth(depth * 1.4f)
        val start = (h - 1 - (fromEdge * w / width).toInt()).coerceIn(0, h - 1) * w
        val alpha = (255 * smooth((dy + OVERLAP) / (OVERLAP - OPAQUE))).roundToInt()
        val focus = smooth((dy + OVERLAP) / 136f)
        val level = (focus * .66f + .34f * smooth(depth * 1.4f)) * levels.lastIndex
        val lo = level.toInt().coerceAtMost(levels.lastIndex - 1)
        val a = levels[lo]
        val b = levels[lo + 1]
        val mix = level - lo
        val tone = smooth((dy + 76f) / 146f)
        val fade = smooth(depth)
        for (x in 0 until w) {
            val first = a[start + x]
            val second = b[start + x]
            val r = Rgb.red(first) + mix * (Rgb.red(second) - Rgb.red(first))
            val g = Rgb.green(first) + mix * (Rgb.green(second) - Rgb.green(first))
            val blue = Rgb.blue(first) + mix * (Rgb.blue(second) - Rgb.blue(first))
            val luma = .213f * r + .715f * g + .072f * blue
            // 首行片名和按钮需要稳定的明暗对比。保留局部色相，远端统一回到当前主题底色。
            val wash = if (light) tone * (.20f + .42f * (1f - luma / 255f)) else 0f
            val weight = (1f - wash) * (1f - fade)
            val gain = if (light) 1f else 1f - tone * luma / (luma + 128f)
            val saturation = 1f + tone * (if (light) .48f else .18f)
            val noise = ((x * 73 + y * 151 + x * y * 31) and 255) / 255f - .5f
            fun channel(value: Float, bg: Int): Int {
                val adjusted = (luma + (value - luma) * saturation) * gain
                return (bg + (adjusted - bg) * weight + noise).roundToInt().coerceIn(0, 255)
            }
            colors[y * w + x] = Rgb.argb(alpha, channel(r, Rgb.red(base)), channel(g, Rgb.green(base)), channel(blue, Rgb.blue(base)))
        }
    }
    return Bitmap.createBitmap(colors, w, rows, Bitmap.Config.ARGB_8888).apply { prepareToDraw() }
}

// 横滑时把接缝从上到下逐渐拓宽。蒙版只建一次，滑动中只改变采样矩阵。
private fun seamMask(): BitmapShader {
    val w = MASK_WIDTH
    val h = MASK_HEIGHT
    val mask = IntArray(w * h)
    for (y in 0 until h) {
        val radius = maxOf(1f, w * .5f * smooth(y / (h * .36f)))
        for (x in 0 until w) {
            val t = (x + .5f - w * .5f) / radius
            mask[y * w + x] = (255 * smooth(.5f + t * .5f)).roundToInt() shl 24
        }
    }
    return BitmapShader(Bitmap.createBitmap(mask, w, h, Bitmap.Config.ARGB_8888), CLAMP, CLAMP)
}

private class AmbientRenderer {
    private val mask by lazy(LazyThreadSafetyMode.NONE) { seamMask() }
    private val matrix = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var lastRight: BitmapShader? = null
    private var blend: ComposeShader? = null

    fun draw(canvas: NativeCanvas, width: Float, height: Float, opaqueY: Float,
             left: Bitmap, right: Bitmap?, fraction: Float) {
        val seam = width * (1f - fraction)
        val span = width * .32f * (4f * fraction * (1f - fraction))
        fun position(bitmap: Bitmap, dx: Float): BitmapShader {
            val shader = shaders[bitmap] ?: BitmapShader(bitmap, CLAMP, CLAMP).also { shaders.put(bitmap, it) }
            matrix.setScale(width / bitmap.width, height / bitmap.height)
            matrix.postTranslate(dx, 0f)
            shader.setLocalMatrix(matrix)
            return shader
        }
        if (right == null || right === left || span < 1f) {
            paint.shader = position(if (right != null && fraction > .5f) right else left, 0f)
            canvas.drawRect(0f, 0f, width, height, paint)
            return
        }
        // 上方半透明区按原图精确裁切，避免两次叠加改变透明度。
        paint.shader = position(left, seam - width)
        canvas.drawRect(0f, 0f, seam, opaqueY, paint)
        canvas.drawRect(0f, opaqueY, minOf(width, seam + span), height, paint)
        val next = position(right, seam)
        paint.shader = next
        canvas.drawRect(seam, 0f, width, opaqueY, paint)
        matrix.setScale(2f * span / MASK_WIDTH, (height - opaqueY) / MASK_HEIGHT)
        matrix.postTranslate(seam - span, opaqueY)
        mask.setLocalMatrix(matrix)
        if (lastRight !== next) {
            blend = ComposeShader(next, mask, PorterDuff.Mode.DST_IN)
            lastRight = next
        }
        paint.shader = blend
        canvas.drawRect(maxOf(0f, seam - span), opaqueY, width, height, paint)
    }

    private val shaders = LruCache<Bitmap, BitmapShader>(4)
}

internal fun coverExtension(height: Dp, wide: Boolean) =
    if (wide) (height * .78f).coerceIn(420.dp, 560.dp)
    else (height * .58f).coerceIn(340.dp, 480.dp)

@Composable
internal fun BoxScope.HeroAmbient(
    paths: List<String>, width: Dp, height: Dp, extension: Dp, wide: Boolean,
    pager: PagerState? = null, center: Int = 0, cropTop: Float = .5f
) {
    if (paths.isEmpty() || width <= 0.dp || height <= 0.dp) return
    val context = LocalContext.current
    val background = MaterialTheme.colorScheme.background
    val renderer = remember { AmbientRenderer() }
    val cache = remember(paths, width, height, wide, extension, background, cropTop) { LruCache<String, Bitmap>(4) }
    val visible = remember(cache) { mutableStateMapOf<String, Bitmap>() }
    val pixelDensity = LocalDensity.current.density
    val fallback = remember(background, pixelDensity) {
        val paint = Paint()
        paint.shader = LinearGradient(0f, 0f, 0f, OVERLAP * pixelDensity,
            background.copy(alpha = 0f).toArgb(), background.toArgb(), CLAMP)
        paint
    }
    LaunchedEffect(cache, center) {
        val order = listOf(center, center + 1, center - 1)
            .map { paths[Math.floorMod(it, paths.size)] }.distinct()
        visible.keys.retainAll(order.toSet())
        for (path in order) {
            val cached = cache[path]
            if (cached != null) {
                visible[path] = cached
                continue
            }
            if (!path.startsWith("images/") || ".." in path || '\\' in path) continue
            val file = File(context.filesDir, "library/static/$path")
            val band = withContext(Dispatchers.IO) { readBand(file, width.value, height.value, wide, cropTop) } ?: continue
            suspend fun render(input: Bitmap) = withContext(Dispatchers.Default) {
                renderBand(input, width.value, height.value, extension.value, background)
            }
            if (path == order.first() && path !in visible) {
                val small = Bitmap.createScaledBitmap(band, band.width / 4, maxOf(2, band.height / 4), true)
                visible[path] = render(small)
                small.recycle()
            }
            val result = render(band)
            band.recycle()
            cache.put(path, result)
            visible[path] = result
        }
    }

    // 允许背景越过父布局下缘，片单高度和点击区域均不受影响。
    Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
        .layout { measurable, constraints ->
            val above = (OVERLAP * density).roundToInt()
            val child = measurable.measure(Constraints.fixed(constraints.maxWidth, above + extension.roundToPx()))
            layout(constraints.maxWidth, 0) { child.place(0, -above) }
        }.graphicsLayer()
    ) {
        val offset = pager?.currentPageOffsetFraction ?: 0f
        val page = (pager?.currentPage ?: 0) - if (offset < 0f) 1 else 0
        val fraction = if (offset < 0f) offset + 1f else offset
        val a = visible[paths[Math.floorMod(page, paths.size)]]
        val b = if (fraction > 0f) visible[paths[(page + 1) % paths.size]] else null
        val canvas = drawContext.canvas.nativeCanvas
        if (a == null && b == null) {
            canvas.drawRect(0f, 0f, size.width, OVERLAP * density, fallback)
        } else {
            renderer.draw(canvas, size.width, size.height, ((OVERLAP - OPAQUE) * density).roundToInt().toFloat(),
                a ?: requireNotNull(b), b, fraction)
        }
    }
}
