package io.moviedb.standalone

import android.net.Uri
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.roundToInt

private val ACTIVE_STATES = setOf("running", "waiting", "queued")
private val PROBLEM_STATES = setOf("failed", "partial")
private val IMPORT_STEPS = listOf("核对资料", "获取链接", "读取参数", "写入媒体库")
private val PHASE_LABELS = mapOf(
    "metadata" to "核对资料", "probe" to "读取参数", "write" to "写入媒体库",
    "retry" to "等待重试", "queued" to "排队", "scan" to "扫描",
    "recognizing" to "识别", "rating" to "刷新评分",
    "imdb-download" to "下载单集数据", "imdb-build" to "建立单集索引",
    "complete" to "完成", "failed" to "失败", "partial" to "需处理", "cancelled" to "已停止"
)
private val FILE_STATE_LABELS = linkedMapOf(
    "done" to "已关联", "active" to "进行中", "pending" to "等待",
    "failed" to "失败", "skipped" to "未写入"
)
private val QUICK_ROUTES = listOf(
    Triple("/catalog", "分类", "/catalog"),
    Triple("/recent", "最近添加", "/recent"),
    Triple("/unwatched", "未观看", "/unwatched"),
    Triple("/top", "最受好评", "/top")
)

internal data class LiveMoment(val title: String, val caption: String, val tone: String = "")
private data class StepProgress(val index: Int, val part: Float, val count: String)

private fun isWritten(task: JSONObject): Boolean =
    task.text("kind") == "import" && task.optInt("files") > 0 && task.optInt("core") >= task.optInt("files")

private fun isTaskActive(task: JSONObject): Boolean =
    task.text("state") in ACTIVE_STATES && !isWritten(task)

private fun isTaskProblem(task: JSONObject): Boolean =
    task.text("state") in PROBLEM_STATES

private fun fingerprint(task: JSONObject): String = listOf(
    task.text("state"), task.text("phase"), task.text("detail"),
    task.text("updated_at"), task.optInt("done"), task.optInt("total"),
    task.optJSONArray("issues")?.toString().orEmpty()
).joinToString("|")

private fun countLabel(done: Int, total: Int): String =
    if (total > 0) "${done.coerceAtMost(total)}/$total" else ""

private fun stepOf(task: JSONObject): StepProgress {
    fun part(done: Int, total: Int): Float =
        if (total > 0) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
    val state = task.text("state")
    val files = task.optInt("files")
    if (isWritten(task) || state in setOf("complete", "partial")) {
        return StepProgress(4, 0f, "")
    }
    return when {
        task.text("phase") == "write" -> StepProgress(3, part(task.optInt("core"), files), countLabel(task.optInt("core"), files))
        task.text("phase") == "probe" -> StepProgress(2, part(task.optInt("done"), task.optInt("total")), countLabel(task.optInt("done"), task.optInt("total")))
        task.optInt("linked") > 0 -> StepProgress(1, part(task.optInt("linked"), files), countLabel(task.optInt("linked"), files))
        else -> StepProgress(0, 0f, "")
    }
}

