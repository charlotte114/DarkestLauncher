package moe.ddlauncher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.GameDlc
import moe.ddlauncher.SaveSlots

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun SlotConfiguration(
    slot: SaveSlots.Slot,
    state: AppViewModel.Ui,
    onNameChange: (Int, String) -> Unit,
    onModeChange: (Int, String) -> Unit,
    onToggleDlc: (Int, String, Boolean) -> Unit,
    onSetDlc: (Int, List<String>) -> Unit,
    onOpenBackups: () -> Unit = {},
) {
    val index = slot.index
    val readable = !slot.hasSave || slot.meta.config != null
    val dlc = state.slotDlc[index].orEmpty()
    val mode = GameDlc.sanitizeModeForDlc(state.newSaveModes[index].orEmpty(), dlc)
    var pickingDlc by rememberSaveable(index) { mutableStateOf(false) }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 12.dp)) {
                if (slot.hasSave) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SlotNumber(slot)
                        Spacer(Modifier.width(12.dp))
                        Text(slot.progressLine(), style = MaterialTheme.typography.titleMedium)
                    }
                    SlotStats(slot)
                } else {
                    OutlinedTextField(
                        value = state.newSaveNames[index] ?: GameDlc.DEFAULT_NAME,
                        onValueChange = { onNameChange(index, it) },
                        label = { Text("存档名称") },
                        placeholder = { Text(GameDlc.DEFAULT_NAME) },
                        singleLine = true,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text("难度", style = MaterialTheme.typography.titleSmall)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GameDlc.availableModes(dlc).forEach { item ->
                            DdFilterChip(
                                selected = mode == item.id,
                                label = item.label,
                                onClick = { onModeChange(index, item.id) },
                            )
                        }
                    }
                }
            }
            SettingsDivider()
            SettingsRow(
                title = "DLC",
                onClick = { pickingDlc = true },
                enabled = readable && !state.saveBusy,
                trailing = {
                    if (!readable) Text("读取失败", color = MaterialTheme.colorScheme.error)
                    else Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${dlc.size} / ${GameDlc.ALL.size}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "选择 DLC")
                    }
                },
            )
            SettingsDivider()
            SettingsRow(
                title = "备份管理",
                subtitle = "此存档的备份、还原与 ZIP 导入",
                onClick = onOpenBackups,
                enabled = !state.saveBusy,
                trailing = {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "打开备份管理",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
        }
    }
    if (pickingDlc && readable) {
        val required = if (slot.hasSave) GameDlc.requiredBy(slot.meta.gameMode) else null
        ModalBottomSheet(
            onDismissRequest = { pickingDlc = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("DLC  ${dlc.size}/${GameDlc.ALL.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { onSetDlc(index, GameDlc.ALL_IDS) }, enabled = dlc.size != GameDlc.ALL.size) { Text("全开") }
                TextButton(onClick = { onSetDlc(index, emptyList()) }, enabled = dlc.any { it != required }) {
                    Text(if (required != null) "仅保留必需项" else "全关")
                }
            }
            LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                items(GameDlc.ALL, key = { it.id }) { item ->
                    val locked = item.id == required
                    SwitchRow(
                        title = item.label,
                        subtitle = when {
                            locked -> "血月难度必需"
                            !slot.hasSave && item.id == GameDlc.requiredBy("bloodmoon") ->
                                if (mode == "bloodmoon") "关闭后难度改为极暗" else "解锁血月难度"
                            else -> null
                        },
                        checked = item.id in dlc,
                        enabled = !locked || item.id !in dlc,
                        onCheckedChange = { onToggleDlc(index, item.id, it) },
                    )
                }
            }
        }
    }
}

/** 只把目标存档尚未启用的项追加到末尾。已全部启用时仍可直接跳到该档排序。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddToSlotSheet(
    state: AppViewModel.Ui,
    ids: List<String>,
    onChoose: (Int, List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val targets = state.saveSlots.filter { it.hasSave } + listOfNotNull(state.saveSlots.firstFree)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Text("添加到存档", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp))
        Text(
            if (ids.size == 1) state.mods.firstOrNull { it.id == ids.first() }?.displayName.orEmpty() else "已选 ${ids.size} 个 MOD",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, top = 6.dp, end = 20.dp, bottom = 12.dp),
        )
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            items(targets, key = { it.index }) { slot ->
                val active = state.slotMods[slot.index]?.enabledIds.orEmpty().toSet()
                val add = ids.filterNot { it in active }
                SettingsRow(
                    title = if (slot.hasSave) slot.displayName else "新建存档",
                    subtitle = if (slot.hasSave) slot.progressLine() else "槽位 ${slot.index + 1}",
                    leading = {
                        if (slot.hasSave) SlotNumber(slot)
                        else Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.padding(horizontal = 11.dp))
                    },
                    trailing = {
                        Text(
                            if (add.isEmpty()) "已启用" else "添加 ${add.size} 个",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    },
                    enabled = !state.saveBusy && state.busy == null && !state.loading,
                    onClick = { onChoose(slot.index, add) },
                )
            }
        }
    }
}
