package io.moviedb.standalone

import android.net.Uri
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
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
private val EXTRA_STEPS = mapOf("image" to "下载图片", "rating" to "获取评分", "derive" to "生成预览图", "enrich" to "补齐资料")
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

internal data class LiveMoment(val title: String, val caption: String, val tone: String = "")
private data class StepProgress(val index: Int, val part: Float, val count: String)

private fun isWritten(task: JSONObject): Boolean =
    task.text("kind") == "import" && task.optInt("files") > 0 && task.optInt("core") >= task.optInt("files")

private fun isTaskActive(task: JSONObject): Boolean =
    task.text("state") in ACTIVE_STATES

private fun extraStep(task: JSONObject): String? =
    if (task.text("kind") == "import" && task.text("state") == "running")
        EXTRA_STEPS[task.text("phase")] else null

private fun extraCaption(task: JSONObject, label: String): String {
    val done = task.optInt("done")
    val count = countLabel(done, task.optInt("total"))
    return when {
        count.isNotEmpty() -> "$label $count"
        task.text("phase") == "derive" && done > 0 -> "已生成 $done 张预览图"
        else -> "正在$label"
    }
}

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
        task.text("phase") == "write" || extraStep(task) != null ->
            StepProgress(3, part(task.optInt("core"), files), countLabel(task.optInt("core"), files))
        task.text("phase") == "probe" -> StepProgress(2, part(task.optInt("done"), task.optInt("total")), countLabel(task.optInt("done"), task.optInt("total")))
        task.optInt("linked") > 0 -> StepProgress(1, part(task.optInt("linked"), files), countLabel(task.optInt("linked"), files))
        else -> StepProgress(0, 0f, "")
    }
}

private fun progressRatio(task: JSONObject): Float? {
    if (!isTaskActive(task)) return 1f
    if (task.text("state") != "running") return null
    val extra = extraStep(task)
    if (task.text("kind") == "import" && extra == null) {
        val step = stepOf(task)
        return ((step.index + step.part) / IMPORT_STEPS.size.toFloat()).coerceAtLeast(0.04f)
    }
    val total = task.optInt("total")
    val done = task.optInt("done")
    if (total <= 0 || (extra != null && done >= total)) return null
    return (done.toFloat() / total).coerceIn(0f, 1f)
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
    isWritten(task) -> "停止补齐"
    task.text("state") == "queued" -> "取消排队"
    else -> "停止关联"
}

private val VALID_TITLE_ID = Regex("^(?:tt\\d+|tmdb-(?:m|tv)-\\d+|local-[a-z0-9]{6,24})$")

private fun titleUrl(task: JSONObject): String {
    if (task.text("kind") != "import") return ""
    val id = task.text("id").split(":").getOrNull(1).orEmpty()
    return if (VALID_TITLE_ID.matches(id)) "/title/$id" else ""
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
    "rating" -> "star"
    "imdb" -> "database"
    else -> "/tasks"
}

