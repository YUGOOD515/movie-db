package io.moviedb.standalone

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

internal val LocalRecService = compositionLocalOf<LocalService?> { null }

internal object RecImageCache {
    private val inFlight = ConcurrentHashMap<String, Deferred<File?>>()
    private val gate = Semaphore(6)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun hashKey(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return buildString(digest.size * 2) {
            for (b in digest) append("%02x".format(b))
        }
    }

    fun cacheFile(context: Context, url: String): File {
        val dir = File(context.cacheDir, "rec-images")
        return File(dir, hashKey(url) + ".img")
    }

    suspend fun fetch(context: Context, service: LocalService, url: String): File? {
        val target = cacheFile(context, url)
        if (target.isFile && target.length() > 0L) return target
        // 等待许可的协程随卡片离屏取消。已开始的下载由所有同 URL 的卡片共享。
        inFlight[url]?.let { return it.await() }
        gate.acquire()
        var holdingPermit = true
        val job: Deferred<File?>
        try {
            currentCoroutineContext().ensureActive()
            if (target.isFile && target.length() > 0L) return target
            job = inFlight.computeIfAbsent(url) {
                scope.async(start = CoroutineStart.LAZY) {
                    try {
                        val bytes = service.requestBytes(url) ?: return@async null
                        if (bytes.isEmpty()) return@async null
                        target.parentFile?.mkdirs()
                        val tmp = File(target.parentFile, target.name + ".tmp")
                        tmp.writeBytes(bytes)
                        if (!tmp.renameTo(target)) {
                            target.writeBytes(bytes)
                            tmp.delete()
                        }
                        target
                    } catch (_: Exception) {
                        null
                    } finally {
                        inFlight.remove(url)
                        gate.release()
                    }
                }.also { holdingPermit = false }
            }
            if (holdingPermit) {
                holdingPermit = false
                gate.release()
            }
            job.start()
        } finally {
            if (holdingPermit) gate.release()
        }
        return job.await()
    }
}

private fun resolveLocalStaticFile(context: Context, url: String): File? {
    val clean = url.trim()
    if (clean.isEmpty() || ".." in clean || '\\' in clean) return null
    return when {
        clean.startsWith("images/") -> File(context.filesDir, "library/static/$clean")
        clean.startsWith("/static/images/") -> File(context.filesDir, "library/static/" + clean.removePrefix("/static/"))
        clean.startsWith("/static/thumbnails/") -> File(context.filesDir, "library/static/" + clean.removePrefix("/static/"))
        clean.startsWith("/static/") -> File(context.filesDir, "backend/static/" + clean.removePrefix("/static/"))
        else -> null
    }
}

private fun liftFilterForDarkLogo(image: android.graphics.Bitmap): ColorFilter? {
    var brightness = 0L
    var samples = 0
    for (y in 0 until image.height step maxOf(1, image.height / 24)) {
        for (x in 0 until image.width step maxOf(1, image.width / 48)) {
            val pixel = image.getPixel(x, y)
            if (pixel ushr 24 < 128) continue
            brightness += ((pixel shr 16) and 255) * 3 + ((pixel shr 8) and 255) * 6 + (pixel and 255)
            samples++
        }
    }
    if (samples == 0 || brightness >= samples * 950L) return null
    val lift = if (brightness < samples * 250L) 205f else 54f
    return ColorFilter.colorMatrix(ColorMatrix().apply {
        for (i in 0..2) {
            this[i, i] = 1.25f
            this[i, 4] = lift
        }
    })
}

