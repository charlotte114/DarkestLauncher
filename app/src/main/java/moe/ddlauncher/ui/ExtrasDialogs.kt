package moe.ddlauncher.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.DdLog
import moe.ddlauncher.LogSource
import moe.ddlauncher.ModsBackup
import moe.ddlauncher.SaveRepo
import moe.ddlauncher.SlotSaveRepo
import moe.ddlauncher.SnapshotPool

/** [slot] 为从 0 开始的槽位编号，null 表示整库。 */
@Composable
fun SaveDialog(
    snapshots: List<SaveRepo.Snapshot>,
    busy: Boolean,
    onBackup: () -> Unit,
    onImportSave: () -> Unit,
    onRestore: (String) -> Unit,
    onDelete: (String) -> Unit,
    onExport: (String) -> Unit,
    onExportDefault: (String) -> Unit,
    exportNote: String?,
    onDismiss: () -> Unit,
    slot: Int? = null,
    hasSave: Boolean = true,
) {
    val emptySlot = slot != null && !hasSave
    val scope = if (slot == null) "整库" else "存档 ${slot + 1}"
    val directory = if (slot == null) SaveRepo.snapDir() else SlotSaveRepo.snapDir(slot)
    var pending by remember(slot, snapshots, hasSave) { mutableStateOf<SaveAction?>(null) }
    val byPool = remember(snapshots) {
        snapshots.groupBy { it.pool }.mapValues { (_, list) ->
            list.sortedWith(compareByDescending<SaveRepo.Snapshot> { it.createdAt }.thenByDescending { it.id })
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$scope · 备份与还原", style = MaterialTheme.typography.titleLarge) },
        text = {
            val listState = rememberLazyListState()
            LaunchedEffect(exportNote) {
                if (!exportNote.isNullOrBlank()) listState.scrollToItem(0)
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onBackup,
                            enabled = !busy && !emptySlot,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) {
                            if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            else Text("立即备份")
                        }
                        OutlinedButton(
                            onClick = {
                                if (slot != null) onImportSave() else pending = SaveAction.Import
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) { Text("导入 ZIP") }
                    }
                }
                if (emptySlot) {
                    item {
                        Text(
                            "槽位为空，可导入 ZIP 或还原备份。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (!exportNote.isNullOrBlank()) {
                    item {
                        Text(
                            exportNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                item {
                    val manualCount = byPool[SnapshotPool.MANUAL].orEmpty().size
                    val weekCount = byPool[SnapshotPool.WEEK_AUTO].orEmpty().size
                    val safetyCount = byPool[SnapshotPool.SAFETY].orEmpty().size
                    val externalCount = byPool[SnapshotPool.EXTERNAL].orEmpty().size
                    val summary = if (snapshots.isEmpty()) {
                        "暂无备份"
                    } else buildString {
                        append("手动 $manualCount · 周自动 $weekCount · 安全 $safetyCount")
                        if (externalCount > 0) append(" · 其它 $externalCount")
                    }
                    val ruleLine = if (slot == null) {
                        "手动备份永久保留 · 安全与导入备份留最近 10 份"
                    } else {
                        "周自动留最近 3 次 · 手动永久保留 · 安全留最近 10 份"
                    }
                    Text(summary, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                    Text(ruleLine, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(
                        directory.absolutePath.removePrefix("/storage/emulated/0/"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                for ((pool, header) in poolOrder) {
                    val itemsInPool = byPool[pool].orEmpty()
                    if (itemsInPool.isEmpty()) continue
                    item(key = "pool_header_${pool.name}") {
                        Text(
                            header,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    items(itemsInPool, key = { it.id }) { snapshot ->
                        SaveSnapshotRow(
                            snapshot = snapshot,
                            busy = busy,
                            onRestore = { pending = SaveAction.Restore(snapshot) },
                            onExportDefault = { onExportDefault(snapshot.id) },
                            onExport = { onExport(snapshot.id) },
                            onDelete = { pending = SaveAction.Delete(snapshot) },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )

    val action = pending ?: return
    val target = if (slot == null) "全部存档和全局设置" else "「$scope」"
    val overwrite = "将覆盖$target，原有数据会先自动备份。请先退出游戏。"
    val deleting = action is SaveAction.Delete
    AlertDialog(
        onDismissRequest = { pending = null },
        title = {
            val title = when (action) {
                SaveAction.Import -> "导入 ZIP 到$scope？"
                is SaveAction.Restore -> "还原到$scope？"
                is SaveAction.Delete -> "删除这份备份？"
            }
            Text(title)
        },
        text = {
            val message = when (action) {
                SaveAction.Import -> "选择 ZIP 后，$overwrite"
                is SaveAction.Restore -> {
                    val source = "${action.snapshot.timeText}（${action.snapshot.reasonText}）"
                    if (emptySlot) "将把 $source 还原到空槽位。请先退出游戏。"
                    else "还原 $source 时，$overwrite"
                }
                is SaveAction.Delete -> {
                    val desc = if (action.snapshot.pool == SnapshotPool.EXTERNAL) action.snapshot.file.name
                        else "${action.snapshot.timeText}（${action.snapshot.reasonText}）"
                    "将删除 $desc，无法撤销。"
                }
            }
            Text(message)
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    pending = null
                    when (action) {
                        SaveAction.Import -> onImportSave()
                        is SaveAction.Restore -> onRestore(action.snapshot.id)
                        is SaveAction.Delete -> onDelete(action.snapshot.id)
                    }
                },
            ) {
                if (deleting) Text("删除", color = dangerColor())
                else Text(if (action == SaveAction.Import) "选择 ZIP" else "还原")
            }
        },
        dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } },
    )
}

private val poolOrder = listOf(
    SnapshotPool.WEEK_AUTO to "周自动备份（保留最近 3 次）",
    SnapshotPool.MANUAL to "手动备份（永久保留）",
    SnapshotPool.SAFETY to "安全与导入备份（保留最近 10 份）",
    SnapshotPool.EXTERNAL to "其它 ZIP（外部放入，不自动清理）",
)

private sealed interface SaveAction {
    object Import : SaveAction
    class Restore(val snapshot: SaveRepo.Snapshot) : SaveAction
    class Delete(val snapshot: SaveRepo.Snapshot) : SaveAction
}

@Composable
private fun SaveSnapshotRow(
    snapshot: SaveRepo.Snapshot,
    busy: Boolean,
    onRestore: () -> Unit,
    onExportDefault: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember(snapshot.id, busy) { mutableStateOf(false) }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(snapshot.timeText, style = MaterialTheme.typography.titleSmall)
                val secondary = if (snapshot.pool == SnapshotPool.EXTERNAL) {
                    "${snapshot.file.name} · ${SaveRepo.sizeText(snapshot.sizeBytes)}"
                } else {
                    "${snapshot.reasonText} · ${SaveRepo.sizeText(snapshot.sizeBytes)}"
                }
                Text(
                    secondary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = onRestore,
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) { Text("还原") }
            Box {
                IconButton(onClick = { menuOpen = true }, enabled = !busy) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "${snapshot.timeText} 备份的更多操作")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("导出到默认目录") },
                        onClick = {
                            menuOpen = false
                            onExportDefault()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("导出到指定目录…") },
                        onClick = {
                            menuOpen = false
                            onExport()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("删除备份", color = dangerColor()) },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

/** Mods 备份面板：mods 在 media 目录，卸载会被连删（丢过一次 14 个 mod），备份到 Documents/DarkestMods */
@Composable
fun ModsBackupDialog(
    snapshots: List<ModsBackup.Snapshot>,
    busy: Boolean,
    onBackup: () -> Unit,
    onRestore: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var pendingRestore by remember { mutableStateOf<ModsBackup.Snapshot?>(null) }
    var pendingDelete by remember { mutableStateOf<ModsBackup.Snapshot?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mods 备份", fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                Text(
                    "备份目录：${ModsBackup.snapDir().absolutePath.replace("/storage/emulated/0", "内部存储")}（最多 5 份）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Button(onClick = onBackup, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.height(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("立即备份全部 mods")
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (snapshots.isEmpty()) {
                    Text(
                        "还没有备份过",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        items(snapshots, key = { it.id }) { s ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(s.timeText, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            SaveRepo.sizeText(s.sizeBytes),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    TextButton(
                                        onClick = { pendingRestore = s },
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 4.dp),
                                    ) { Text("还原", style = MaterialTheme.typography.labelSmall) }
                                    TextButton(
                                        onClick = { pendingDelete = s },
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 4.dp),
                                    ) {
                                        Text("删除", style = MaterialTheme.typography.labelSmall,
                                            color = dangerColor())
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )

    pendingRestore?.let { snap ->
        AlertDialog(
            onDismissRequest = { pendingRestore = null },
            title = { Text("还原 mods？") },
            text = {
                Text(
                    "会用 ${snap.timeText} 的备份替换当前 mods 目录。请先关掉游戏。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRestore = null
                    onRestore(snap.id)
                }) { Text("还原") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestore = null }) { Text("取消") }
            },
        )
    }

    pendingDelete?.let { snap ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除备份？") },
            text = {
                Text("删掉 ${snap.timeText} 的备份？")
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    onDelete(snap.id)
                }) { Text("删除", color = dangerColor()) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }
}

/** 单页低于剪贴板 Binder 事务上限，复制当前页，分享始终使用完整的同一份快照。 */
private class LogPreview(val text: String) {
    val pages = buildList {
        var start = 0
        while (start < text.length) {
            var end = minOf(text.length, start + 90_000)
            if (end < text.length) {
                val newline = text.lastIndexOf('\n', end - 1)
                if (newline > start) end = newline + 1
                if (text[end].isLowSurrogate()) end--
            }
            add(text.substring(start, end))
            start = end
        }
    }
}

@Composable
fun LogDialog(
    state: AppViewModel.Ui,
    initialTab: LogSource,
    onDisableSuspects: () -> Unit,
    onRestoreSuspects: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember(initialTab) { mutableStateOf(initialTab) }
    var revision by remember { mutableStateOf(0) }
    var preview by remember(tab, revision) { mutableStateOf<LogPreview?>(null) }
    var error by remember(tab, revision) { mutableStateOf<String?>(null) }
    var page by remember(tab, revision) { mutableStateOf(0) }
    var feedback by remember(tab) { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    fun failure(e: Throwable): String {
        if (e is CancellationException) throw e
        return DdLog.sanitize(e.cause?.message ?: e.message ?: e.javaClass.simpleName)
    }

    // 切换或关闭就取消上次读取，避免迟到的 logcat 结果被当作另一个标签的内容分享。
    LaunchedEffect(tab, revision) {
        val source = tab
        try {
            val loaded = withContext(Dispatchers.IO) { LogPreview(source.read(ctx)) }
            page = if (source == LogSource.Crash) 0 else loaded.pages.lastIndex.coerceAtLeast(0)
            preview = loaded
        } catch (e: Exception) {
            error = "读取失败 · ${failure(e)}"
        }
    }
    val loaded = preview
    val content = loaded?.pages?.getOrNull(page)
    val busy = working || (loaded == null && error == null)
    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text("运行日志", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LogSource.entries.forEach { source ->
                        LogTabButton(source.title, tab == source, !working, Modifier.weight(1f)) {
                            tab = source
                            feedback = ""
                            revision++
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(min = 180.dp, max = 440.dp),
                ) {
                    Box(Modifier.padding(8.dp).fillMaxWidth()) {
                        if (content == null) {
                            Text(error ?: if (loaded == null) "读取中…" else tab.empty,
                                style = MaterialTheme.typography.bodySmall)
                        } else {
                            key(tab, revision, page) { LogText(content, tab != LogSource.Crash) }
                        }
                    }
                }
                if (loaded != null && loaded.pages.size > 1) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = !busy && page > 0, onClick = { page--; feedback = "" }) { Text("上一页") }
                        Text("${page + 1} / ${loaded.pages.size}", style = MaterialTheme.typography.labelSmall)
                        TextButton(enabled = !busy && page < loaded.pages.lastIndex, onClick = { page++; feedback = "" }) {
                            Text("下一页")
                        }
                    }
                }
                if (tab == LogSource.Crash) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(enabled = !busy && content != null, onClick = onDisableSuspects) { Text("禁用新增") }
                        TextButton(enabled = !busy, onClick = onRestoreSuspects) { Text("恢复") }
                    }
                }
                if (feedback.isNotBlank()) Text(feedback, style = MaterialTheme.typography.bodySmall)
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { confirmClear = true }) {
                Text(if (tab == LogSource.Game) "清屏" else "清空")
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && content != null, onClick = {
                try {
                    val clipboard = checkNotNull(ctx.getSystemService(ClipboardManager::class.java))
                    clipboard.setPrimaryClip(ClipData.newPlainText(tab.title, content))
                    feedback = "已复制当前页"
                } catch (e: Exception) {
                    feedback = "复制失败 · ${failure(e)}"
                }
            }) { Text(if (loaded != null && loaded.pages.size > 1) "复制本页" else "复制") }
            TextButton(enabled = !busy && content != null, onClick = {
                if (loaded != null) scope.launch {
                    working = true
                    feedback = "正在准备导出…"
                    try {
                        val intent = withContext(Dispatchers.IO) { tab.shareIntent(ctx, state, loaded.text) }
                        ctx.startActivity(intent)
                        feedback = ""
                    } catch (e: Exception) {
                        feedback = "导出失败 · ${failure(e)}"
                    } finally {
                        working = false
                    }
                }
            }) { Text("导出") }
            TextButton(enabled = !working, onClick = onDismiss) { Text("关闭") }
        },
    )
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("清理${tab.title}？") },
        text = { Text(tab.clearHint) },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                scope.launch {
                    working = true
                    feedback = "清理中…"
                    try {
                        withContext(Dispatchers.IO) { tab.clear(ctx) }
                        feedback = if (tab == LogSource.Game) "已隐藏此前的游戏输出" else "已清空${tab.title}"
                    } catch (e: Exception) {
                        feedback = "清理失败 · ${failure(e)}"
                    } finally {
                        revision++
                        working = false
                    }
                }
            }) { Text("确认") }
        },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
    )
}

/** 日志面板顶部那个等宽小按钮，选中态用实心背景标出来 */
@Composable
private fun LogTabButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val container = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    Surface(
        color = container,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.clickable(enabled = enabled, onClick = onClick),
    ) {
        Box(
            Modifier.padding(vertical = 8.dp, horizontal = 4.dp).fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                color = if (enabled) {
                    if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                },
            )
        }
    }
}

/** 按可见行排版，长堆栈可横向滑动。极长的单行分段显示，保留原始复制和导出内容。 */
@Composable
private fun LogText(text: String, latest: Boolean) {
    val lines = remember(text) { text.lineSequence().flatMap { it.chunked(1024).ifEmpty { listOf("") } }.toList() }
    val scroll = rememberLazyListState(initialFirstVisibleItemIndex = if (latest) lines.lastIndex else 0)
    val style = MaterialTheme.typography.labelSmall.copy(
        fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 14.sp,
    )
    LazyColumn(state = scroll, modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        items(lines) { line -> Text(line, softWrap = false, style = style) }
    }
}
