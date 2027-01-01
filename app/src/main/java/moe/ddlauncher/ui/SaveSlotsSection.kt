package moe.ddlauncher.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.GameDlc
import moe.ddlauncher.SaveSlots

internal val SaveSlots.Slot.displayName: String
    get() = meta.estateName.ifBlank { name }

internal val List<SaveSlots.Slot>.firstFree: SaveSlots.Slot?
    get() = firstOrNull { !it.hasSave && it.index in 0..2 }

internal val zipTypes get() = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")

/** 列表和详情共用文件选择器。选择文件期间固定目标，避免返回时随第一个空位变化。 */
class SlotActions(
    val backup: (Int?) -> Unit, // null 表示全部存档
    val import: (Int) -> Unit,
    val clear: (Int) -> Unit,
)

@Composable
fun rememberSlotActions(state: AppViewModel.Ui, vm: AppViewModel): SlotActions {
    var showBackups by rememberSaveable { mutableStateOf(false) }
    var backupSlot by rememberSaveable { mutableStateOf<Int?>(null) }
    var clearing by rememberSaveable { mutableStateOf<Int?>(null) }
    var importing by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var exportSlot by rememberSaveable { mutableStateOf<Int?>(null) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    val fullImportPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importSave(uri)
    }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val index = importing
        if (index != null && uri != null) {
            if (state.saveSlots.any { it.index == index && it.hasSave }) pendingUri = uri
            else vm.importSlotSave(index, uri)
        }
    }
    fun export(slot: Int?, id: String, uri: Uri?) {
        if (slot == null) vm.exportSave(id, uri) else vm.exportSlotSave(slot, id, uri)
    }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val id = exportId
        if (id != null && uri != null) export(exportSlot, id, uri)
        exportId = null
    }
    val actions = SlotActions(
        backup = { backupSlot = it; showBackups = true },
        import = { importing = it; importPicker.launch(zipTypes) },
        clear = { clearing = it },
    )
    if (showBackups && state.hasAccess) {
        val index = backupSlot
        LaunchedEffect(index) { vm.openSaveBackups(index) }
        SaveBackupSheet(
            state = state,
            slotIndex = index,
            onSelectSlot = { backupSlot = it },
            onSetWeekAutoBackup = vm::setWeekAutoBackupEnabled,
            onBackup = { if (index == null) vm.backupSaves() else vm.backupSlot(index) },
            onImportSave = {
                if (index == null) {
                    fullImportPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                } else actions.import(index)
            },
            onRestore = { if (index == null) vm.restoreSave(it) else vm.restoreSlotSave(index, it) },
            onDelete = { if (index == null) vm.deleteSave(it) else vm.deleteSlotSave(index, it) },
            onExportDefault = { export(index, it, null) },
            onExport = { exportSlot = index; exportId = it; exportPicker.launch(null) },
            onDismiss = { showBackups = false },
        )
    }
    val target = clearing ?: importing?.takeIf { pendingUri != null }
    if (target != null) {
        val deleting = clearing != null
        val action = if (deleting) "清空" else "覆盖"
        val cancel = { clearing = null; pendingUri = null }
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text("${action}存档 ${target + 1}？") },
            text = { Text("操作前会自动备份。") },
            confirmButton = {
                TextButton(enabled = !state.saveBusy, onClick = {
                    if (deleting) vm.deleteGameSlot(target) else pendingUri?.let { vm.importSlotSave(target, it) }
                    cancel()
                }) { Text(action, color = dangerColor()) }
            },
            dismissButton = { TextButton(onClick = cancel) { Text("取消") } },
        )
    }
    return actions
}

@Composable
internal fun SlotMenu(slot: SaveSlots.Slot, actions: SlotActions, enabled: Boolean) {
    var expanded by rememberSaveable(slot.index) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled) {
            Icon(Icons.Filled.MoreVert, contentDescription = "${slot.name}的更多操作")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("备份管理") },
                onClick = { expanded = false; actions.backup(slot.index) },
            )
            DropdownMenuItem(
                text = { Text("导入存档") },
                onClick = { expanded = false; actions.import(slot.index) },
            )
            if (slot.hasSave) {
                DropdownMenuItem(
                    text = { Text("清空存档", color = dangerColor()) },
                    onClick = { expanded = false; actions.clear(slot.index) },
                )
            }
        }
    }
}

