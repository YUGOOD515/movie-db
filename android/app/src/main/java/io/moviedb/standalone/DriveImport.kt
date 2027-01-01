package io.moviedb.standalone

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// Preview and submit the very same private copy, even if the provider changes the document.
private fun copyBackup(context: Context, uri: Uri): File {
    val directory = File(context.cacheDir, "drive-import").apply { mkdirs() }
    val input = context.contentResolver.openInputStream(uri) ?: throw ServiceError("无法打开备份文件")
    return input.buffered().use { source ->
        source.mark(16)
        val header = ByteArray(16)
        val sqlite = source.read(header) == 16 && header.decodeToString() == "SQLite format 3\u0000"
        source.reset()
        val copy = File.createTempFile("backup-", if (sqlite) ".db" else ".json", directory)
        try {
            copy.outputStream().use { output ->
                val buffer = ByteArray(65536)
                var total = 0L
                while (true) {
                    val n = source.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > (if (sqlite) 256 else 20) * 1024 * 1024) throw ServiceError("备份过大，请只导出存储配置")
                    output.write(buffer, 0, n)
                }
            }
            copy
        } catch (e: Exception) {
            copy.delete()
            throw e
        }
    }
}

@Composable
internal fun DriveImport(actions: Actions, onboarding: Boolean = false, back: () -> Unit) {
    val context = LocalContext.current
    var backup by remember { mutableStateOf<File?>(null) }
    var entries by remember { mutableStateOf<List<JSONObject>?>(null) }
    val selected = remember { mutableStateListOf<String>() }
    var outcome by remember { mutableStateOf<JSONObject?>(null) }
    DisposableEffect(Unit) { onDispose { backup?.delete() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) actions.run {
            backup?.delete()
            entries = null
            selected.clear()
            val file = withContext(Dispatchers.IO) { copyBackup(context, uri) }
            backup = file
            try {
                entries = actions.api.request("/manager/drives/import-alist",
                    json("action" to "preview", "path" to file.path)).rows("items")
            } catch (e: Exception) {
                file.delete()
                throw e
            }
        }
    }
    fun applyImport() {
        actions.post("/manager/drives/import-alist", json("action" to "apply",
            "path" to backup!!.path, "mounts" to JSONArray(selected))) {
            backup?.delete()
            outcome = it
            actions.refresh()
        }
    }
    val content: LazyListScope.() -> Unit = content@{
        if (onboarding) item { Text("从 AList 导入", style = MaterialTheme.typography.titleLarge) }
        val result = outcome
        if (result != null) {
            item { Text(result.text("message")) }
            items(result.rows("results")) { row -> Text(row.text("mount") + " · " + row.text("message")) }
            if (!onboarding) item { Button(back) { Text("完成") } }
            return@content
        }
        item {
            Muted("选择自己的 AList 或 OpenList 数据库（data.db）或 JSON 备份。确认导入后才会检测并保存所选网盘。")
            TextButton({ picker.launch(arrayOf("*/*")) }, enabled = !actions.busy) { Text("选择备份文件") }
        }
        if (entries?.isEmpty() == true) item { Muted("备份中没有挂载") }
        items(entries.orEmpty()) { row ->
            val mount = row.text("mount")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(mount in selected, { if (it) selected.add(mount) else selected.remove(mount) },
                    enabled = !actions.busy && row.text("action") != "skip")
                DriveLogo(row)
                Spacer(Modifier.width(MovieLayout.gap))
                Column(Modifier.weight(1f)) {
                    Text(mount + " · " + row.text("label"), style = listTitleStyle)
                    Muted(listOf(row.text("reason"), row.text("note")).filter(String::isNotBlank).joinToString(" · "))
                }
            }
        }
        if (!onboarding && entries != null) item {
            Button(::applyImport, enabled = !actions.busy && selected.isNotEmpty()) { Text("确认导入 ${selected.size} 个挂载") }
        }
    }
    if (onboarding) {
        Column(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MovieLayout.gap), content = content)
            SetupNavigation(back, !actions.busy, outcome != null || selected.isNotEmpty(),
                if (outcome != null) "完成" else "确认导入") {
                if (outcome != null) back() else applyImport()
            }
        }
    } else Pane("从 AList 导入", { if (!actions.busy) back() }, content = content)
}
