package moe.ddlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.SaveRepo
import moe.ddlauncher.SaveRetention
import moe.ddlauncher.SaveSlots
import moe.ddlauncher.SlotSaveRepo
import moe.ddlauncher.SnapshotPool

/** 周备份开关对所有存档生效。下方的操作和历史仅对应所选槽位，null 表示整库。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SaveBackupSheet(
    state: AppViewModel.Ui,
    slotIndex: Int?,
    onSelectSlot: (Int?) -> Unit,
    onSetWeekAutoBackup: (Boolean) -> Unit,
    onBackup: () -> Unit,
    onImportSave: () -> Unit,
    onRestore: (String) -> Unit,
    onDelete: (String) -> Unit,
    onExport: (String) -> Unit,
    onExportDefault: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val busy = state.saveBusy
    val slot = state.saveSlots.firstOrNull { it.index == slotIndex }
    val emptySlot = slotIndex != null && slot?.hasSave != true
    val snapshots = when (slotIndex) {
        null -> state.snapshots
        state.slotSnapsSlot -> state.slotSnaps
        else -> emptyList()
    }
    val note = if (slotIndex == null) state.saveNote else state.slotSaveNote.takeIf { state.slotSnapsSlot == slotIndex }
    val groups = remember(snapshots) { snapshots.groupBy { it.pool } }
    var showInfo by remember { mutableStateOf(false) }
    var pending by remember(slotIndex, snapshots, emptySlot) { mutableStateOf<SaveAction?>(null) }
    var collapsed by remember(slotIndex) { mutableStateOf(emptySet<SnapshotPool>()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxHeight(0.86f)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("备份管理", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = { showInfo = true }) { Icon(Icons.Filled.Info, "备份规则与目录") }
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Clear, "关闭备份管理") }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            key(slotIndex) {
                val listState = rememberLazyListState()
                LaunchedEffect(note) {
                    if (!note.isNullOrBlank()) listState.scrollToItem(0)
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item {
                        SettingsGroup {
                            SwitchRow(
                                title = "按游戏周自动备份",
                                subtitle = "每个存档保留最近 ${SaveRetention.WEEK_AUTO_KEEP} 份",
                                checked = state.weekAutoBackupEnabled,
                                onCheckedChange = onSetWeekAutoBackup,
                                enabled = !busy,
                            )
                        }
                    }
                    stickyHeader {
                        BackupScopes(state.saveSlots, slotIndex, !busy, onSelectSlot)
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            val padding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                            if (!emptySlot) {
                                Button(onClick = onBackup, enabled = !busy, modifier = Modifier.weight(1f), contentPadding = padding) {
                                    Text("立即备份")
                                }
                            }
                            OutlinedButton(
                                onClick = { if (slotIndex == null) pending = SaveAction.Import else onImportSave() },
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                                contentPadding = padding,
                            ) { Text("导入 ZIP") }
                        }
                    }
                    if (!note.isNullOrBlank()) {
                        item { Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                    }
                    if (snapshots.isEmpty() && !busy) {
                        item {
                            Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                                Text("暂无备份", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    for ((pool, title) in poolTitles) {
                        val entries = groups[pool] ?: continue
                        val folded = pool in collapsed
                        item(key = pool.name) {
                            BackupGroupHeader(title, entries.size, folded) {
                                collapsed = if (folded) collapsed - pool else collapsed + pool
                            }
                        }
                        if (!folded) items(entries, key = { it.id }) { snapshot ->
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
            }
        }
    }

    if (showInfo) {
        val dir = if (slotIndex == null) SaveRepo.snapDir() else SlotSaveRepo.snapDir(slotIndex)
        AlertDialog(
            onDismissRequest = { showInfo = false },
            title = { Text("备份规则与目录") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("手动备份和外部 ZIP 永久保留。")
                    Text("还原、导入或清空前自动备份，与导入副本合计保留最近 ${SaveRetention.SAFETY_KEEP} 份。")
                    Text(dir.absolutePath.removePrefix("/storage/emulated/0/"), color = MaterialTheme.colorScheme.primary)
                }
            },
            confirmButton = { TextButton(onClick = { showInfo = false }) { Text("关闭") } },
        )
    }

    val action = pending ?: return
    SaveConfirmation(
        action = action,
        slotIndex = slotIndex,
        slot = slot,
        busy = busy,
        onDismiss = { pending = null },
        onConfirm = {
            pending = null
            when (action) {
                SaveAction.Import -> onImportSave()
                is SaveAction.Restore -> onRestore(action.snapshot.id)
                is SaveAction.Delete -> onDelete(action.snapshot.id)
            }
        },
    )
}

@Composable
private fun SaveConfirmation(
    action: SaveAction,
    slotIndex: Int?,
    slot: SaveSlots.Slot?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val target = if (slotIndex == null) "全部存档" else "存档 ${slotIndex + 1}"
    val warning = when {
        slotIndex == null -> "请先退出游戏。将自动备份，再覆盖全部存档和全局设置。"
        slot?.hasSave != true -> "将还原到空槽位，请先退出游戏。"
        else -> "请先退出游戏。将自动备份，再覆盖「${slot.displayName}」。"
    }
    val title = when (action) {
        SaveAction.Import -> "导入全部存档？"
        is SaveAction.Restore -> "还原到$target？"
        is SaveAction.Delete -> "删除备份？"
    }
    val message = when (action) {
        SaveAction.Import -> warning
        is SaveAction.Restore -> "${action.snapshot.description}\n$warning"
        is SaveAction.Delete -> "${action.snapshot.description}\n删除后无法恢复。"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(enabled = !busy, onClick = onConfirm) {
                when (action) {
                    SaveAction.Import -> Text("选择 ZIP")
                    is SaveAction.Restore -> Text("还原")
                    is SaveAction.Delete -> Text("删除", color = dangerColor())
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun BackupScopes(slots: List<SaveSlots.Slot>, selected: Int?, enabled: Boolean, onSelect: (Int?) -> Unit) {
    // 三个正式槽位始终可见，清空后也能找回备份。额外的旧存档可以横向滚动查看。
    val scopes = listOf(null) + slots.filter { it.hasSave || it.index < SlotSaveRepo.MAX_SLOTS }
    val overflow = scopes.size > SlotSaveRepo.MAX_SLOTS + 1
    val active = remember { BringIntoViewRequester() }
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(colors.surface).padding(vertical = 8.dp)
            .then(if (overflow) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
            .height(IntrinsicSize.Min).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (slot in scopes) {
            val label = when {
                slot == null -> "全部存档"
                !slot.hasSave -> "空槽"
                else -> slot.meta.estateName.ifBlank { "未命名" }
            }
            val chosen = selected == slot?.index
            val cell = if (overflow) Modifier.width(88.dp) else Modifier.weight(1f)
            Surface(
                selected = chosen,
                onClick = { onSelect(slot?.index) },
                enabled = enabled,
                modifier = cell.fillMaxHeight().then(if (chosen) Modifier.bringIntoViewRequester(active) else Modifier)
                    .semantics { contentDescription = if (slot == null) label else "${slot.name}，$label" },
                shape = MaterialTheme.shapes.medium,
                color = if (chosen) colors.primary else colors.surfaceContainerLow,
                contentColor = if (chosen) colors.onPrimary else colors.onSurfaceVariant,
            ) {
                Column(
                    Modifier.padding(vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (slot == null) ToolGlyphIcon(ToolGlyph.Archive, LocalContentColor.current, 24.dp)
                    else Text("${slot.index + 1}", style = MaterialTheme.typography.titleMedium)
                    Text(label, style = MaterialTheme.typography.labelMedium, letterSpacing = 0.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    LaunchedEffect(selected, overflow) { if (overflow) active.bringIntoView() }
}

private val poolTitles = listOf(
    SnapshotPool.WEEK_AUTO to "每周自动",
    SnapshotPool.MANUAL to "手动",
    SnapshotPool.SAFETY to "安全与导入",
    SnapshotPool.EXTERNAL to "外部 ZIP",
)

@Composable
private fun BackupGroupHeader(title: String, count: Int, folded: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle)
            .semantics { stateDescription = if (folded) "已收起" else "已展开" }
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$title  $count", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary)
        Icon(if (folded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp, null)
    }
}

private sealed interface SaveAction {
    object Import : SaveAction
    class Restore(val snapshot: SaveRepo.Snapshot) : SaveAction
    class Delete(val snapshot: SaveRepo.Snapshot) : SaveAction
}

// 手动备份可能在一分钟内连续创建，列表和确认框都显示到秒，不改变导出文件名。
private val manualTimeFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss", Locale.CHINA)

private val SaveRepo.Snapshot.displayTime: String
    get() = if (pool == SnapshotPool.MANUAL) {
        manualTimeFormat.format(Instant.ofEpochMilli(createdAt).atZone(ZoneId.systemDefault()))
    } else timeText

private val SaveRepo.Snapshot.description: String
    get() = if (pool == SnapshotPool.EXTERNAL) file.name else "$displayTime · $reasonText"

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
    val label = when (snapshot.pool) {
        SnapshotPool.WEEK_AUTO -> snapshot.week?.let { "第 $it 周" }
        SnapshotPool.MANUAL -> null
        SnapshotPool.SAFETY -> snapshot.reasonText.removeSuffix("自动备份")
        SnapshotPool.EXTERNAL -> snapshot.file.name
    }
    val size = SaveRepo.sizeText(snapshot.sizeBytes)
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    label ?: snapshot.displayTime,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (label == null) size else "${snapshot.timeText} · $size",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onRestore, enabled = !busy) { Text("还原") }
            Box {
                IconButton(onClick = { menuOpen = true }, enabled = !busy) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "${snapshot.description}的更多操作")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("导出到下载目录") }, onClick = { menuOpen = false; onExportDefault() })
                    DropdownMenuItem(text = { Text("导出到…") }, onClick = { menuOpen = false; onExport() })
                    DropdownMenuItem(text = { Text("删除备份", color = dangerColor()) }, onClick = { menuOpen = false; onDelete() })
                }
            }
        }
    }
}