private fun progressRatio(task: JSONObject): Float? {
    if (!isTaskActive(task)) return 1f
    if (task.text("state") != "running") return null
    if (task.text("kind") == "import") {
        val step = stepOf(task)
        return ((step.index + step.part) / IMPORT_STEPS.size.toFloat()).coerceAtLeast(0.04f)
    }
    val total = task.optInt("total")
    return if (total > 0) (task.optInt("done").toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
}

private fun actionType(task: JSONObject): String? {
    val cancel = task.optJSONArray("cancel_ids")
    if (cancel != null && cancel.length() > 0) return "cancel"
    val retry = task.optJSONArray("retry_ids")
    if ((retry != null && retry.length() > 0) ||
        (isTaskProblem(task) && task.text("kind") in setOf("scan", "rating", "imdb"))
    ) return "retry"
    return null
}

private fun stopLabel(task: JSONObject): String = when {
    task.text("kind") == "scan" -> "停止扫描"
    task.text("state") == "queued" -> "取消排队"
    else -> "停止关联"
}

private fun titleUrl(task: JSONObject): String {
    if (task.text("kind") != "import") return ""
    val id = task.text("id").split(":").getOrNull(1).orEmpty()
    return if (Regex("^tt\\d+$").matches(id)) "/title/$id" else ""
}

private fun formatCountdown(untilSec: Double, nowSec: Double): String {
    val seconds = ceil(untilSec - nowSec).toInt().coerceAtLeast(0)
    return when {
        seconds > 3600 -> "${ceil(seconds / 3600.0).toInt()}h"
        seconds > 90 -> "${ceil(seconds / 60.0).toInt()}m"
        else -> "${seconds}s"
    }
}

private fun kindIcon(kind: String): String = when (kind) {
    "import" -> HOME
    "scan" -> "folder"
    "rating" -> "/top"
    "imdb" -> "database"
    else -> "/tasks"
}

internal class TaskIslandController(
    private val service: LocalService,
    private val scope: CoroutineScope,
    private val toast: (String) -> Unit,
    private val onLibraryUpdated: () -> Unit
) {
    var expanded by mutableStateOf(false)
    var tasks by mutableStateOf<List<JSONObject>>(emptyList())
    var services by mutableStateOf<List<JSONObject>>(emptyList())
    var active by mutableStateOf(false)
    var stale by mutableStateOf(false)
    var moment by mutableStateOf<LiveMoment?>(null)
    var expandedTaskId by mutableStateOf("")
    var queuedPending by mutableStateOf(false)
    var tick by mutableIntStateOf(0)

    private val dismissed = mutableMapOf<String, String>()
    private val seen = mutableMapOf<String, String>()
    val leavingIds = mutableStateMapOf<String, Job>()
    val details = mutableStateMapOf<String, JSONObject>()
    val pendingIds = mutableStateMapOf<String, Boolean>()
    val errors = mutableStateMapOf<String, String>()
    val pickedFiles = mutableStateMapOf<String, Int>()
    private var momentJob: Job? = null
    private var initialized = false

    private fun rank(task: JSONObject): Int = when {
        leavingIds.containsKey(task.text("id")) -> 0
        task.text("state") == "running" && isTaskActive(task) -> 1
        isTaskActive(task) -> 2
        else -> 3
    }

    fun visibleTasks(): List<JSONObject> =
        tasks.filter { task ->
            val id = task.text("id")
            leavingIds.containsKey(id) ||
                ((isTaskActive(task) || isTaskProblem(task)) && dismissed[id] != fingerprint(task))
        }.withIndex()
            .sortedWith(compareBy<IndexedValue<JSONObject>> { rank(it.value) }.thenBy { it.index })
            .map { it.value }

    fun hasActivity(): Boolean = visibleTasks().isNotEmpty() || services.isNotEmpty()

    fun hasWaitingCountdown(): Boolean {
        if (services.any { it.optDouble("until", 0.0) > 0.0 }) return true
        return visibleTasks().any { task ->
            task.optDouble("retry_at", 0.0) > 0.0 ||
                (task.optJSONObject("waits")?.length() ?: 0) > 0
        }
    }

    fun aheadCount(task: JSONObject): Int {
        val queue = visibleTasks().filter {
            it.text("kind") == "import" && isTaskActive(it) && !leavingIds.containsKey(it.text("id"))
        }
        val idx = queue.indexOfFirst { it.text("id") == task.text("id") }
        return if (idx < 0) 0 else idx
    }

    fun caption(task: JSONObject): String {
        val id = task.text("id")
        val state = task.text("state")
        if (state == "cancelled") return "已停止"
        if (leavingIds.containsKey(id) || (isWritten(task) && !isTaskProblem(task)) || state == "complete") {
            return if (task.text("kind") == "import") {
                val files = task.optInt("files")
                if (files > 0) "已入库 $files 个视频" else "关联完成"
            } else "完成"
        }
        if (state == "waiting") return "等待重试"
        if (state == "queued") {
            if (task.text("kind") != "import") return "排队中"
            val ahead = aheadCount(task)
            return if (ahead > 0) "排队中 · 前面还有 $ahead 项" else "排队中 · 下一个开始"
        }
        if (state == "failed") return if (task.text("kind") == "import") "关联失败" else "失败"
        if (state == "partial") return "需处理"
        if (task.text("kind") == "import") {
            val step = stepOf(task)
            val stepName = IMPORT_STEPS.getOrNull(step.index) ?: "进行中"
            return listOf(stepName, step.count).filter(String::isNotBlank).joinToString(" ")
        }
        val phase = task.text("phase")
        val label = PHASE_LABELS[phase] ?: phase.ifBlank { "进行中" }
        return listOf(label, countLabel(task.optInt("done"), task.optInt("total"))).filter(String::isNotBlank).joinToString(" ")
    }

    fun compactLabel(visible: List<JSONObject>): String {
        if (stale) return "重连中"
        if (visible.isEmpty()) return "等待恢复"
        if (visible.size > 1) return "${visible.size} 项任务"
        val task = visible.first()
        val state = task.text("state")
        if (state == "queued") return "排队中"
        if (state != "running" || !isTaskActive(task)) return caption(task)
        val value = progressRatio(task)
        val label = mapOf("scan" to "扫描", "rating" to "评分", "import" to "关联", "imdb" to "更新")[task.text("kind")]
        return if (value == null) (label ?: "进行") + "中"
        else listOfNotNull(label, "${(value * 100f).roundToInt()}%").joinToString(" ")
    }

    fun alertTone(visible: List<JSONObject>): String = when {
        stale -> "warning"
        visible.any { it.text("state") == "failed" && !leavingIds.containsKey(it.text("id")) } -> "danger"
        visible.any { isTaskProblem(it) && !leavingIds.containsKey(it.text("id")) } -> "warning"
        else -> ""
    }

    fun serviceName(key: String): String =
        services.find { it.text("service") == key }?.text("name")?.ifBlank { key } ?: key

    private fun showMoment(title: String, text: String, tone: String = "") {
        if (!initialized || expanded) return
        momentJob?.cancel()
        moment = LiveMoment(title, text, tone)
        momentJob = scope.launch {
            delay(2800)
            moment = null
        }
    }

    private fun scheduleLeave(id: String, immediate: Boolean = false) {
        leavingIds[id]?.cancel()
        val finish = {
            leavingIds.remove(id)
            tasks.find { it.text("id") == id }?.let { dismissed[id] = fingerprint(it) }
            if (expandedTaskId == id) expandedTaskId = ""
            tick++
        }
        if (immediate) {
            finish()
            return
        }
        leavingIds[id] = scope.launch {
            delay(2400)
            finish()
        }
    }

    fun dismissTask(id: String) {
        scheduleLeave(id, immediate = true)
    }

    private fun observe() {
        for (task in tasks) {
            val id = task.text("id")
            val fp = fingerprint(task)
            val isAct = isTaskActive(task)
            val isProb = isTaskProblem(task)
            if (isAct && dismissed.containsKey(id)) dismissed.remove(id)
            val wasActive = seen[id] in ACTIVE_STATES
            if (!isAct && !isProb && dismissed[id] != fp && !leavingIds.containsKey(id)) {
                if (wasActive) {
                    scheduleLeave(id)
                    val cancelled = task.text("state") == "cancelled"
                    val msg = when {
                        cancelled -> "已停止"
                        task.text("kind") == "import" -> "关联完成"
                        else -> "完成"
                    }
                    showMoment(task.text("name"), msg, if (cancelled) "" else "success")
                } else {
                    dismissed[id] = fp
                }
            }
            if (wasActive && isProb) {
                val msg = if (task.text("state") == "failed") {
                    if (task.text("kind") == "import") "关联失败" else "失败"
                } else "需处理"
                showMoment(task.text("name"), msg, if (task.text("state") == "failed") "danger" else "warning")
            }
            if (!isAct && leavingIds.containsKey(id) && isProb) {
                leavingIds.remove(id)?.cancel()
            }
            seen[id] = if (isAct || isProb) task.text("state") else "complete"
        }
        initialized = true
    }

    suspend fun pollOnce() {
        try {
            val result = service.request("/manager/tasks")
            stale = false
            tasks = result.rows("tasks")
            services = result.rows("services")
            active = result.optBoolean("active")
            observe()
            if (expanded && expandedTaskId.isNotEmpty()) {
                loadDetail(expandedTaskId)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (initialized) stale = true
        }
    }

    fun refreshNow() {
        scope.launch { pollOnce() }
    }

    fun openPanel() {
        momentJob?.cancel()
        moment = null
        expanded = true
        refreshNow()
    }

    fun closePanel() {
        expanded = false
        expandedTaskId = ""
    }

    fun toggleTask(task: JSONObject) {
        val id = task.text("id")
        val finishing = leavingIds.containsKey(id) || (!isTaskActive(task) && !isTaskProblem(task))
        if (finishing) return
        if (expandedTaskId == id) {
            expandedTaskId = ""
        } else {
            expandedTaskId = id
            if (task.text("kind") == "import") {
                scope.launch { loadDetail(id) }
            }
        }
    }

    private suspend fun loadDetail(id: String) {
        val task = tasks.find { it.text("id") == id } ?: return
        if (task.text("kind") != "import") return
        try {
            details[id] = service.request("/manager/tasks/detail?id=" + Uri.encode(id))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
    }

    fun performAction(task: JSONObject, type: String, file: JSONObject? = null) {
        val id = task.text("id")
        if (pendingIds[id] == true) return
        pendingIds[id] = true
        errors.remove(id)
        scope.launch {
            try {
                val kind = task.text("kind")
                val stopScan = kind == "scan" && type == "cancel"
                val url = when (kind) {
                    "imdb" -> "/settings/imdb-episodes"
                    "scan" -> if (stopScan) "/manager/discovery" else "/manager/discovery?refresh=1"
                    "rating" -> "/manager/ratings/refresh"
                    else -> "/manager/association/jobs"
                }
                val body = when {
                    kind == "import" -> {
                        val ids = if (file != null) {
                            JSONArray().put(file.get("job_id"))
                        } else {
                            task.optJSONArray(if (type == "cancel") "cancel_ids" else "retry_ids") ?: JSONArray()
                        }
                        JSONObject().put("action", type).put("ids", ids).apply {
                            if (file != null) put("indexes", JSONArray().put(file.optInt("index")))
                        }
                    }
                    stopScan -> JSONObject().put("action", "cancel")
                    else -> JSONObject()
                }
                service.request(url, body)
                dismissed.remove(id)
                if (type == "retry") seen[id] = "queued"
                pollOnce()
                onLibraryUpdated()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val message = if (e is ServiceError) e.message.orEmpty() else "操作失败，请重试"
                errors[id] = message
                if (!expanded || expandedTaskId != id) toast(message)
            } finally {
                pendingIds.remove(id)
            }
        }
    }

    fun cancelAllQueued() {
        val ids = JSONArray()
        visibleTasks().filter {
            it.text("kind") == "import" && it.text("state") == "queued" && isTaskActive(it)
        }.forEach { task ->
            val arr = task.optJSONArray("cancel_ids") ?: return@forEach
            for (i in 0 until arr.length()) ids.put(arr.get(i))
        }
        if (ids.length() == 0 || queuedPending) return
        queuedPending = true
        scope.launch {
            try {
                service.request("/manager/association/jobs", JSONObject().put("action", "cancel").put("ids", ids))
                pollOnce()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                toast(if (e is ServiceError) e.message.orEmpty() else "取消失败，请重试")
            } finally {
                queuedPending = false
            }
        }
    }
}

@Composable
internal fun DynamicIslandPill(
    controller: TaskIslandController,
    compact: Boolean,
    isPrimaryTab: Boolean,
    light: Boolean,
    backdrop: GraphicsLayer?,
    modifier: Modifier = Modifier
) {
    val visible = controller.visibleTasks()
    val hasActivity = controller.hasActivity()
    val live = controller.moment
    if (!isPrimaryTab && !hasActivity && live == null) return

    val ink = MaterialTheme.colorScheme.onSurface
    val alertTone = controller.alertTone(visible)

    Box(modifier) {
        FrostedSurface(
            light = light,
            backdrop = backdrop,
            shape = CircleShape,
            modifier = if (compact) Modifier.size(MovieLayout.circle)
                else Modifier.widthIn(min = MovieLayout.circle, max = 264.dp)
        ) {
            Box(
                Modifier
                    .animateContentSize(spring(dampingRatio = .82f, stiffness = 420f))
                    .then(if (compact) Modifier.fillMaxSize() else Modifier.heightIn(min = MovieLayout.circle))
                    .pressable(role = Role.Button) { controller.openPanel() }
                    .semantics {
                        contentDescription = when {
                            live != null -> "${live.title}，${live.caption}"
                            hasActivity -> "后台任务：${controller.compactLabel(visible)}，点击打开灵动岛"
                            else -> "打开灵动岛"
                        }
                    }
                    .padding(horizontal = if (compact) 0.dp else if (hasActivity || live != null) 8.dp else 13.dp),
                contentAlignment = Alignment.Center
            ) {
                when {
                    compact && (live != null || hasActivity) -> {
                        val task = visible.firstOrNull()
                        IslandThumb(task, size = 26.dp, light = light, circled = true)
                        val ratio = task?.let(::progressRatio)
                        ProgressRing(ratio, task != null && isTaskActive(task) && ratio == null,
                            toneColor(live?.tone ?: alertTone, light, ink), ink.copy(.16f), 34.dp)
                    }
                    live != null -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(end = 6.dp)
                        ) {
                            val first = visible.firstOrNull()
                            IslandThumb(first, size = 28.dp, light = light)
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(
                                    live.title,
                                    color = ink,
                                    fontSize = 12.sp,
                                    lineHeight = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 160.dp)
                                )
                                Text(
                                    live.caption,
                                    color = toneColor(live.tone, light, ink.copy(.72f)),
                                    fontSize = 11.sp,
                                    lineHeight = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 160.dp)
                                )
                            }
                        }
                    }
                    hasActivity -> {
                        val shown = visible.take(3)
                        val primary = shown.firstOrNull()
                        val ringTone = when {
                            primary == null -> "warning"
                            controller.leavingIds.containsKey(primary.text("id")) -> "success"
                            primary.text("state") == "failed" -> "danger"
                            isTaskProblem(primary) -> "warning"
                            else -> ""
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(contentAlignment = Alignment.CenterStart) {
                                Row(horizontalArrangement = Arrangement.spacedBy((-9).dp)) {
                                    shown.asReversed().forEachIndexed { idx, task ->
                                        val front = idx == shown.lastIndex
                                        Box(
                                            Modifier
                                                .size(28.dp)
                                                .scale(if (front) 1f else .84f)
                                                .alpha(if (front) 1f else .78f)
                                        ) {
                                            IslandThumb(task, size = 28.dp, light = light, circled = true)
                                        }
                                    }
                                    if (shown.isEmpty()) {
                                        IslandThumb(null, size = 28.dp, light = light, circled = true)
                                    }
                                }
                            }
                            if (visible.size > 3) {
                                Text(
                                    "+${visible.size - 3}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelSmall.tabular,
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Text(
                                controller.compactLabel(visible),
                                color = ink,
                                style = MaterialTheme.typography.bodySmall.tabular,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            ProgressRing(
                                ratio = if (primary == null) null else progressRatio(primary),
                                indeterminate = primary != null && isTaskActive(primary) && primary.text("state") == "running" && progressRatio(primary) == null,
                                color = toneColor(ringTone, light, ink),
                                trackColor = ink.copy(.16f),
                                size = 20.dp
                            )
                        }
                    }
                    compact -> {
                        Glyph("/catalog", ink, Modifier.size(19.dp))
                    }
                    else -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Glyph("/catalog", ink, Modifier.size(17.dp))
                            Text(
                                "浏览",
                                color = ink,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1
                            )
                            Glyph("chevron-down", ink.copy(.65f), Modifier.size(14.dp))
                        }
                    }
                }
            }
        }
        if (alertTone.isNotEmpty() && hasActivity) {
            val dotColor = toneColor(alertTone, light, ink)
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-5).dp, y = 5.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
                    .border(1.2.dp, MaterialTheme.colorScheme.background, CircleShape)
            )
        }
    }
}

