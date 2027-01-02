package io.moviedb.standalone

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File

@Composable
internal fun DriveLogo(drive: JSONObject, size: Dp = 24.dp) {
    val kind = drive.text("kind")
    val brand = kind.substringBefore('_')
    val context = LocalContext.current
    val logo = drive.text("logo").ifBlank {
        if (brand in listOf("", "local", "webdav", "alist")) "" else "icons/drives/$brand.svg"
    }
    var failed by remember(logo) { mutableStateOf(false) }
    if (failed || logo.isBlank()) {
        Glyph(when (kind) { "local" -> "folder"; "alist", "webdav" -> "network"; else -> "hard-drive" },
            MaterialTheme.colorScheme.onSurface, Modifier.size(size))
    } else {
        val request = remember(context, logo) {
            ImageRequest.Builder(context).data(File(context.filesDir, "backend/static/$logo"))
                .decoderFactory(SvgDecoder.Factory()).build()
        }
        AsyncImage(request, null, Modifier.size(size), onError = { failed = true })
    }
}

private val posterSlots = Semaphore(3)

@Composable
internal fun AssociationPoster(
    title: JSONObject?,
    folder: Boolean = false,
    mediaType: String = "",
    width: Dp = 52.dp,
    height: Dp = 78.dp
) {
    val context = LocalContext.current
    val local = Uri.decode(title?.text("poster").orEmpty().removePrefix("/static/"))
    val type = title?.text("media_type").orEmpty().ifBlank { mediaType }
    val id = title?.text("tmdb_id").orEmpty()
    val file = remember(local) {
        if (local.startsWith("images/") && ".." !in local && '\\' !in local)
            File(context.filesDir, "library/static/$local") else null
    }
    var missing by remember(file) { mutableStateOf(file == null) }
    val preview by key(type, id, missing) {
        produceState<File?>(null) {
            if (missing && id.isNotBlank()) {
                value = try {
                    posterSlots.withPermit {
                        nativeCall("association_poster", type, id, context.cacheDir.absolutePath)
                            .toString().takeIf { it.isNotBlank() }?.let { File(it) }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
        }
    }
    Box(Modifier.size(width, height).clip(MaterialTheme.shapes.extraSmall)
        .background(MaterialTheme.colorScheme.surfaceContainer), contentAlignment = Alignment.Center) {
        Glyph(if (folder) "folder" else if (title == null) "video" else "film",
            MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size((width.value * .44f).dp))
        val model = if (missing) preview else file
        if (model != null) AsyncImage(model, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
            onError = { missing = true })
    }
}

@Composable
internal fun AssociationRow(title: JSONObject?, name: String, path: String, files: Int,
                            folder: Boolean = false, issue: String = "", sources: Int = 1,
                            expanded: Boolean = false, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)) {
        AssociationPoster(title, folder)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title?.text("name").orEmpty().ifBlank { name }, style = listTitleStyle,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            val facts = listOfNotNull(title?.text("year"), when (title?.text("media_type")) {
                "movie" -> "电影"; "tv" -> "剧集"; else -> null
            }, if (sources > 1) "$sources 个来源" else null, "$files 个文件")
            Muted(facts.filter(String::isNotBlank).joinToString(" · "))
            if (issue.isNotBlank()) Text(issue, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (path.isNotBlank()) Text(path, style = MaterialTheme.typography.bodySmall.mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
        Glyph(if (sources == 1) "next" else if (expanded) "chevron-up" else "chevron-down",
            MaterialTheme.colorScheme.onSurface.copy(.55f), Modifier.size(18.dp))
    }
}

@Composable
internal fun SourceFolderHeader(label: String, count: Int, expanded: Boolean, modifier: Modifier, toggle: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val angle by animateFloatAsState(if (expanded) 90f else 0f, tween(180), label = "目录展开")
    Row(modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(ink.copy(.055f))
        .semantics { stateDescription = if (count == 0) "暂无内容" else if (expanded) "已展开" else "已收起" }
        .clickable(enabled = count > 0, onClick = toggle).heightIn(min = MovieLayout.touch)
        .padding(horizontal = MovieLayout.gap), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Glyph("folder", ink)
        Text(label, Modifier.weight(1f), style = listTitleStyle, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        Text(if (count == 0) "暂无内容" else count.toString(), style = MaterialTheme.typography.bodySmall.tabular,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (count > 0) Glyph("next", ink, Modifier.size(16.dp).rotate(angle))
    }
}

// 归属连线：竖线贯穿到下一个同级，弯角接到本行；最后一项只画到弯角。与网页设置页的写法一致。
private fun Modifier.branch(ink: Color, last: Boolean, rowHeight: Dp) = drawBehind {
    val line = 1.5.dp.toPx()
    val x = line / 2
    val y = rowHeight.toPx() / 2
    val r = 12.dp.toPx()
    val color = ink.copy(.2f)
    val path = Path().apply {
        moveTo(x, 0f)
        lineTo(x, y - r)
        quadraticTo(x, y, x + r, y)
        lineTo(x + 22.dp.toPx(), y)
    }
    drawPath(path, color, style = Stroke(line))
    if (!last) drawLine(color, Offset(x, y - r), Offset(x, size.height), line)
}

// 一个网盘的影视目录和其中已忽略的目录，挂在网盘图标的中线下面
@Composable
internal fun SourceTree(
    base: String, roots: List<JSONObject>, ignored: List<JSONObject>, automatic: Set<String>, busy: Boolean, canAdd: Boolean,
    mode: (String, Boolean) -> Unit, remove: (String) -> Unit, restore: (JSONObject) -> Unit, add: (() -> Unit)?
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    fun inside(path: String, parent: String) = path == parent || path.startsWith("$parent/")
    @Composable
    fun Name(path: String, parent: String, strong: Color, modifier: Modifier) {
        val parts = (if (inside(path, parent)) path.removePrefix(parent) else path).split('/').filter(String::isNotBlank)
        Text(buildAnnotatedString {
            if (parts.size > 1) withStyle(SpanStyle(color = muted, fontWeight = FontWeight.Normal)) {
                append(parts.dropLast(1).joinToString(" / ") + " / ")
            }
            append(parts.lastOrNull() ?: "整个网盘")
        }, modifier, color = strong, style = listTitleStyle, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
    }
    @Composable
    fun Skipped(entry: JSONObject, parent: String, last: Boolean) {
        Row(Modifier.fillMaxWidth().branch(ink, last, MovieLayout.touch).padding(start = 30.dp).heightIn(min = MovieLayout.touch),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Glyph("eye-off", muted, Modifier.size(17.dp))
            Name(entry.text("path"), parent, muted, Modifier.weight(1f))
            TextButton({ restore(entry) }, enabled = !busy) { Text("恢复") }
        }
    }
    val nested = ignored.groupBy { entry -> roots.firstOrNull { inside(entry.text("path"), it.text("path")) }?.text("path").orEmpty() }
    val loose = nested[""].orEmpty()
    Column(Modifier.padding(start = 19.dp)) {
        roots.forEachIndexed { index, root ->
            val path = root.text("path")
            val last = add == null && loose.isEmpty() && index == roots.lastIndex
            Column(Modifier.fillMaxWidth().branch(ink, last, 52.dp).padding(start = 30.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Glyph("folder", ink, Modifier.size(18.dp))
                    Column(Modifier.weight(1f)) {
                        Name(path, base, ink, Modifier)
                        if (root.optBoolean("auto")) Muted("自动识别")
                        else Muted(if (path in automatic) "自动导入" else "手动确认")
                    }
                    if (!root.optBoolean("auto")) {
                        Switch(path in automatic, { mode(path, it) }, enabled = !busy,
                            modifier = Modifier.semantics { contentDescription = "自动导入" })
                        IconButton({ remove(path) }, enabled = !busy,
                            modifier = Modifier.semantics { contentDescription = "移除目录 $path" }) {
                            Glyph("x", muted, Modifier.size(18.dp))
                        }
                    }
                }
                val skipped = nested[path].orEmpty()
                if (skipped.isNotEmpty()) Column(Modifier.padding(start = 9.dp)) {
                    skipped.forEachIndexed { i, entry -> Skipped(entry, path, i == skipped.lastIndex) }
                }
            }
        }
        loose.forEachIndexed { index, entry -> Skipped(entry, base, add == null && index == loose.lastIndex) }
        if (add != null) Box(Modifier.branch(ink, true, MovieLayout.touch).padding(start = 22.dp)) {
            TextButton(add, Modifier.heightIn(min = MovieLayout.touch), enabled = canAdd && !busy,
                contentPadding = PaddingValues(horizontal = 8.dp)) {
                Glyph("plus", LocalContentColor.current, Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text(if (!canAdd) "启用后可添加目录" else if (roots.isEmpty()) "选择影视目录" else "添加目录")
            }
        }
    }
}

@Composable
internal fun SourceSidebar(
    drives: List<JSONObject>, roots: Map<String, List<JSONObject>>, source: String?, ignored: Int,
    missing: List<String>, activeFolder: String?, state: LazyListState, back: (() -> Unit)?,
    add: () -> Unit, select: (String) -> Unit, jump: (String) -> Unit,
    progress: (String) -> Float, scan: (() -> Unit)?, showIgnored: () -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    @Composable
    fun Directories(rows: List<JSONObject>) {
        val counts = remember(rows) { rows.groupingBy { it.text("path").substringAfterLast('/') }.eachCount() }
        Column(Modifier.padding(start = 20.dp, top = 4.dp)) {
            rows.forEach { root ->
                val path = root.text("path")
                val name = path.substringAfterLast('/')
                val label = if (counts[name] == 1) name else path
                val active = path == activeFolder
                val requester = remember(path) { BringIntoViewRequester() }
                LaunchedEffect(active) {
                    if (active) requester.bringIntoView()
                }
                val color by animateColorAsState(if (active) ink else muted, tween(160), label = "当前目录")
                Row(Modifier.fillMaxWidth().bringIntoViewRequester(requester).selectable(active, onClick = { jump(path) })
                    .heightIn(min = MovieLayout.touch), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.width(2.dp).height(MovieLayout.touch).drawBehind {
                        drawRect(ink.copy(.1f))
                        if (active) {
                            val top = size.height * progress(path)
                            drawRect(ink, topLeft = androidx.compose.ui.geometry.Offset(0f, top),
                                size = size.copy(height = minOf(size.height * .18f, size.height - top)))
                        }
                    })
                    Glyph("folder", color, Modifier.size(17.dp))
                    Text(label, color = color, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                }
            }
        }
    }
    Pane(if (back == null) "片源与网盘" else "选择来源", back, state = state) {
        item {
            FilledTonalButton(add, Modifier.fillMaxWidth().heightIn(min = MovieLayout.touch)) {
                Glyph("plus", LocalContentColor.current)
                Spacer(Modifier.width(8.dp))
                Text("添加网盘")
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    ManagementItem("network", "全部来源", source == "/", select = { select("/") })
                }
                if (scan != null) IconButton(scan, Modifier.semantics { contentDescription = "扫描全部目录" }) {
                    Glyph("refresh", ink)
                }
            }
        }
        items(drives, key = { it.text("mount") }) { drive ->
            val path = drive.text("source_path")
            val rows = roots[path].orEmpty()
            val opened = path == source
            val background by animateColorAsState(if (opened) ink.copy(.12f) else Color.Transparent, tween(180), label = "选中网盘")
            val name = drive.text("display_name")
            val warning = drive.optBoolean("has_problem")
            Column(Modifier.animateItem()) {
                Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                    .background(background).selectable(opened, onClick = { select(path) }).heightIn(min = MovieLayout.touch)
                    .padding(horizontal = MovieLayout.gap, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DriveLogo(drive)
                    Column(Modifier.weight(1f)) {
                        Text(name, style = listTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val note = if (warning || !drive.optBoolean("enabled") || drive.text("route_state") == "delegated")
                            drive.text("status_text") else drive.text("account").takeUnless { it == name }.orEmpty()
                        if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, color = if (warning) MaterialTheme.colorScheme.error else muted)
                    }
                    if (warning) Glyph("alert", MaterialTheme.colorScheme.error)
                }
                // 看“全部来源”时每个网盘都展开，同名目录各自挂在自己的网盘下
                AnimatedVisibility((opened || source == "/") && rows.isNotEmpty(),
                    enter = expandVertically(tween(220), expandFrom = Alignment.Top) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(220), shrinkTowards = Alignment.Top) + fadeOut(tween(120))) {
                    Directories(rows)
                }
            }
        }
        if (missing.isNotEmpty()) item { Muted("未连接的挂载  " + missing.joinToString("、")) }
        if (source == "/") roots["/"]?.let { others -> item { Muted("其他已选目录"); Directories(others) } }
        if (ignored > 0) item {
            HorizontalDivider(thickness = Dp.Hairline, color = ink.copy(.08f))
            ManagementItem("eye-off", "已忽略", source == null, select = showIgnored) {
                Text(ignored.toString(), style = MaterialTheme.typography.bodyMedium.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
