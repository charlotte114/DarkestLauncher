package moe.ddlauncher.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.MOD_LOCAL_SOURCE
import moe.ddlauncher.ModGroup
import moe.ddlauncher.ModGroups
import moe.ddlauncher.ModInfo

/** 库和存档共用搜索、筛选、详情与多选。只有存档有启用状态，只有库能删除文件。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModManagementScreen(
    slotIndex: Int?,
    state: AppViewModel.Ui,
    slotActions: SlotActions,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onLaunchSlot: (Int) -> Unit,
    onOpenSlot: (Int) -> Unit,
    onOpenWorkshop: () -> Unit,
    onOpenSettings: () -> Unit,
    onGrant: () -> Unit,
    onImportMods: (List<Uri>) -> Unit,
    onSetModsEnabled: (Int, Collection<String>, Boolean) -> Unit,
    onReorderMods: (Int, List<String>, List<String>) -> Unit,
    onToggleDlc: (Int, String, Boolean) -> Unit,
    onSetDlc: (Int, List<String>) -> Unit,
    onNewSaveNameChange: (Int, String) -> Unit,
    onNewSaveModeChange: (Int, String) -> Unit,
    onUpdateMod: (String) -> Unit,
    onRenameMod: (String, String) -> Boolean,
    onDeleteMod: (ModInfo) -> Unit,
    onDeleteManyMods: (List<ModInfo>) -> Unit,
    onMoveModsToGroup: (List<String>, String?) -> Unit,
    onCreateGroup: (String) -> Boolean,
    onRenameGroup: (String, String) -> Boolean,
    onDeleteGroup: (String) -> Unit,
    onMoveGroup: (Int, Int) -> Unit,
    onLoadModsSnapshots: () -> Unit,
    onBackupMods: () -> Unit,
    onRestoreModsBackup: (String) -> Unit,
    onDeleteModsBackup: (String) -> Unit,
) {
    val library = slotIndex == null
    val slot = state.saveSlots.firstOrNull { it.index == slotIndex }
    val config = state.slotMods[slotIndex]
    val enabledIds = config?.enabledIds.orEmpty()
    val priority = remember(enabledIds) { enabledIds.withIndex().associate { it.value to it.index + 1 } }
    val byId = remember(state.mods) { state.mods.associateBy { it.id } }
    val ordered = remember(byId, config?.orderIds) {
        if (library) byId.values.sortedBy { it.displayName.lowercase() }
        else config?.orderIds.orEmpty().mapNotNull { byId[it] }
    }
    val usage = remember(library, state.slotMods, state.saveSlots) {
        val used = mutableMapOf<String, MutableList<String>>()
        if (library) {
            val slots = state.saveSlots.filter { it.hasSave } + listOfNotNull(state.saveSlots.firstFree)
            for (s in slots) {
                val label = if (s.hasSave) s.name else "新档预设"
                state.slotMods[s.index]?.enabledIds?.forEach { used.getOrPut(it) { mutableListOf() }.add(label) }
            }
        }
        used.mapValues { it.value.joinToString("、") }
    }
    var wasExisting by rememberSaveable(slotIndex) { mutableStateOf(slot?.hasSave == true) }
    LaunchedEffect(slot?.hasSave) {
        if (slot?.hasSave == true) wasExisting = true
        else if (slot != null && wasExisting) onBack()
    }
    var detailId by remember { mutableStateOf<String?>(null) }
    var showGroups by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    var showMissing by remember { mutableStateOf(false) }
    var pendingAdd by remember { mutableStateOf<List<String>?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var activeOnly by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val dragScope = rememberCoroutineScope()
    var draggingId by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<List<String>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), onImportMods)
    val launchImport = { picker.launch(zipTypes) }
    val cancelSelection = { selected = emptySet(); selecting = false }
    val back = {
        when {
            selecting -> cancelSelection()
            searching -> { searching = false; query = "" }
            else -> onBack()
        }
    }
    BackHandler(onBack = back)
    LaunchedEffect(searching) {
        if (searching) {
            focus.requestFocus()
            listState.scrollToItem(0)
        }
    }
    LaunchedEffect(state.groups.groups) { if (!state.groups.exists(group)) group = null }
    LaunchedEffect(byId) { selected = selected.intersect(byId.keys) }
    val visible = remember(ordered, query, group, state.groups.assign, activeOnly, priority) {
        val keyword = query.trim()
        ordered.filter { mod ->
            (!activeOnly || mod.id in priority) && (group == null || state.groups.groupOf(mod.id) == group) &&
                (keyword.isEmpty() || mod.displayName.contains(keyword, true) || mod.originalName.contains(keyword, true) ||
                    mod.workshopId.contains(keyword) || mod.id.contains(keyword, true))
        }
    }
    val visibleIds = remember(visible) { visible.map { it.id } }
    val draggable by rememberUpdatedState(remember(visibleIds, priority) { visibleIds.filter { it in priority } })
    val modCount by rememberUpdatedState(visible.size)
    val shown = preview?.let { ids -> ids.mapNotNull { byId[it] } + visible.filter { it.id !in priority } } ?: visible
    val canEdit = state.hasAccess && !state.saveBusy && !state.modsBackupBusy && state.busy == null
    val allSelected = visibleIds.isNotEmpty() && selected.containsAll(visibleIds)
    val missing = config?.missingRefs.orEmpty()

    Scaffold(
        modifier = Modifier.imePadding(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    title = {
                        when {
                            selecting -> Text("已选 ${selected.size}", style = MaterialTheme.typography.titleLarge)
                            searching -> ModsSearchField(query, { query = it }, focus, { query = "" })
                            library -> DdTopBarTitle("Darkest 启动器")
                            else -> DdTopBarTitle(if (slot?.hasSave == true) slot.displayName else "新建存档 · ${(slotIndex ?: 0) + 1}")
                        }
                    },
                    navigationIcon = {
                        if (!library || searching || selecting) {
                            IconButton(onClick = back) {
                                if (selecting) Icon(Icons.Filled.Clear, "取消多选")
                                else Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                            }
                        }
                    },
                    actions = {
                        if (selecting) {
                            TextButton(
                                onClick = { selected = if (allSelected) selected - visibleIds.toSet() else selected + visibleIds },
                                enabled = visibleIds.isNotEmpty(),
                            ) { Text(if (allSelected) "取消全选" else "全选") }
                        } else if (!searching) {
                            if (ordered.isNotEmpty()) {
                                IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, "搜索 MOD") }
                            }
                            IconButton(onClick = onOpenWorkshop) { Icon(Icons.Filled.ShoppingCart, "创意工坊") }
                            if (library) {
                                IconButton(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, "设置") }
                            } else if (slot != null) SlotMenu(slot, slotActions, canEdit)
                        }
                    },
                )
                if (library && !searching && !selecting) LauncherTabs(state, library = true, onSwitch = onBack)
            }
        },
        bottomBar = {
            if (selecting) {
                SelectionBar(
                    enabled = selected.isNotEmpty() && canEdit,
                    groups = state.groups.groups,
                    onMove = { onMoveModsToGroup(selected.toList(), it); cancelSelection() },
                    onAdd = if (library) ({ pendingAdd = selected.toList() }) else null,
                    onDelete = { confirmDelete = true },
                    onToggle = { enable ->
                        if (slotIndex != null) onSetModsEnabled(slotIndex, selected, enable)
                        cancelSelection()
                    },
                )
            } else if (slot != null && !searching) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Button(
                        onClick = { onLaunchSlot(slot.index) },
                        enabled = canEdit && state.packInstalled && slot.index in 0..2,
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp).heightIn(min = 52.dp),
                    ) {
                        Icon(Icons.Filled.PlayArrow, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (slot.hasSave) "进入游戏" else "创建并进入游戏", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        },
    ) { inner ->
        PullToRefreshBox(
            isRefreshing = state.loading,
            onRefresh = { if (canEdit) onRefresh() },
            modifier = Modifier.padding(inner).fillMaxSize(),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
            ) {
                if (!state.hasAccess && !state.loading) {
                    item { Button(onClick = onGrant) { Text("允许文件访问") } }
                    return@LazyColumn
                }
                if (!searching && !selecting) {
                    if (slot != null) {
                        item(key = "config") {
                            SlotConfiguration(slot, state, onNewSaveNameChange, onNewSaveModeChange, onToggleDlc, onSetDlc)
                        }
                        if (missing.isNotEmpty()) {
                            item { TextButton(onClick = { showMissing = true }) { Text("缺少 ${missing.size} 个 MOD") } }
                        }
                        (state.modSyncIssues[slotIndex] ?: config?.issue)?.let { issue ->
                            item(key = "mod-sync-issue") {
                                Text(
                                    if (slot.hasSave) "MOD 未同步到存档：$issue" else issue,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    } else if (library) {
                        item(key = "tools") {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                FilledTonalButton(onClick = launchImport, enabled = canEdit, contentPadding = PaddingValues(horizontal = 14.dp)) {
                                    Icon(Icons.Filled.Add, null, Modifier.size(20.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("导入 MOD")
                                }
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { showGroups = true }) { Text("分组管理") }
                                TextButton(onClick = { onLoadModsSnapshots(); showBackup = true }) { Text("MOD 备份") }
                            }
                        }
                    }
                }
                if (ordered.isNotEmpty()) {
                    item(key = "filters") {
                        ModFilters(
                            groups = state.groups.groups,
                            group = group,
                            onGroup = { group = it },
                            activeOnly = activeOnly,
                            onActiveOnly = if (library) null else ({ activeOnly = !activeOnly }),
                            count = visible.size,
                            enabledCount = visible.count { it.id in priority },
                            canSelect = !selecting && visible.isNotEmpty(),
                            onSelect = { selecting = true },
                            onToggleAll = { enable -> if (slotIndex != null) onSetModsEnabled(slotIndex, visibleIds, enable) },
                            onImport = launchImport,
                        )
                    }
                }
                if (visible.isEmpty() && !state.loading) {
                    item(key = "empty") {
                        val empty = ordered.isEmpty()
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ToolGlyphIcon(ToolGlyph.Archive, MaterialTheme.colorScheme.primary, 36.dp)
                            Text(
                                when {
                                    empty -> "暂无 MOD"
                                    activeOnly && query.isBlank() && group == null -> "暂无已启用的 MOD"
                                    else -> "没有匹配的 MOD"
                                },
                                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (empty) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!library) FilledTonalButton(onClick = launchImport, enabled = canEdit) { Text("导入 MOD") }
                                    FilledTonalButton(onClick = onOpenWorkshop) { Text("创意工坊") }
                                }
                            }
                        }
                    }
                }
                itemsIndexed(shown, key = { _, m -> "mod:${m.id}" }) { index, mod ->
                    val active = mod.id in priority
                    val longSelect = { selected = setOf(mod.id); selecting = true }
                    val sortable = !selecting && canEdit && active && draggable.size > 1
                    ModRow(
                        mod = if (library) mod else mod.copy(enabled = active),
                        libraryUsage = if (library) usage[mod.id] ?: "未使用" else null,
                        hasUpdate = state.updates.containsKey(mod.id),
                        busy = state.updateBusy,
                        dragging = draggingId == mod.id,
                        selectionMode = selecting,
                        selected = mod.id in selected,
                        first = index == 0,
                        last = index == shown.lastIndex,
                        priorityLabel = if (active) draggable.getOrNull(index)?.let { priority[it]?.toString() } else null,
                        modifier = Modifier.animateItem(),
                        onLongSelect = if (!selecting && !sortable) longSelect else null,
                        dragModifier = if (!sortable) Modifier else Modifier.modDragToSort(
                            modId = mod.id,
                            listState = listState,
                            scope = dragScope,
                            visibleIds = { preview ?: draggable },
                            modCount = { modCount },
                            onReorder = { preview = it },
                            onDragState = { dragging ->
                                draggingId = if (dragging) mod.id else null
                                if (!dragging) preview = null
                            },
                            onCommit = {
                                // 拖动仅预览，松手才合并可见优先级并写档一次。
                                val order = preview
                                if (slotIndex != null && order != null) onReorderMods(slotIndex, draggable, order)
                            },
                            onLongSelect = longSelect,
                        ),
                        onToggle = { enable ->
                            if (slotIndex == null) pendingAdd = listOf(mod.id)
                            else onSetModsEnabled(slotIndex, listOf(mod.id), enable)
                        },
                        onClick = {
                            if (selecting) selected = if (mod.id in selected) selected - mod.id else selected + mod.id
                            else detailId = mod.id
                        },
                        onUpdate = { onUpdateMod(mod.id) },
                    )
                }
            }
        }
    }

    byId[detailId]?.let { mod ->
        ModSheet(
            mod = if (library) mod else mod.copy(enabled = mod.id in priority),
            forSave = !library,
            groups = state.groups.groups,
            currentGroup = state.groups.groupOf(mod.id),
            onMoveToGroup = { onMoveModsToGroup(listOf(mod.id), it) },
            onDismiss = { detailId = null },
            onToggle = { enabled ->
                if (slotIndex != null) onSetModsEnabled(slotIndex, listOf(mod.id), enabled)
                else { detailId = null; pendingAdd = listOf(mod.id) }
            },
            onRename = { onRenameMod(mod.id, it) },
            onDelete = { detailId = null; onDeleteMod(mod) },
        )
    }
    pendingAdd?.let { ids ->
        AddToSlotSheet(
            state, ids,
            onChoose = { index, add ->
                pendingAdd = null
                cancelSelection()
                if (add.isNotEmpty()) onSetModsEnabled(index, add, true)
                onOpenSlot(index)
            },
            onDismiss = { pendingAdd = null },
        )
    }
    if (showMissing) {
        AlertDialog(
            onDismissRequest = { showMissing = false },
            title = { Text("缺少的 MOD") },
            text = {
                val entries = missing.joinToString("\n") { ref ->
                    val source = when (ref.source) {
                        MOD_LOCAL_SOURCE -> "本地"
                        "" -> "来源未知"
                        else -> ref.source
                    }
                    "${ref.name}（$source）"
                }
                Text(entries, Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = { TextButton(onClick = { showMissing = false; onOpenWorkshop() }) { Text("创意工坊") } },
            dismissButton = { TextButton(onClick = { showMissing = false }) { Text("关闭") } },
        )
    }
    if (showGroups) {
        GroupManagerDialog(
            groups = state.groups.groups,
            modCounts = state.mods.groupingBy { state.groups.groupOf(it.id) }.eachCount(),
            ungrouped = state.mods.filter { state.groups.groupOf(it.id).isEmpty() }.map { it.id },
            onCreate = onCreateGroup, onRename = onRenameGroup, onDelete = onDeleteGroup,
            onMoveGroup = onMoveGroup, onMoveAll = onMoveModsToGroup, onDismiss = { showGroups = false },
        )
    }
    if (showBackup) {
        ModsBackupDialog(
            snapshots = state.modsSnaps, busy = state.modsBackupBusy,
            onBackup = onBackupMods, onRestore = onRestoreModsBackup, onDelete = onDeleteModsBackup,
            onDismiss = { showBackup = false },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("从库中删除 ${selected.size} 个 MOD？") },
            text = { Text("文件和转换备份将永久删除，所有存档都会受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDeleteManyMods(selected.mapNotNull { byId[it] })
                    cancelSelection()
                }) { Text("删除", color = dangerColor()) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun ModFilters(
    groups: List<ModGroup>,
    group: String?,
    onGroup: (String?) -> Unit,
    activeOnly: Boolean,
    onActiveOnly: (() -> Unit)?,
    count: Int,
    enabledCount: Int,
    canSelect: Boolean,
    onSelect: () -> Unit,
    onToggleAll: (Boolean) -> Unit,
    onImport: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val library = onActiveOnly == null
    Column(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (library) "已安装 $count" else "MOD  $enabledCount / $count",
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
            )
            if (canSelect) TextButton(onClick = onSelect) { Text("多选") }
            if (onActiveOnly != null) {
                FilterChip(selected = activeOnly, onClick = onActiveOnly, label = { Text("已启用") }, shape = MaterialTheme.shapes.large)
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "更多 MOD 操作") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("导入 MOD") }, onClick = { menu = false; onImport() })
                        DropdownMenuItem(text = { Text("启用列表中的 $count 个") }, enabled = enabledCount < count, onClick = { menu = false; onToggleAll(true) })
                        DropdownMenuItem(text = { Text("关闭列表中的 $count 个") }, enabled = enabledCount > 0, onClick = { menu = false; onToggleAll(false) })
                    }
                }
            }
        }
        if (groups.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = group == null, onClick = { onGroup(null) }, label = { Text("全部") })
                (groups + ModGroup("", ModGroups.UNGROUPED)).forEach { g ->
                    FilterChip(selected = group == g.id, onClick = { onGroup(if (group == g.id) null else g.id) }, label = { Text(g.name) })
                }
            }
        }
    }
}

@Composable
private fun SelectionBar(
    enabled: Boolean,
    groups: List<ModGroup>,
    onMove: (String?) -> Unit,
    onAdd: (() -> Unit)?,
    onDelete: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (onAdd != null) {
                if (groups.isNotEmpty()) {
                    Box {
                        TextButton(onClick = { menu = true }, enabled = enabled) { Text("移入分组") }
                        GroupMenu(expanded = menu, groups = groups, onDismiss = { menu = false }, onPick = {
                            menu = false
                            onMove(it)
                        })
                    }
                }
                IconButton(onClick = onDelete, enabled = enabled) { Icon(Icons.Filled.Delete, "从库中删除") }
                Button(onClick = onAdd, enabled = enabled, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("添加到存档")
                }
            } else {
                FilledTonalButton(onClick = { onToggle(false) }, enabled = enabled, modifier = Modifier.weight(1f)) { Text("关闭") }
                Button(onClick = { onToggle(true) }, enabled = enabled, modifier = Modifier.weight(1f)) { Text("启用") }
            }
        }
    }
}