internal class TaskIslandController(
    private val service: LocalService,
    private val scope: CoroutineScope,
    private val toast: (String) -> Unit,
    private val onLibraryUpdated: () -> Unit
) {
    val reveal = Animatable(0f)
    var expanded by mutableStateOf(false)
    val panelVisible by derivedStateOf { expanded || reveal.value > 0f }
    var tasks by mutableStateOf<List<JSONObject>>(emptyList())
    var services by mutableStateOf<List<JSONObject>>(emptyList())
    var pipeline by mutableStateOf<JSONObject?>(null)
    var active by mutableStateOf(false)
    var synced by mutableStateOf(false)
    var stale by mutableStateOf(false)
    var pendingIssues by mutableStateOf(0)
    var moment by mutableStateOf<LiveMoment?>(null)
    var expandedTaskId by mutableStateOf("")
    var queuedPending by mutableStateOf(false)

    var aiOverview by mutableStateOf<JSONObject?>(null)
    var aiLoading by mutableStateOf(false)
    var aiBusy by mutableStateOf(false)
    var aiReply by mutableStateOf("")
    var aiReplyError by mutableStateOf(false)
    var expandedIssueId by mutableStateOf("")
    var aiMorphTarget by mutableStateOf<Pair<String, String>?>(null)
    val aiCardBusy = mutableStateMapOf<String, Boolean>()
    val aiExpandedFiles = mutableStateMapOf<String, Boolean>()
    val aiHintDrafts = mutableStateMapOf<String, String>()
    private val aiAutoAdvised = mutableSetOf<String>()

    private val dismissed = mutableStateMapOf<String, String>()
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

    private val visible by derivedStateOf {
        tasks.filter { task ->
            val id = task.text("id")
            leavingIds.containsKey(id) ||
                ((isTaskActive(task) || isTaskProblem(task)) && dismissed[id] != fingerprint(task))
        }.withIndex()
            .sortedWith(compareBy<IndexedValue<JSONObject>> { rank(it.value) }.thenBy { it.index })
            .map { it.value }
    }

    fun visibleTasks(): List<JSONObject> = visible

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
        if (leavingIds.containsKey(id) || state == "complete") {
            return if (task.text("kind") == "import") {
                val files = task.optInt("files")
                if (files > 0) "已入库 $files 个视频" else "关联完成"
            } else "完成"
        }
        if (state == "waiting") return if (isWritten(task)) "已入库 · 等待重试补齐资料" else "等待重试"
        if (state == "queued") {
            if (isWritten(task)) return "已入库 · 等待补齐资料"
            if (task.text("kind") != "import") return "排队中"
            val ahead = aheadCount(task)
            return if (ahead > 0) "排队中 · 前面还有 $ahead 项" else "排队中 · 下一个开始"
        }
        if (state == "failed") return if (task.text("kind") == "import") "关联失败" else "失败"
        if (state == "partial") return if (isWritten(task)) "已入库 · 部分资料未补齐" else "需处理"
        extraStep(task)?.let {
            val written = if (isWritten(task)) "已入库" else "已入库 ${countLabel(task.optInt("core"), task.optInt("files"))}"
            return "$written · ${extraCaption(task, it)}"
        }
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
        pipeline?.let {
            val titles = it.optInt("titles")
            if (titles > 0) return "已入库 ${titles} 部"
            if (it.optInt("recognized") > 0) return "已识别 ${it.optInt("recognized")} 项"
        }
        val task = visible.first()
        extraStep(task)?.let { return extraCaption(task, it) }
        if (visible.size > 1) return "${visible.size} 项任务"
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
            if (isAct) {
                dismissed.remove(id)
                leavingIds.remove(id)?.cancel()
            }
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
            val previous = tasks.associate { it.text("id") to it.optInt("core") }
            val previousPending = pendingIssues
            val previousScan = tasks.find { it.text("kind") == "scan" }?.text("state").orEmpty()
            tasks = result.rows("tasks")
            pipeline = result.optJSONObject("pipeline")
            pendingIssues = result.optInt("pending_issues", 0)
            // 快速入库可能在两次轮询之间完成，缺少海报时也要刷新首页。
            if (tasks.any { it.text("kind") == "import" && it.optInt("core") > (previous[it.text("id")] ?: 0) }) {
                onLibraryUpdated()
            }
            services = result.rows("services")
            active = result.optBoolean("active")
            synced = true
            observe()
            if (expanded && expandedTaskId.isNotEmpty()) {
                loadDetail(expandedTaskId)
            }
            val currentScan = tasks.find { it.text("kind") == "scan" }?.text("state").orEmpty()
            if (expanded && aiMorphTarget == null && (pendingIssues != previousPending || currentScan != previousScan)) {
                loadAiOverview(silent = true)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            synced = true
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
        loadAiOverview(silent = aiOverview != null)
    }

    fun closePanel() {
        expanded = false
    }

    fun loadAiOverview(silent: Boolean = false) {
        if (!silent) aiLoading = true
        scope.launch {
            try {
                val data = service.request("/api/ai-import/overview")
                aiOverview = data
                pendingIssues = data.optInt("issue_count", data.rows("issues").size)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (!silent) {
                    aiReply = if (e is ServiceError) e.message.orEmpty() else "读取 AI 导入状态失败"
                    aiReplyError = true
                }
            } finally {
                aiLoading = false
            }
        }
    }

    fun toggleIssue(issue: JSONObject) {
        val id = issue.text("id")
        if (expandedIssueId == id) {
            expandedIssueId = ""
            if (aiMorphTarget?.first == id) aiMorphTarget = null
            return
        }
        expandedIssueId = id
        if (aiMorphTarget?.first != id) aiMorphTarget = null
        val cat = issue.text("category")
        if (cat in setOf("obfuscated_movie", "obfuscated_series", "unrecognized") &&
            !issue.optBoolean("ai_refined") && aiAutoAdvised.add(id)
        ) {
            adviseAiIssue(issue, "", silent = true)
        }
    }

    fun applyAiOption(issue: JSONObject, option: JSONObject) {
        val issueId = issue.text("id")
        val optId = option.text("id")
        if (option.optJSONObject("action")?.text("kind") == "focus_hint") {
            aiMorphTarget = issueId to optId
            return
        }
        if (aiCardBusy[issueId] == true) return
        aiCardBusy[issueId] = true
        aiReply = ""
        aiReplyError = false
        scope.launch {
            try {
                val payload = JSONObject()
                    .put("issue_id", issueId)
                    .put("option_id", optId)
                option.optJSONObject("action")?.let { payload.put("action", it) }
                val res = service.request("/api/ai-import/apply", payload)
                if (res.text("kind") == "focus_hint") {
                    aiMorphTarget = issueId to optId
                    return@launch
                }
                aiReply = ""
                aiReplyError = false
                aiOverview?.let { current ->
                    val remaining = JSONArray()
                    current.rows("issues").filter { it.text("id") != issueId }.forEach { remaining.put(it) }
                    val updated = JSONObject(current.toString())
                    updated.put("issues", remaining)
                    updated.put("issue_count", remaining.length())
                    aiOverview = updated
                    pendingIssues = remaining.length()
                }
                if (expandedIssueId == issueId) expandedIssueId = ""
                if (aiMorphTarget?.first == issueId) aiMorphTarget = null
                pollOnce()
                onLibraryUpdated()
                loadAiOverview(silent = true)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                aiReply = if (e is ServiceError) e.message.orEmpty() else "执行失败，请重试"
                aiReplyError = true
            } finally {
                aiCardBusy.remove(issueId)
            }
        }
    }

    fun adviseAiIssue(issue: JSONObject, hint: String, silent: Boolean = false) {
        val issueId = issue.text("id")
        if (aiCardBusy[issueId] == true) return
        if (!silent) {
            aiCardBusy[issueId] = true
            aiReply = ""
            aiReplyError = false
        }
        scope.launch {
            try {
                val res = service.request("/api/ai-import/advise", JSONObject()
                    .put("issue_id", issueId)
                    .put("hint", hint))
                val updatedIssue = res.optJSONObject("issue")
                if (updatedIssue != null) {
                    aiOverview?.let { current ->
                        val next = JSONArray()
                        current.rows("issues").forEach { item ->
                            next.put(if (item.text("id") == issueId) updatedIssue else item)
                        }
                        val copy = JSONObject(current.toString())
                        copy.put("issues", next)
                        aiOverview = copy
                    }
                }
                if (hint.isNotBlank()) {
                    aiHintDrafts.remove(issueId)
                    if (aiMorphTarget?.first == issueId) aiMorphTarget = null
                    aiReply = ""
                    aiReplyError = false
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (!silent) {
                    aiReply = if (e is ServiceError) e.message.orEmpty() else "匹配失败，请重试"
                    aiReplyError = true
                }
            } finally {
                aiCardBusy.remove(issueId)
            }
        }
    }

    fun sendAiChat(message: String, directAction: Boolean = false, onDone: () -> Unit = {}) {
        val text = message.trim()
        if (text.isEmpty() || aiBusy) return
        aiBusy = true
        if (directAction) { aiReply = ""; aiReplyError = false }
        scope.launch {
            try {
                val res = service.request("/api/ai-import/chat", JSONObject().put("message", text))
                res.optJSONObject("overview")?.let { ov ->
                    aiOverview = ov
                    pendingIssues = ov.optInt("issue_count", ov.rows("issues").size)
                }
                val quietIntent = directAction || res.text("intent") in setOf("scan_all", "scan_scope")
                aiReply = if (quietIntent) "" else res.text("reply")
                aiReplyError = false
                onDone()
                pollOnce()
                onLibraryUpdated()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                aiReply = if (e is ServiceError) e.message.orEmpty() else "发送失败，请重试"
                aiReplyError = true
            } finally {
                aiBusy = false
            }
        }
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
    val pendingIssues = controller.pendingIssues
    val live = controller.moment
    if (!isPrimaryTab && !hasActivity && pendingIssues <= 0 && live == null) return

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
                            hasActivity -> "后台任务：${controller.compactLabel(visible)}，点击打开 AI 导入与任务"
                            pendingIssues > 0 -> "AI 导入助手：有 $pendingIssues 项待确认，点击打开"
                            else -> "打开 AI 导入助手"
                        }
                    }
                    .padding(horizontal = if (compact) 0.dp else if (hasActivity || live != null || pendingIssues > 0) 10.dp else 11.dp),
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
                    !compact && pendingIssues > 0 -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Glyph("sparkles", ink, Modifier.size(17.dp))
                            Text(
                                "$pendingIssues 项待确认",
                                color = ink,
                                style = MaterialTheme.typography.bodySmall.tabular,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    else -> {
                        Glyph("sparkles", ink, Modifier.size(19.dp))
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
        } else if (compact && !hasActivity && pendingIssues > 0) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 2.dp, y = (-2).dp)
                    .defaultMinSize(minWidth = 17.dp, minHeight = 17.dp)
                    .clip(CircleShape)
                    .background(ink)
                    .border(1.2.dp, MaterialTheme.colorScheme.background, CircleShape)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (pendingIssues > 99) "99+" else pendingIssues.toString(),
                    color = MaterialTheme.colorScheme.background,
                    style = MaterialTheme.typography.labelSmall.tabular,
                    fontSize = 10.sp,
                    lineHeight = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun PanelButton(icon: String, label: String, light: Boolean, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    Surface(onClick = onClick, shape = CircleShape, color = ink.copy(if (light) .08f else .11f),
        modifier = Modifier.size(36.dp).semantics { contentDescription = label }) {
        Box(contentAlignment = Alignment.Center) { Glyph(icon, ink, Modifier.size(18.dp)) }
    }
}

@Composable
private fun IslandTransition(controller: TaskIslandController) {
    rememberPanelProgress(controller.expanded, true, controller::closePanel, controller.reveal)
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
    IslandTransition(controller)
    val progress = controller.reveal.asState()
    val mounted = controller.panelVisible
    var destination by remember { mutableStateOf<String?>(null) }
    var large by remember { mutableStateOf(false) }
    LaunchedEffect(mounted) {
        if (!mounted) {
            // 等退场完成再折叠任务卡、复位面板和切换页面。
            controller.expandedTaskId = ""
            controller.expandedIssueId = ""
            controller.aiMorphTarget = null
            large = false
            destination?.let { destination = null; open(it) }
        }
    }
    val navigate: (String) -> Unit = { route ->
        if (controller.expanded) {
            destination = route
            controller.closePanel()
        }
    }
    val countdown = mounted && controller.hasWaitingCountdown()
    val nowSec by produceState(System.currentTimeMillis() / 1000.0, countdown) {
        if (!countdown) return@produceState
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
            .then(if (mounted) Modifier else Modifier.clearAndSetSemantics {})
            .layout { measurable, constraints ->
                val panel = measurable.measure(constraints)
                layout(panel.width, panel.height) {
                    if (mounted) panel.place(0, 0)
                }
            }
            .graphicsLayer()
            .drawBehind { drawRect(Color.Black.copy((if (light) .14f else .34f) * progress.value.coerceIn(0f, 1f))) }
            .clickable(remember { MutableInteractionSource() }, null) { controller.closePanel() }
    ) {
        Box {
            val safe = WindowInsets.safeDrawing.asPaddingValues()
            val top = safe.calculateTopPadding() + MovieLayout.circleTop
            val bottom = safe.calculateBottomPadding() + MovieLayout.circleTop
            val inset = maxOf(top, bottom)
            // 最大与正常展开是同一块面板：宽、高、顶边都由一个进度算出，缩小和放大走同一条路。
            // 内容始终挂着，滚动位置、展开的卡片和输入中的文字都不变；中途再点从当前大小折返。
            val growth = animateFloatAsState(if (large) 1f else 0f,
                if (mounted) spring(1f, 340f) else snap(), label = "island-size")
            BoxWithConstraints(Modifier.padding(start = edge, end = edge)) {
                val fullWidth = maxWidth
                val fullHeight = maxHeight - inset * 2
                val normalWidth = minOf(388.dp, fullWidth)
                val room = maxHeight - top - bottom
                val normalHeight = minOf((room * .82f).coerceIn(240.dp, 680.dp), room)
                // 宽度过半才换列数，卡片由 animateItem 平移到新位置
                val halfway by remember { derivedStateOf { growth.value > .5f } }
                val columns = if (halfway && fullWidth >= 620.dp && LocalDensity.current.fontScale <= 1.4f) 2 else 1
                FrostedSurface(
                    light = light,
                    backdrop = backdrop,
                    shape = RoundedCornerShape(26.dp),
                    elevation = 16.dp,
                    surfaceAlpha = if (backdrop == null) .96f else if (light) .72f else .78f,
                    modifier = Modifier
                        .layout { measurable, _ ->
                            val e = growth.value.coerceIn(0f, 1f)
                            val y = (top + (inset - top) * e).roundToPx()
                            val panel = measurable.measure(Constraints.fixed(
                                (normalWidth + (fullWidth - normalWidth) * e).roundToPx().coerceAtLeast(0),
                                (normalHeight + (fullHeight - normalHeight) * e).roundToPx().coerceAtLeast(0)))
                            layout(panel.width, y + panel.height) { panel.place(0, y) }
                        }
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(0f, 0f)
                            val p = progress.value.coerceIn(0f, 1f)
                            shape = IslandOutline(p, pillSize, pillInset.toPx())
                            clip = p < 1f
                            translationY = (top - inset).toPx() * growth.value.coerceIn(0f, 1f) * (1f - p)
                            scaleX = progress.value.coerceAtLeast(1f)
                            scaleY = scaleX
                            alpha = (p / .31f).coerceIn(0f, 1f)
                        }
                        .clickable(remember { MutableInteractionSource() }, null) { }
                ) {
                    Column(Modifier.graphicsLayer {
                        alpha = ((progress.value - .30f) / .63f).coerceIn(0f, 1f)
                        translationY = (1f - alpha) * 6.dp.toPx()
                    }.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val aiOverview = controller.aiOverview
                        val aiIssues = remember(aiOverview) { aiOverview?.rows("issues").orEmpty() }
                        val aiScan = aiOverview?.optJSONObject("scan")
                        val aiScanning = aiScan?.text("status").orEmpty() in listOf("running", "recognizing")
                        var chatText by remember { mutableStateOf("") }

                        // 顶部标题与一键更新网盘（留白分隔，不画多余线条）
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PanelButton("chevron-up", "收起灵动岛", light, controller::closePanel)
                            Row(
                                Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    "AI 导入",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ink,
                                    maxLines = 1
                                )
                                val sub = when {
                                    aiScanning -> "扫描中"
                                    aiIssues.isNotEmpty() -> "${aiIssues.size} 项待定"
                                    visible.isNotEmpty() -> "${visible.size} 项进行中"
                                    else -> ""
                                }
                                if (sub.isNotEmpty()) {
                                    Text(
                                        sub,
                                        style = MaterialTheme.typography.labelMedium.tabular,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Button(
                                onClick = { controller.sendAiChat("网盘新存了内容，帮我更新一下", directAction = true) },
                                enabled = !controller.aiBusy && !aiScanning,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text(if (aiScanning) "扫描中" else "更新网盘", style = MaterialTheme.typography.labelMedium)
                            }
                            PanelButton(if (large) "minimize" else "maximize",
                                if (large) "缩小任务面板" else "展开任务面板", light) { large = !large }
                        }

                        if (controller.aiReply.isNotBlank()) {
                            Text(
                                controller.aiReply,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (controller.aiReplyError) toneColor("danger", light, ink) else ink.copy(.9f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(ink.copy(if (light) .06f else .09f))
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }

                        if (controller.stale) {
                            Text(
                                "连接中断，正在重试",
                                style = MaterialTheme.typography.bodySmall,
                                color = toneColor("warning", light, ink),
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }

                        LazyVerticalGrid(
                            columns = GridCells.Fixed(columns),
                            modifier = Modifier.weight(1f, fill = true),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (controller.services.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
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

                            val activeVisible = visible.filter {
                                isTaskActive(it) ||
                                    controller.leavingIds.containsKey(it.text("id")) ||
                                    it.text("kind") !in setOf("import", "scan")
                            }
                            if (activeVisible.isNotEmpty()) {
                                items(activeVisible, key = { "task:${it.text("id")}" }) { task ->
                                    Box(Modifier.animateItem()) {
                                        TaskIslandCard(
                                            task = task,
                                            controller = controller,
                                            light = light,
                                            nowSec = nowSec,
                                            open = navigate
                                        )
                                    }
                                }
                                val queuedCount = activeVisible.count {
                                    it.text("kind") == "import" &&
                                        it.text("state") == "queued" &&
                                        isTaskActive(it) &&
                                        (it.optJSONArray("cancel_ids")?.length() ?: 0) > 0 &&
                                        !controller.leavingIds.containsKey(it.text("id"))
                                }
                                if (queuedCount > 1) item(span = { GridItemSpan(maxLineSpan) }) {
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

                            if (aiIssues.isNotEmpty()) {
                                items(aiIssues, key = { "ai:${it.text("id")}" }) { issue ->
                                    Box(Modifier.animateItem()) {
                                        AiIssueRow(issue = issue, controller = controller, light = light)
                                    }
                                }
                            } else if (controller.aiLoading && aiOverview == null) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    Text(
                                        "正在读取网盘待处理项…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(8.dp)
                                    )
                                }
                            } else {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    Text(
                                        if (aiScanning) "正在扫描网盘，识别明确的作品会自动入库；遇到异常会列在这里。"
                                        else "当前没有需要你拍板的异常，网盘新存了内容点右上角「更新网盘」即可。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp)
                                    )
                                }
                            }
                        }

                        // 底部无边框轻对话条（与外层 26dp 卡片及 14dp 内边距严格同心：26 - 14 = 12dp，内嵌发送键 12 - 4 = 8dp）
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ink.copy(if (light) .07f else .10f))
                                .padding(start = 12.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                if (chatText.isEmpty()) {
                                    Text(
                                        "让 AI 更新网盘、检查漏集…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = chatText,
                                    onValueChange = { chatText = it },
                                    singleLine = true,
                                    enabled = !controller.aiBusy,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(color = ink),
                                    cursorBrush = SolidColor(ink),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                    keyboardActions = KeyboardActions(onSend = {
                                        controller.sendAiChat(chatText) { chatText = "" }
                                    }),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            Surface(
                                onClick = { controller.sendAiChat(chatText) { chatText = "" } },
                                enabled = !controller.aiBusy && chatText.isNotBlank(),
                                shape = RoundedCornerShape(8.dp),
                                color = if (chatText.isNotBlank() && !controller.aiBusy) ink else ink.copy(.14f),
                                modifier = Modifier.size(34.dp).semantics { contentDescription = "发送给 AI 导入助手" }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Glyph(
                                        "next",
                                        if (chatText.isNotBlank() && !controller.aiBusy) MaterialTheme.colorScheme.background else ink.copy(.45f),
                                        Modifier.size(16.dp)
                                    )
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
private fun MorphHintField(
    issue: JSONObject,
    controller: TaskIslandController,
    light: Boolean,
    busy: Boolean
) {
    val id = issue.text("id")
    val ink = MaterialTheme.colorScheme.onSurface
    val hintText = controller.aiHintDrafts[id].orEmpty()
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        try { focusRequester.requestFocus() } catch (_: Exception) {}
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(ink.copy(if (light) .08f else .12f))
            .border(1.2.dp, ink.copy(if (light) .35f else .45f), RoundedCornerShape(12.dp))
            .padding(start = 12.dp, end = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (hintText.isEmpty()) {
                Text(
                    if (busy) "正在匹配海报…" else "输入真实片名，回车匹配…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = hintText,
                onValueChange = { controller.aiHintDrafts[id] = it },
                singleLine = true,
                enabled = !busy,
                textStyle = MaterialTheme.typography.bodySmall.copy(color = ink),
                cursorBrush = SolidColor(ink),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    if (hintText.isNotBlank()) controller.adviseAiIssue(issue, hintText.trim())
                }),
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
            )
        }
        Surface(
            onClick = { if (hintText.isNotBlank()) controller.adviseAiIssue(issue, hintText.trim()) },
            enabled = !busy && hintText.isNotBlank(),
            shape = RoundedCornerShape(9.dp),
            color = if (hintText.isNotBlank() && !busy) ink else ink.copy(.14f),
            modifier = Modifier.size(32.dp).semantics { contentDescription = "匹配片名" }
        ) {
            Box(contentAlignment = Alignment.Center) {
                Glyph(
                    if (busy) "hourglass" else "next",
                    if (hintText.isNotBlank() && !busy) MaterialTheme.colorScheme.background else ink.copy(.45f),
                    Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
private fun AiIssueRow(
    issue: JSONObject,
    controller: TaskIslandController,
    light: Boolean
) {
    val id = issue.text("id")
    val ink = MaterialTheme.colorScheme.onSurface
    val expanded = controller.expandedIssueId == id
    val busy = controller.aiCardBusy[id] == true
    val filesOpen = controller.aiExpandedFiles[id] == true
    val samples = issue.strings("sample_files")
    val options = issue.rows("options").take(3)
    val category = issue.text("category")
    val morphOptId = if (controller.aiMorphTarget?.first == id) controller.aiMorphTarget?.second else null
    val titleText = issue.text("display_title").ifBlank { issue.text("title_name").ifBlank { issue.text("name") } }
    val statusText = issue.text("short_status").ifBlank { issue.text("diagnosis") }
    val isFolderLike = category in setOf("non_media", "unrecognized") && issue.text("tmdb_id").isBlank()

    Column(
        Modifier
            .fillMaxWidth()
            .alpha(if (busy) .6f else 1f)
            .clip(RoundedCornerShape(16.dp))
            .background(if (expanded) ink.copy(if (light) .055f else .075f) else Color.Transparent)
    ) {
        // 默认收起：只展示竖版海报 + 片名 + 一句直白状态（无边框嵌套）
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { controller.toggleIssue(issue) }
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AssociationPoster(
                title = issue,
                folder = isFolderLike,
                mediaType = issue.text("media_type"),
                width = 38.dp,
                height = 57.dp
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    titleText,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Glyph(
                if (expanded) "chevron-up" else "chevron-down",
                MaterialTheme.colorScheme.onSurfaceVariant.copy(.7f),
                Modifier.size(16.dp)
            )
        }

        // 点开后原地展示具体原因与 3 个无边框单句按钮（点击输入片名时原地左滑变形为输入框）
        if (controller.panelVisible) AnimatedVisibility(visible = expanded) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp, top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    issue.text("diagnosis"),
                    style = MaterialTheme.typography.bodySmall,
                    color = ink.copy(.92f)
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    options.forEach { opt ->
                        val optId = opt.text("id")
                        val recommended = opt.optBoolean("recommended")
                        val isMorphing = morphOptId == optId
                        AnimatedContent(
                            targetState = isMorphing,
                            transitionSpec = {
                                (slideInHorizontally(tween(190)) { it / 4 } + fadeIn(tween(180)))
                                    .togetherWith(slideOutHorizontally(tween(130)) { -it / 4 } + fadeOut(tween(120)))
                            },
                            label = "opt-morph-$optId"
                        ) { morphing ->
                            if (morphing) {
                                MorphHintField(issue = issue, controller = controller, light = light, busy = busy)
                            } else {
                                Surface(
                                    onClick = { controller.applyAiOption(issue, opt) },
                                    enabled = !busy,
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (recommended) ink else ink.copy(if (light) .08f else .11f),
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                                ) {
                                    Box(
                                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        Text(
                                            opt.text("label"),
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = if (recommended) FontWeight.SemiBold else FontWeight.Medium,
                                            color = if (recommended) MaterialTheme.colorScheme.background else ink
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (morphOptId == "__inline__" && issue.text("source_kind") != "job") {
                    MorphHintField(issue = issue, controller = controller, light = light, busy = busy)
                }

                val hasHintBtn = options.any { it.optJSONObject("action")?.text("kind") == "focus_hint" }
                if (samples.isNotEmpty() || (issue.text("source_kind") != "job" && morphOptId == null && !hasHintBtn)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (samples.isNotEmpty()) {
                            Text(
                                if (filesOpen) "收起文件" else "查看 ${issue.optInt("file_count").coerceAtLeast(samples.size)} 个文件",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clickable { controller.aiExpandedFiles[id] = !filesOpen }.padding(vertical = 2.dp)
                            )
                        }
                        if (issue.text("source_kind") != "job" && morphOptId == null && !hasHintBtn) {
                            Text(
                                "不对？输入片名",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clickable { controller.aiMorphTarget = id to "__inline__" }.padding(vertical = 2.dp)
                            )
                        }
                    }
                }

                if (filesOpen && samples.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        samples.forEach { fname ->
                            Text(
                                fname,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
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
    val href = if ((finishing || isWritten(task)) && task.text("state") != "cancelled") titleUrl(task) else ""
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
                        if (controller.expanded) SmoothIndeterminateBar(ink, ink.copy(.14f)) else Spacer(Modifier.height(4.dp))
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

        // 整个面板已不可见时，不再单独播放文件网格的折叠动画。
        if (controller.panelVisible) AnimatedVisibility(visible = isExpanded) {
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
                if (task.text("kind") == "import" && (isTaskActive(task) || isProblem)) {
                    task.rows("stages").forEach { stage ->
                        val label = EXTRA_STEPS[stage.text("key")] ?: return@forEach
                        val done = stage.optInt("done")
                        val failed = stage.optInt("failed")
                        val count = countLabel(done, stage.optInt("total")).ifBlank { "已处理 $done 项" }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(label, style = MaterialTheme.typography.bodySmall)
                            Text(if (failed > 0) "$count · $failed 项失败" else count,
                                style = MaterialTheme.typography.bodySmall.tabular,
                                color = if (failed > 0) toneColor("warning", light, ink) else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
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
    val sweep = (ratio ?: 0f).coerceIn(0f, 1f) * 360f
    Canvas(if (indeterminate) Modifier.size(size).loadingPlaceholder() else Modifier.size(size)) {
        val stroke = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
        drawArc(if (indeterminate) color.copy(alpha = .42f) else trackColor, 0f, 360f, useCenter = false, style = stroke)
        if (sweep > 0f) {
            drawArc(color, -90f, sweep, useCenter = false, style = stroke)
        }
    }
}