@Composable
fun SaveSlotsSection(
    state: AppViewModel.Ui,
    actions: SlotActions,
    onOpenSlotMods: (Int) -> Unit,
    onLaunchSlot: (Int) -> Unit,
    onDismissWeekBackupFailure: () -> Unit,
    onOpenWeekBackupLogs: () -> Unit,
) {
    val existing = state.saveSlots.filter { it.hasSave }
    val free = state.saveSlots.firstFree
    val enabled = !state.saveBusy && state.busy == null
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (free != null) {
                FilledTonalButton(
                    onClick = { onOpenSlotMods(free.index) }, enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = "新建存档" },
                    contentPadding = PaddingValues(horizontal = 14.dp),
                ) {
                    Icon(Icons.Filled.Add, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("新建")
                }
                TextButton(
                    onClick = { actions.import(free.index) }, enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = "导入存档" },
                ) { Text("导入") }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { actions.backup(existing.firstOrNull()?.index) }, enabled = enabled) {
                ToolGlyphIcon(ToolGlyph.Archive, LocalContentColor.current, 18.dp)
                Spacer(Modifier.width(6.dp))
                Text("备份管理")
            }
        }
        state.weekBackupFailure?.let { failure ->
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("第 ${failure.week} 周自动备份失败", style = MaterialTheme.typography.titleSmall)
                        Text(failure.message, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = onOpenWeekBackupLogs) { Text("查看日志") }
                    IconButton(onClick = onDismissWeekBackupFailure) { Icon(Icons.Filled.Clear, "关闭备份提示") }
                }
            }
        }
        if (existing.isEmpty() && !state.loading) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ToolGlyphIcon(ToolGlyph.Folder, MaterialTheme.colorScheme.primary, 40.dp)
                    Text("暂无存档", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        existing.forEach { slot ->
            val mods = state.slotMods[slot.index]
            Surface(
                onClick = { onOpenSlotMods(slot.index) },
                enabled = enabled,
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(start = 18.dp, top = 14.dp, end = 18.dp, bottom = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SlotNumber(slot)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(slot.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(slot.progressLine(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        SlotMenu(slot, actions, enabled)
                    }
                    SlotStats(slot)
                    val missing = mods?.missingRefs?.size ?: 0
                    if (missing > 0) {
                        Text("缺少 $missing 个 MOD", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelMedium)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { onOpenSlotMods(slot.index) },
                            enabled = enabled,
                            modifier = Modifier.weight(1.25f).semantics { contentDescription = "管理${slot.name}的 MOD 和 DLC" },
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) {
                            ToolGlyphIcon(ToolGlyph.Sliders, MaterialTheme.colorScheme.onSecondaryContainer, 18.dp)
                            Spacer(Modifier.width(6.dp))
                            if (slot.meta.config == null) Text("配置读取失败")
                            else Text("MOD ${mods?.enabledIds?.size ?: slot.modCount} · DLC ${state.slotDlc[slot.index].orEmpty().size}")
                        }
                        Button(
                            onClick = { onLaunchSlot(slot.index) },
                            enabled = enabled && state.packInstalled && slot.index in 0..2,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) {
                            Icon(Icons.Filled.PlayArrow, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("进入游戏")
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SlotNumber(slot: SaveSlots.Slot) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
        Box(Modifier.size(46.dp).semantics { contentDescription = slot.name }, contentAlignment = Alignment.Center) {
            Text("${slot.index + 1}", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

internal fun SaveSlots.Slot.progressLine() = listOfNotNull(
    meta.week.takeIf { it >= 0 }?.let { "第 $it 周" },
    GameDlc.MODES.firstOrNull { it.id == meta.gameMode }?.label ?: meta.modeLabel,
    if (meta.inRaid) meta.areaLabel else "小镇",
).joinToString(" · ")

@Composable
internal fun SlotStats(slot: SaveSlots.Slot) {
    val meta = slot.meta
    val time = meta.dateTime.ifBlank {
        if (slot.modified > 0) SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.CHINA).format(Date(slot.modified)) else ""
    }.replace(Regex("(\\d{2}:\\d{2}):\\d{2}$"), "$1")
    val stats = listOfNotNull(meta.playTimeText, meta.heroCount.takeIf { it >= 0 }?.let { "英雄 $it" }).joinToString(" · ")
    if (time.isNotEmpty() || stats.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stats, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(time, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
