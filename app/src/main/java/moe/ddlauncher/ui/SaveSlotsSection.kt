package moe.ddlauncher.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.DataPack
import moe.ddlauncher.GameDlc
import moe.ddlauncher.SaveSlots

internal val SaveSlots.Slot.displayName: String
    get() = meta.estateName.ifBlank { name }

internal val List<SaveSlots.Slot>.firstFree: SaveSlots.Slot?
    get() = firstOrNull { !it.hasSave && it.index in 0..2 }

internal val zipTypes get() = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")

/** 列表和详情共用文件选择器。选择文件期间固定目标，避免返回时随第一个空位变化。 */
class SlotActions(
    val backup: (Int?) -> Unit, // 固定到某个具体存档槽位；兜底 null 落到第一个已建档槽位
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
    val fallbackBackupSlot = state.saveSlots.firstOrNull { it.hasSave }?.index
        ?: state.saveSlots.firstOrNull()?.index ?: 0
    val actions = SlotActions(
        backup = { backupSlot = it ?: fallbackBackupSlot; showBackups = true },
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

/**
 * 存档首页主视觉卡：上次游玩的存档 + 一键进入游戏（点卡片主体进配置）。
 * 没有任何已建档槽位时变成「新建存档」引导卡。
 */
@Composable
fun HeroSaveCard(
    state: AppViewModel.Ui,
    onOpenSlotMods: (Int) -> Unit,
    onLaunchSlot: (Int) -> Unit,
) {
    val recent = state.saveSlots.mostRecentlyPlayed
    val free = state.saveSlots.firstFree
    val enabled = !state.saveBusy && state.busy == null
    val colors = MaterialTheme.colorScheme

    Surface(
        onClick = {
            if (recent != null) onOpenSlotMods(recent.index)
            else if (free != null && enabled) onOpenSlotMods(free.index)
        },
        enabled = recent != null || (free != null && enabled),
        shape = MaterialTheme.shapes.extraLarge,
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (recent != null) "上次游玩" else "开始冒险",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.primary,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    when {
                        !state.packInstalled -> "数据包未导入"
                        state.packSize > 0L -> buildString {
                            append(state.gameVersion?.takeIf { it.isNotBlank() }?.let { "v$it · " } ?: "")
                            append(DataPack.gb(state.packSize))
                        }
                        else -> state.gameVersion?.let { "游戏 v$it" }.orEmpty()
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onPrimaryContainer.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(8.dp))
            if (recent != null) {
                Text(
                    recent.displayName,
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    recent.progressLine(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onPrimaryContainer.copy(alpha = 0.85f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                recent.meta.playTimeText?.let { playTime ->
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "已游玩 $playTime · 槽位 ${recent.index + 1}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onPrimaryContainer.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = { onLaunchSlot(recent.index) },
                    enabled = enabled && state.packInstalled && recent.index in 0..2,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("进入游戏", style = MaterialTheme.typography.titleSmall)
                }
            } else {
                Text(
                    "还没有存档",
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.onPrimaryContainer,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "在启动器里选好 MOD、DLC 和难度，直接建进游戏。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onPrimaryContainer.copy(alpha = 0.82f),
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = { if (free != null) onOpenSlotMods(free.index) },
                    enabled = free != null && enabled,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Filled.Add, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("新建存档", style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}

/**
 * 其余存档槽位 + 空槽新建入口的 Material You Bento 卡片流。
 * 宽屏/正常字号两列，窄屏或大字体自动切单列，保证长名字和系统字体放大都不挤字。
 */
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
    val recent = state.saveSlots.mostRecentlyPlayed
    val free = state.saveSlots.firstFree
    val enabled = !state.saveBusy && state.busy == null
    val colors = MaterialTheme.colorScheme

    val fontScale = LocalDensity.current.fontScale
    val screenWidth = LocalConfiguration.current.screenWidthDp
    val twoColumns = screenWidth >= 360 && fontScale <= 1.2f
    val others = existing.filter { it.index != recent?.index }
    val tiles = others + listOfNotNull(free)
    val rows = tiles.chunked(if (twoColumns) 2 else 1)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        state.weekBackupFailure?.let { failure ->
            Surface(
                shape = MaterialTheme.shapes.large,
                color = colors.errorContainer,
                contentColor = colors.onErrorContainer,
            ) {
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

        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "存档槽位",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.weight(1f))
            if (free != null) {
                TextButton(
                    onClick = { actions.import(free.index) }, enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier.semantics { contentDescription = "导入存档" },
                ) { Text("导入") }
            }
        }

        if (rows.isEmpty()) {
            if (!state.loading) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = colors.surfaceContainerLow,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ToolGlyphIcon(ToolGlyph.Folder, colors.primary, 28.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "暂无可用存档槽位",
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { slot ->
                        SlotBentoTile(
                            slot = slot,
                            state = state,
                            actions = actions,
                            enabled = enabled,
                            onOpenSlotMods = onOpenSlotMods,
                            onLaunchSlot = onLaunchSlot,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (twoColumns && row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SlotBentoTile(
    slot: SaveSlots.Slot,
    state: AppViewModel.Ui,
    actions: SlotActions,
    enabled: Boolean,
    onOpenSlotMods: (Int) -> Unit,
    onLaunchSlot: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    if (!slot.hasSave) {
        Surface(
            onClick = { onOpenSlotMods(slot.index) },
            enabled = enabled,
            shape = MaterialTheme.shapes.extraLarge,
            color = colors.surfaceContainer,
            border = BorderStroke(1.dp, colors.outlineVariant),
            modifier = modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.primaryContainer,
                        contentColor = colors.primary,
                    ) {
                        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Add, contentDescription = null, Modifier.size(20.dp))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        "空槽 ${slot.index + 1}",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "新建存档",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "预设 MOD · DLC · 难度",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(
                    onClick = { onOpenSlotMods(slot.index) },
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "新建存档" },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Text("开始配置", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
        return
    }

    val mods = state.slotMods[slot.index]
    val modCount = mods?.enabledIds?.size ?: slot.modCount
    val dlcCount = state.slotDlc[slot.index].orEmpty().size
    Surface(
        onClick = { onOpenSlotMods(slot.index) },
        enabled = enabled,
        shape = MaterialTheme.shapes.extraLarge,
        color = colors.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SlotNumber(slot, size = 36.dp)
                Spacer(Modifier.weight(1f))
                SlotMenu(slot, actions, enabled)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                slot.displayName,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                // 半宽小卡省略「副本中」后缀，避免把「副本中」折出单字孤儿行；完整进度在单档页和 Hero 卡展示
                slot.progressLine().removeSuffix(" · 副本中"),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            val missing = mods?.missingRefs?.size ?: 0
            val readable = slot.meta.config != null
            Text(
                when {
                    !readable -> "配置读取失败"
                    missing > 0 -> "MOD ${if (modCount >= 0) modCount else 0} · 缺 $missing"
                    else -> "MOD ${if (modCount >= 0) modCount else 0} · DLC $dlcCount"
                },
                style = MaterialTheme.typography.labelMedium,
                color = when {
                    !readable -> colors.error
                    missing > 0 -> colors.tertiary
                    else -> colors.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(
                onClick = { onLaunchSlot(slot.index) },
                enabled = enabled && state.packInstalled && slot.index in 0..2,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("进入游戏", style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun SlotNumber(slot: SaveSlots.Slot, size: Dp = 46.dp) {
    Surface(shape = RoundedCornerShape((size.value * 0.34f).dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Box(Modifier.size(size).semantics { contentDescription = slot.name }, contentAlignment = Alignment.Center) {
            Text(
                "${slot.index + 1}",
                style = if (size < 42.dp) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

/** 最近一次「游戏内保存」的已建档槽位：改 MOD 配置会改文件 mtime，不能让它顶替真正最近游玩的存档。 */
private val List<SaveSlots.Slot>.mostRecentlyPlayed: SaveSlots.Slot?
    get() = filter { it.hasSave }.maxByOrNull { slot ->
        val inGame = runCatching {
            SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.CHINA).parse(slot.meta.dateTime.trim())?.time ?: 0L
        }.getOrDefault(0L)
        if (inGame > 0L) inGame else slot.modified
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
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stats, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (time.isNotEmpty()) {
                Text(
                    time, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
        }
    }
}
