package io.moviedb.standalone

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
internal fun AssociationPoster(title: JSONObject?, folder: Boolean = false, mediaType: String = "") {
    val context = LocalContext.current
    val local = Uri.decode(title?.text("poster").orEmpty().removePrefix("/static/"))
    val type = title?.text("media_type").orEmpty().ifBlank { mediaType }
    val id = title?.text("tmdb_id").orEmpty()
    val file = remember(local) {
        if (local.startsWith("images/") && ".." !in local && '\\' !in local)
            File(context.filesDir, "library/static/$local") else null
    }
    var missing by remember(file) { mutableStateOf(file == null) }
    val remote by key(type, id) {
        produceState("", missing) {
            if (missing && id.isNotBlank()) {
                value = try {
                    posterSlots.withPermit { nativeCall("association_poster", type, id).toString() }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { "" }
            }
        }
    }
    Box(Modifier.size(52.dp, 78.dp).clip(MaterialTheme.shapes.extraSmall)
        .background(MaterialTheme.colorScheme.surfaceContainer), contentAlignment = Alignment.Center) {
        Glyph(if (folder) "folder" else if (title == null) "video" else "film",
            MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(24.dp))
        val model = if (missing) remote.takeIf { it.startsWith("https://") } else file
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
internal fun SourceSidebar(
    drives: List<JSONObject>, roots: Map<String, List<JSONObject>>, source: String?, ignored: Int,
    missing: List<String>, expanded: List<String>, state: LazyListState, back: (() -> Unit)?,
    add: () -> Unit, select: (String) -> Unit, details: (JSONObject) -> Unit, toggle: (String) -> Unit,
    scan: (() -> Unit)?, showIgnored: () -> Unit
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    @Composable
    fun Directories(rows: List<JSONObject>) {
        val counts = remember(rows) { rows.groupingBy { it.text("path").substringAfterLast('/') }.eachCount() }
        Column(Modifier.padding(start = 24.dp)) {
            rows.forEach { root ->
                val path = root.text("path")
                val name = path.substringAfterLast('/')
                val label = if (counts[name] == 1) name else path
                ManagementItem("folder", label, source == path, select = { select(path) })
            }
        }
    }
    Pane(if (back == null) "元数据" else "选择来源", back, state = state) {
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
            val opened = path in expanded
            val name = drive.text("account").ifBlank { drive.text("display_name") }
            val warning = drive.optBoolean("has_problem")
            Column {
                Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                    .background(if (source == path) ink.copy(.12f) else Color.Transparent),
                    verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable { details(drive) }.heightIn(min = MovieLayout.touch)
                        .padding(start = MovieLayout.gap, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        DriveLogo(drive)
                        Column(Modifier.weight(1f)) {
                            Text(name, style = listTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (warning || !drive.optBoolean("enabled") || drive.text("route_state") == "delegated")
                                Text(drive.text("status_text"), style = MaterialTheme.typography.labelMedium,
                                    color = if (warning) MaterialTheme.colorScheme.error else muted)
                        }
                        if (warning) Glyph("alert", MaterialTheme.colorScheme.error)
                    }
                    if (rows.isNotEmpty()) IconButton({ toggle(path) }, Modifier.semantics {
                        contentDescription = (if (opened) "收起" else "展开") + name + "的目录"
                    }) { Glyph(if (opened) "chevron-down" else "next", muted, Modifier.size(18.dp)) }
                }
                AnimatedVisibility(opened && rows.isNotEmpty()) { Directories(rows) }
            }
        }
        if (missing.isNotEmpty()) item { Muted("未连接的挂载  " + missing.joinToString("、")) }
        roots["/"]?.let { others -> item { Muted("其他已选目录"); Directories(others) } }
        if (ignored > 0) item {
            HorizontalDivider(thickness = Dp.Hairline, color = ink.copy(.08f))
            ManagementItem("eye-off", "已忽略", source == null, select = showIgnored) {
                Text(ignored.toString(), style = MaterialTheme.typography.bodyMedium.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