@Composable
internal fun TvMediaImage(
    url: String,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    logo: Boolean = false,
    lifted: Boolean = false,
    onLoaded: ((Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    val service = LocalRecService.current
    val localFile = remember(url) { resolveLocalStaticFile(context, url) }
    val remoteProxy = localFile == null && url.startsWith("/") && !url.startsWith("//")
    val active = LocalPageActive.current
    var file by remember(url) { mutableStateOf(localFile) }

    LaunchedEffect(url, service, remoteProxy, active) {
        if (!active) return@LaunchedEffect
        if (remoteProxy && file == null && service != null) {
            val fetched = withContext(Dispatchers.IO) { RecImageCache.fetch(context.applicationContext, service, url) }
            if (fetched != null) file = fetched
            else onLoaded?.invoke(false)
        } else if (url.isBlank() || (localFile != null && !localFile.isFile)) {
            onLoaded?.invoke(false)
        }
    }

    val resolved = file ?: return
    val isSvg = url.substringBefore('?').endsWith(".svg", ignoreCase = true)
    val animate = motionEnabled() && !logo
    val forcedLift = remember(lifted) {
        if (!lifted) null
        else ColorFilter.colorMatrix(ColorMatrix().apply {
            for (i in 0..2) {
                this[i, i] = 1.35f
                this[i, 4] = 180f
            }
        })
    }
    var autoLift by remember(resolved, logo) { mutableStateOf<ColorFilter?>(null) }
    val needSample = logo && !lifted && !isSvg
    val request = remember(resolved, isSvg, animate, needSample) {
        ImageRequest.Builder(context).data(resolved).apply {
            if (isSvg) decoderFactory(SvgDecoder.Factory())
            if (needSample) allowHardware(false)
            if (animate) crossfade(140)
        }.build()
    }
    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        modifier = modifier,
        alignment = alignment,
        contentScale = if (logo) ContentScale.Fit else contentScale,
        colorFilter = forcedLift ?: autoLift,
        onSuccess = { state ->
            if (needSample) {
                val bmp = (state.result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                if (bmp != null) autoLift = liftFilterForDarkLogo(bmp)
            }
            onLoaded?.invoke(true)
        },
        onError = { onLoaded?.invoke(false) }
    )
}

@Composable
internal fun TvBackdropBox(
    backdropUrl: String,
    posterUrl: String,
    isPortraitBackdrop: Boolean,
    modifier: Modifier = Modifier
) {
    val ink = MaterialTheme.colorScheme.onSurface
    Box(
        modifier.background(MaterialTheme.colorScheme.surfaceContainer),
        contentAlignment = Alignment.Center
    ) {
        Glyph("tv", ink.copy(.28f), Modifier.size(28.dp))
        if (backdropUrl.isNotBlank()) {
            if (isPortraitBackdrop) {
                val blurMod = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Modifier.fillMaxSize().blur(18.dp)
                } else {
                    Modifier.fillMaxSize()
                }
                TvMediaImage(backdropUrl, blurMod)
                Box(Modifier.matchParentSize().background(Color.Black.copy(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) .38f else .62f)))
                TvMediaImage(
                    posterUrl.ifBlank { backdropUrl },
                    Modifier.fillMaxHeight(.90f).aspectRatio(2f / 3f).clip(MaterialTheme.shapes.extraSmall)
                )
            } else {
                TvMediaImage(backdropUrl, Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
internal fun AwardEmblem(
    logoUrl: String,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null
) {
    val context = LocalContext.current
    val file = remember(logoUrl) { resolveLocalStaticFile(context, logoUrl) } ?: return
    val isSvg = logoUrl.substringBefore('?').endsWith(".svg", ignoreCase = true)
    val request = remember(file, isSvg) {
        ImageRequest.Builder(context)
            .data(file)
            .allowHardware(false)
            .apply { if (isSvg) decoderFactory(SvgDecoder.Factory()) }
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = ContentScale.Fit,
        colorFilter = ColorFilter.tint(tint, BlendMode.SrcIn)
    )
}

@Composable
internal fun InLibraryBadge(modifier: Modifier = Modifier) {
    Text(
        "库内",
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color.Black.copy(.68f))
            .border(.5.dp, Color.White.copy(.22f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        color = Color.White,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1
    )
}

@Composable
internal fun InLibraryDot(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(6.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(.85f))
    )
}

@Composable
internal fun SegmentedTabs(
    options: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val surface = MaterialTheme.colorScheme.background
    Row(
        modifier
            .clip(CircleShape)
            .background(ink.copy(.08f))
            .padding(3.dp)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        options.forEach { (key, label) ->
            val selected = key == selectedKey
            Box(
                Modifier
                    .heightIn(min = 32.dp)
                    .clip(CircleShape)
                    .background(if (selected) ink else Color.Transparent)
                    .selectable(selected = selected, role = Role.Tab) {
                        if (!selected) onSelect(key)
                    }
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    color = if (selected) surface else ink.copy(.78f),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
internal fun AutoShrinkSingleLineText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    minFontSize: TextUnit = 8.5.sp,
    textAlign: TextAlign = TextAlign.Center
) {
    var fontSize by remember(text, style.fontSize) { mutableStateOf(style.fontSize) }
    var letterSpacing by remember(text, style.letterSpacing) { mutableStateOf(style.letterSpacing) }
    Text(
        text = text,
        modifier = modifier,
        color = color,
        style = style.copy(fontSize = fontSize, letterSpacing = letterSpacing),
        textAlign = textAlign,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { result ->
            if (result.hasVisualOverflow && fontSize.value > minFontSize.value) {
                val nextSize = (fontSize.value - 0.6f).coerceAtLeast(minFontSize.value)
                fontSize = nextSize.sp
                if (nextSize <= style.fontSize.value - 1.2f) {
                    letterSpacing = (-0.3).sp
                }
            }
        }
    )
}

internal fun openTvItem(item: JSONObject, open: (String) -> Unit, onPreview: (JSONObject) -> Unit) {
    val detailUrl = item.text("detail_url")
    if (item.optBoolean("in_library") && detailUrl.isNotBlank()) {
        open(detailUrl)
    } else {
        onPreview(item.optJSONObject("preview") ?: item)
    }
}

internal fun mergePreview(base: JSONObject, enriched: JSONObject): JSONObject {
    val merged = JSONObject(base.toString())
    val keys = enriched.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        val value = enriched.opt(key) ?: continue
        if (value === JSONObject.NULL) continue
        val keep = when (value) {
            is String -> value.isNotBlank()
            is org.json.JSONArray -> value.length() > 0
            else -> true
        }
        if (keep) merged.put(key, value)
    }
    // Preserve category and note from the triggering card if enrich omits them.
    if (base.text("category").isNotBlank() && merged.text("category").isBlank()) {
        merged.put("category", base.text("category"))
    }
    if (base.text("note").isNotBlank() && merged.text("note").isBlank()) {
        merged.put("note", base.text("note"))
    }
    return merged
}