@Composable
internal fun DynamicIslandOverlay(
    controller: TaskIslandController,
    currentPath: String,
    pillSize: IntSize,
    pillInset: Dp,
    light: Boolean,
    edge: Dp,
    backdrop: GraphicsLayer?,
    open: (String) -> Unit
) {
    val progress = rememberPanelProgress(controller.expanded, true, controller::closePanel)
    val exiting by remember { derivedStateOf { progress.value > 0f } }
    if (!controller.expanded && !exiting) return

    val nowSec by produceState(System.currentTimeMillis() / 1000.0, controller.tick, controller.hasWaitingCountdown()) {
        value = System.currentTimeMillis() / 1000.0
        if (!controller.hasWaitingCountdown()) return@produceState
        while (true) {
            delay(1000)
            value = System.currentTimeMillis() / 1000.0
        }
    }
    val visible = controller.visibleTasks()
    val ink = MaterialTheme.colorScheme.onSurface

    Box(
        Modifier
            .fillMaxSize()
            .zIndex(20f)
            .drawBehind { drawRect(Color.Black.copy((if (light) .14f else .34f) * progress.value.coerceIn(0f, 1f))) }
            .clickable(remember { MutableInteractionSource() }, null) { controller.closePanel() }
    ) {
        Box {
            BoxWithConstraints(
                Modifier
                    .topSafePadding()
                    .navigationBarsPadding()
                    .padding(start = edge, end = edge, top = MovieLayout.circleTop, bottom = 16.dp)
            ) {
                val panelWidth = minOf(388.dp, maxWidth)
                val maxPanelHeight = (maxHeight * .82f).coerceIn(240.dp, 680.dp)
                FrostedSurface(
                    light = light,
                    backdrop = backdrop,
                    shape = RoundedCornerShape(26.dp),
                    elevation = 16.dp,
                    surfaceAlpha = if (backdrop == null) .96f else if (light) .72f else .78f,
                    modifier = Modifier
                        .width(panelWidth)
                        .heightIn(max = maxPanelHeight)
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = progress.value.coerceAtLeast(1f)
                            scaleY = scaleX
                            alpha = (progress.value * 6f).coerceIn(0f, 1f)
                        }
                        .islandReveal(progress, pillSize, with(LocalDensity.current) { pillInset.toPx() })
                        .clickable(remember { MutableInteractionSource() }, null) { }
                ) {
                    Column(Modifier.graphicsLayer {
                        alpha = ((progress.value - .42f) / .58f).coerceIn(0f, 1f)
                        translationY = (1f - alpha) * 6.dp.toPx()
                    }.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // 顶部标题与收起钮
                        Row(
                            Modifier.fillMaxWidth().padding(start = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (visible.isNotEmpty()) "后台任务 · ${visible.size}" else "MovieDB",
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium.tabular,
                                color = ink
                            )
                            Surface(
                                onClick = { controller.closePanel() },
                                shape = CircleShape,
                                color = ink.copy(if (light) .08f else .11f),
                                modifier = Modifier.size(34.dp).semantics { contentDescription = "收起灵动岛" }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Glyph("chevron-up", ink, Modifier.size(18.dp))
                                }
                            }
                        }

                        // 四项浏览快捷入口
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            QUICK_ROUTES.forEach { (route, label, icon) ->
                                val selected = currentPath == route || (route == "/catalog" && currentPath.startsWith("/shelves/"))
                                Column(
                                    Modifier
                                        .weight(1f)
                                        .heightIn(min = 64.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .background(if (selected) ink.copy(if (light) .16f else .22f) else if (light) Color.White.copy(.55f) else ink.copy(.09f))
                                        .clickable {
                                            controller.closePanel()
                                            open(route)
                                        }
                                        .padding(horizontal = 4.dp, vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)
                                ) {
                                    Glyph(icon, ink, Modifier.size(20.dp))
                                    Text(
                                        label,
                                        fontSize = 11.sp,
                                        lineHeight = 14.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        if (controller.stale || visible.isNotEmpty() || controller.services.isNotEmpty()) {
                            HorizontalDivider(thickness = Dp.Hairline, color = ink.copy(.11f))
                        }

                        // 任务中心标题行仅在无任务或需要提醒状态时显示，避免与顶栏“后台任务 · N”重复
                        if (visible.isEmpty() || controller.stale) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    if (visible.isEmpty()) "当前没有后台任务" else "连接中断，正在重试",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (controller.stale) toneColor("warning", light, ink) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Column(
                            Modifier
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (controller.services.isNotEmpty()) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(MaterialTheme.shapes.small)
                                        .background(toneColor("warning", light, ink).copy(.12f))
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    val warn = toneColor("warning", light, ink)
                                    Glyph("hourglass", warn, Modifier.size(16.dp))
                                    Text(
                                        controller.services.joinToString("；") { "${it.text("name")} · ${it.text("reason")}" },
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = warn
                                    )
                                    val minUntil = controller.services.mapNotNull {
                                        it.optDouble("until", 0.0).takeIf { v -> v > 0.0 }
                                    }.minOrNull()
                                    if (minUntil != null) {
                                        Text(
                                            formatCountdown(minUntil, nowSec),
                                            style = MaterialTheme.typography.labelSmall.tabular,
                                            fontSize = 11.sp,
                                            lineHeight = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = warn
                                        )
                                    }
                                }
                            }

                            if (visible.isNotEmpty() || controller.services.isNotEmpty()) {
                                visible.forEach { task ->
                                    TaskIslandCard(
                                        task = task,
                                        controller = controller,
                                        light = light,
                                        nowSec = nowSec,
                                        open = { route ->
                                            controller.closePanel()
                                            open(route)
                                        }
                                    )
                                }
                                val queuedCount = visible.count {
                                    it.text("kind") == "import" &&
                                        it.text("state") == "queued" &&
                                        isTaskActive(it) &&
                                        (it.optJSONArray("cancel_ids")?.length() ?: 0) > 0 &&
                                        !controller.leavingIds.containsKey(it.text("id"))
                                }
                                if (queuedCount > 1) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        TextButton(
                                            onClick = { controller.cancelAllQueued() },
                                            enabled = !controller.queuedPending
                                        ) {
                                            Text("取消排队中的 $queuedCount 项", style = MaterialTheme.typography.bodySmall)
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
}

@Composable
private fun TaskIslandCard(
    task: JSONObject,
    controller: TaskIslandController,
    light: Boolean,
    nowSec: Double,
    open: (String) -> Unit
) {
    val id = task.text("id")
    val ink = MaterialTheme.colorScheme.onSurface
    val finishing = controller.leavingIds.containsKey(id) || (!isTaskActive(task) && !isTaskProblem(task))
    val isProblem = isTaskProblem(task) && !finishing
    val isFailed = task.text("state") == "failed" && !finishing
    val isExpanded = controller.expandedTaskId == id && !finishing
    val running = isTaskActive(task) && !finishing && task.text("state") == "running"
    val ratio = progressRatio(task)
    val pending = controller.pendingIds[id] == true
    val cardTone = when {
        finishing -> "success"
        isFailed -> "danger"
        isProblem -> "warning"
        else -> ""
    }
    val captionColor = toneColor(cardTone, light, ink.copy(.68f))
    val cardBg = ink.copy(if (isExpanded) (if (light) .09f else .12f) else (if (light) .05f else .065f))
    val detail = if (task.text("kind") == "import") controller.details[id] else null
    val href = if (finishing && task.text("state") != "cancelled") titleUrl(task) else ""
    val actType = actionType(task)

    Column(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(cardBg)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = !finishing) { controller.toggleTask(task) }
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val hasPoster = task.text("kind") == "import" && task.text("poster").isNotBlank()
            IslandThumb(task, size = 36.dp, tall = hasPoster, light = light)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        task.text("name"),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (running && ratio != null) {
                        Text(
                            "${(ratio * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.bodySmall.tabular,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    controller.caption(task),
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = captionColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (running) {
                    if (ratio == null) {
                        SmoothIndeterminateBar(ink, ink.copy(.14f))
                    } else {
                        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(ink.copy(.14f))) {
                            Box(Modifier.fillMaxWidth(ratio.coerceIn(.04f, 1f)).fillMaxHeight().background(ink, CircleShape))
                        }
                    }
                }
            }
            when {
                href.isNotEmpty() -> {
                    TextButton(onClick = { open(href) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                        Text("打开作品", style = MaterialTheme.typography.bodySmall)
                    }
                }
                !isExpanded && !finishing && isTaskActive(task) && actType == "cancel" -> {
                    Surface(
                        onClick = { controller.performAction(task, "cancel") },
                        enabled = !pending,
                        shape = CircleShape,
                        color = ink.copy(.09f),
                        modifier = Modifier.size(34.dp).semantics { contentDescription = "${stopLabel(task)}：${task.text("name")}" }
                    ) {
                        Box(contentAlignment = Alignment.Center) { Glyph("x", ink, Modifier.size(16.dp)) }
                    }
                }
            }
        }

        AnimatedVisibility(visible = isExpanded) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val files = detail?.rows("files").orEmpty()
                val meta = detail?.text("meta").orEmpty()
                if (meta.isNotBlank()) {
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = ink.copy(.9f))
                }
                if (task.text("kind") == "import" && task.text("state") == "running" && isTaskActive(task)) {
                    ImportStepsBar(task, light)
                }
                if (isTaskActive(task)) {
                    val currentNames = task.strings("current")
                    val currentMore = task.optInt("current_more")
                    val currentText = if (currentNames.isNotEmpty()) {
                        currentNames.joinToString("、") + if (currentMore > 0) " 等 ${currentNames.size + currentMore} 个" else ""
                    } else ""
                    val line = when {
                        detail?.text("current").orEmpty().isNotBlank() -> "正在读取 ${detail!!.text("current")}"
                        currentText.isNotBlank() -> "正在处理：$currentText"
                        task.text("kind") == "scan" -> {
                            if (task.text("phase") == "recognizing") {
                                listOf(
                                    if (task.optInt("total") > 0) "已识别 ${countLabel(task.optInt("done"), task.optInt("total"))}" else "",
                                    task.text("detail")
                                ).filter(String::isNotBlank).joinToString(" · ")
                            } else {
                                if (task.optInt("total") > 0) "已扫描目录 ${countLabel(task.optInt("done"), task.optInt("total"))}" else "正在列出目录"
                            }
                        }
                        task.text("kind") == "rating" -> {
                            listOf(
                                task.text("detail").takeIf(String::isNotBlank)?.let { "正在刷新：$it" }.orEmpty(),
                                countLabel(task.optInt("done"), task.optInt("total"))
                            ).filter(String::isNotBlank).joinToString(" · ")
                        }
                        else -> task.text("detail")
                    }
                    if (line.isNotBlank()) {
                        Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    val waits = task.optJSONObject("waits")
                    val warn = toneColor("warning", light, ink)
                    if (task.text("state") == "waiting" && task.optDouble("retry_at", 0.0) > 0.0 && (waits == null || waits.length() == 0)) {
                        Text(
                            "等待服务恢复，${formatCountdown(task.optDouble("retry_at"), nowSec)} 后自动重试。",
                            style = MaterialTheme.typography.bodySmall.tabular,
                            color = warn
                        )
                    }
                    if (waits != null) {
                        val keys = waits.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            val wait = waits.optJSONObject(key) ?: continue
                            val until = wait.optDouble("until", 0.0).takeIf { it > 0.0 } ?: task.optDouble("retry_at", 0.0)
                            val attempts = task.optInt("attempts")
                            val note = buildList {
                                add(controller.serviceName(key))
                                if (wait.text("reason").isNotBlank()) add(wait.text("reason"))
                                if (until > 0.0) add(formatCountdown(until, nowSec))
                                if (attempts > 1) add("第 $attempts 次重试")
                            }.joinToString(" · ")
                            Text(note, style = MaterialTheme.typography.bodySmall.tabular, color = warn)
                        }
                    }
                }

                if (files.size == 1) {
                    val file = files.first()
                    val singleText = if (file.text("state") in setOf("done", "active")) {
                        listOf(file.text("name"), file.text("detail")).filter(String::isNotBlank).joinToString(" · ")
                    } else file.text("name")
                    Text(singleText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                } else if (files.size > 1) {
                    FileGrid(id, files, controller, light)
                }

                if (isProblem) {
                    val outcome = detail?.text("outcome").orEmpty()
                    if (outcome.isNotBlank() && files.size > 1) {
                        Text(outcome, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = ink)
                    }
                    val failedFiles = files.filter { it.text("state") == "failed" }
                    val failedPositions = failedFiles.mapNotNull { it.text("position").takeIf(String::isNotBlank) }.toSet()
                    val failedReasons = failedFiles.map { it.text("detail") }.toSet()
                    val extraIssues = task.rows("issues").filter { issue ->
                        !(issue.text("stage") == "probe" && issue.text("label").isBlank()) &&
                            issue.text("label") !in failedPositions &&
                            issue.text("reason") !in failedReasons
                    }.mapNotNull { issue ->
                        listOf(
                            issue.text("label"),
                            issue.text("service").takeIf(String::isNotBlank)?.let { controller.serviceName(it) }.orEmpty(),
                            issue.text("reason")
                        ).filter(String::isNotBlank).joinToString(" · ").takeIf(String::isNotBlank)
                    }.distinct()
                    val issueColor = toneColor(if (isFailed) "danger" else "warning", light, ink)
                    if (failedFiles.isNotEmpty() || extraIssues.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            failedFiles.take(5).forEach { file ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        "${file.text("position").ifBlank { file.text("name") }} · ${file.text("detail")}",
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = issueColor
                                    )
                                    if (!file.isNull("job_id") && !isTaskActive(task)) {
                                        TextButton(
                                            onClick = { controller.performAction(task, "retry", file) },
                                            enabled = !pending,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) { Text("重试", style = MaterialTheme.typography.bodySmall) }
                                    }
                                }
                            }
                            if (failedFiles.size > 5) {
                                Text("另有 ${failedFiles.size - 5} 个文件失败", style = MaterialTheme.typography.bodySmall, color = issueColor)
                            }
                            extraIssues.forEach { line ->
                                Text(line, style = MaterialTheme.typography.bodySmall, color = issueColor)
                            }
                        }
                    }
                }

                controller.errors[id]?.let { err ->
                    Text(err, style = MaterialTheme.typography.bodySmall, color = toneColor("danger", light, ink))
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isProblem) {
                        TextButton(onClick = { controller.dismissTask(id) }) {
                            Text("忽略", style = MaterialTheme.typography.labelMedium, color = ink.copy(.78f))
                        }
                    }
                    if (actType != null && !(actType == "cancel" && !isTaskActive(task))) {
                        if (actType == "cancel") {
                            OutlinedButton(
                                onClick = { controller.performAction(task, "cancel") },
                                enabled = !pending,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                modifier = Modifier.heightIn(min = 34.dp)
                            ) { Text(stopLabel(task), style = MaterialTheme.typography.bodySmall) }
                        } else {
                            Button(
                                onClick = { controller.performAction(task, "retry") },
                                enabled = !pending,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                modifier = Modifier.heightIn(min = 34.dp)
                            ) { Text("重试", style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportStepsBar(task: JSONObject, light: Boolean) {
    val step = stepOf(task)
    val files = task.optInt("files")
    val ink = MaterialTheme.colorScheme.onSurface
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        IMPORT_STEPS.forEachIndexed { index, label ->
            val state = when {
                index < step.index -> "done"
                index == step.index -> "active"
                else -> "pending"
            }
            val fill = when (state) {
                "done" -> 1f
                "active" -> step.part.coerceAtLeast(0.08f)
                else -> 0f
            }
            val count = if ((index == 1 || index == 2) && state != "pending" && files > 1) {
                if (state == "done") countLabel(files, files) else step.count.ifBlank { countLabel(0, files) }
            } else ""
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(ink.copy(.14f))) {
                    if (fill > 0f) {
                        Box(Modifier.fillMaxWidth(fill).fillMaxHeight().background(ink, CircleShape))
                    }
                }
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (state == "active") FontWeight.SemiBold else FontWeight.Normal,
                    color = if (state == "active") ink.copy(.96f) else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (count.isNotEmpty()) {
                    Text(count, style = MaterialTheme.typography.labelSmall.tabular, lineHeight = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun FileGrid(taskId: String, files: List<JSONObject>, controller: TaskIslandController, light: Boolean) {
    val ink = MaterialTheme.colorScheme.onSurface
    val grouped = remember(files) {
        files.withIndex().groupBy { (_, file) -> if (file.isNull("season")) -1 else file.optInt("season", -1) }
    }
    val picked = controller.pickedFiles[taskId]
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 124.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            grouped.forEach { (season, entries) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (season < 0) "其他" else "S$season",
                        Modifier.width(28.dp).padding(top = 7.dp),
                        style = MaterialTheme.typography.labelSmall.tabular,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        entries.chunked(5).forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                row.forEach { (index, file) ->
                                    val st = file.text("state")
                                    val bg = when (st) {
                                        "done", "active" -> ink
                                        "failed" -> toneColor("danger", light, ink)
                                        "skipped" -> toneColor("danger", light, ink).copy(.36f)
                                        else -> ink.copy(.12f)
                                    }
                                    val fg = when (st) {
                                        "done", "active" -> MaterialTheme.colorScheme.background
                                        "failed" -> Color.White
                                        else -> ink
                                    }
                                    val epText = Regex("S\\d+E(\\d+)").find(file.text("position"))?.groupValues?.get(1)
                                        ?.toIntOrNull()?.toString().orEmpty()
                                    val selected = picked == index
                                    Box(
                                        Modifier
                                            .weight(1f)
                                            .heightIn(min = 30.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(bg)
                                            .then(if (selected) Modifier.border(1.5.dp, ink, RoundedCornerShape(6.dp)) else Modifier)
                                            .clickable {
                                                if (selected) controller.pickedFiles.remove(taskId)
                                                else controller.pickedFiles[taskId] = index
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            epText.ifBlank { (index + 1).toString() },
                                            style = MaterialTheme.typography.labelSmall.tabular,
                                            fontSize = 11.sp,
                                            lineHeight = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = fg
                                        )
                                    }
                                }
                                repeat(5 - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        }
        val summaryLine = if (picked != null && picked in files.indices) {
            val f = files[picked]
            listOf(f.text("position"), f.text("name"), f.text("detail")).filter(String::isNotBlank).joinToString(" · ")
        } else {
            FILE_STATE_LABELS.entries.mapNotNull { (key, label) ->
                val count = files.count { it.text("state") == key }
                if (count > 0) "$label $count" else null
            }.joinToString(" · ")
        }
        if (summaryLine.isNotBlank()) {
            Text(summaryLine, fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun IslandThumb(task: JSONObject?, size: Dp, tall: Boolean = false, light: Boolean, circled: Boolean = false) {
    val ink = MaterialTheme.colorScheme.onSurface
    val width = size
    val height = if (tall) size * 1.5f else size
    val shape = if (circled || !tall) CircleShape else RoundedCornerShape(6.dp)
    val poster = task?.takeIf { it.text("kind") == "import" }?.text("poster").orEmpty()
    val icon = if (task == null) "hourglass" else kindIcon(task.text("kind"))
    Box(
        Modifier
            .size(width, height)
            .clip(shape)
            .background(ink.copy(if (light) .10f else .14f))
            .then(if (circled) Modifier.border(1.5.dp, MaterialTheme.colorScheme.background, shape) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        Glyph(icon, ink.copy(.78f), Modifier.size((size.value * .48f).dp))
        if (poster.isNotBlank()) {
            Artwork(poster, Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun SmoothIndeterminateBar(color: Color, trackColor: Color) {
    val transition = rememberInfiniteTransition(label = "smooth-bar")
    val offset by transition.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(1150, easing = LinearEasing), RepeatMode.Restart),
        label = "bar-offset"
    )
    Canvas(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(trackColor)) {
        val barWidth = size.width * 0.35f
        val left = offset * size.width
        drawRoundRect(
            color = color,
            topLeft = androidx.compose.ui.geometry.Offset(left, 0f),
            size = androidx.compose.ui.geometry.Size(barWidth, size.height),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2f)
        )
    }
}

@Composable
private fun ProgressRing(ratio: Float?, indeterminate: Boolean, color: Color, trackColor: Color, size: Dp) {
    val sweep = if (indeterminate) 96f else ((ratio ?: 0f).coerceIn(0f, 1f) * 360f)
    val start = if (indeterminate) {
        val transition = rememberInfiniteTransition(label = "island-ring")
        val angle by transition.animateFloat(
            initialValue = -90f,
            targetValue = 270f,
            animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Restart),
            label = "ring-angle"
        )
        angle
    } else -90f
    Canvas(Modifier.size(size)) {
        val stroke = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
        drawArc(trackColor, 0f, 360f, useCenter = false, style = stroke)
        if (sweep > 0f) {
            drawArc(color, start, sweep, useCenter = false, style = stroke)
        }
    }
}
