package moe.ddlauncher.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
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
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FabPosition
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.MOD_LOCAL_SOURCE
import moe.ddlauncher.ModGroup
import moe.ddlauncher.ModGroups
import moe.ddlauncher.ModInfo

/**
 * MOD 库顶栏 slogan 候选池：目前只有一句时固定显示该句；往列表里补充候选句后，每次进入自动随机抽取。
 */
private val LibrarySlogans = listOf(
    "武装到牙齿，再踏入黑暗。",
)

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
    onReorderGroupMods: (String, List<String>) -> Boolean = { _, _ -> true },
    onLoadModsSnapshots: () -> Unit,
    onBackupMods: () -> Unit,
    onRestoreModsBackup: (String) -> Unit,
    onDeleteModsBackup: (String) -> Unit,
    /** MOD 库作为一级目的地时传入底部胶囊导航栏；单档配置页留空，改用悬浮启动按钮。 */
    navigationBar: @Composable () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
) {
    val library = slotIndex == null
    val slot = state.saveSlots.firstOrNull { it.index == slotIndex }
    val config = state.slotMods[slotIndex]
    val enabledIds = config?.enabledIds.orEmpty()
    val priority = remember(enabledIds) { enabledIds.withIndex().associate { it.value to it.index + 1 } }
    val byId = remember(state.mods) { state.mods.associateBy { it.id } }
    val librarySections = remember(state.mods, state.groups) { state.groups.arrange(state.mods) }
    val isNewSave = !library && slot != null && !slot.hasSave
    val hasManualOrder = isNewSave && slot?.let { state.groups.hasCustomSlotOrder(it.index) } == true
    val groupedView = library || (isNewSave && !hasManualOrder)
    val ordered = remember(library, byId, config?.orderIds, enabledIds, librarySections, hasManualOrder) {
        when {
            library -> librarySections.flatMap { it.mods }
            hasManualOrder -> {
                val enabledSet = enabledIds.toSet()
                (enabledIds + config?.orderIds.orEmpty().filterNot { it in enabledSet }).mapNotNull { byId[it] }
            }
            else -> config?.orderIds.orEmpty().mapNotNull { byId[it] }
        }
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
    var searching by rememberSaveable(slotIndex) { mutableStateOf(false) }
    var query by rememberSaveable(slotIndex) { mutableStateOf("") }
    var group by rememberSaveable(slotIndex) { mutableStateOf<String?>(null) }
    var activeOnly by rememberSaveable(slotIndex) { mutableStateOf(false) }
    var collapsedGroups by remember(slotIndex) { mutableStateOf(emptySet<String>()) }

    // ---- 排序模式状态：草稿顺序本地即时响应，写入按 before -> after 串联到串行队列 ----
    var reorderMode by rememberSaveable(slotIndex) { mutableStateOf(false) }
    var draftOrder by remember(slotIndex, reorderMode) { mutableStateOf(enabledIds) }
    var lastCommittedOrder by remember(slotIndex, reorderMode) { mutableStateOf(enabledIds) }
    var highlightId by remember { mutableStateOf<String?>(null) }
    var jumpDialogId by remember { mutableStateOf<String?>(null) }
    val latestDraftOrder by rememberUpdatedState(draftOrder)
    var draftGroupOrders by remember(slotIndex, reorderMode) { mutableStateOf(emptyMap<String, List<String>>()) }
    var committedGroupOrders by remember(slotIndex, reorderMode) { mutableStateOf(emptyMap<String, List<String>>()) }
    val latestDraftGroups by rememberUpdatedState(draftGroupOrders)
    val latestCommittedGroups by rememberUpdatedState(committedGroupOrders)
    val draftMods = remember(draftOrder, byId) { draftOrder.mapNotNull { byId[it] } }
    // 非 State 的普通可变容器：只在拖动/测量回调里读写，不触发整屏重组
    val itemWindows = remember(slotIndex) { mutableMapOf<String, ClosedFloatingPointRange<Float>>() }
    val viewportBoundsHolder = remember(slotIndex) { floatArrayOf(0f, Float.MAX_VALUE) }

    fun commitDraft(next: List<String>) {
        val before = lastCommittedOrder
        if (before == next) return
        if (slotIndex != null) onReorderMods(slotIndex, before, next)
        lastCommittedOrder = next
    }

    fun commitGroupDraft(gid: String, explicit: List<String>? = null) {
        val next = (explicit ?: latestDraftGroups[gid].orEmpty().ifEmpty {
            state.groups.orderedIdsInGroup(state.mods, gid)
        }).distinct()
        if (next.isEmpty() || next == latestCommittedGroups[gid].orEmpty()) return
        if (!onReorderGroupMods(gid, next)) return
        committedGroupOrders = committedGroupOrders + (gid to next)
        draftGroupOrders = draftGroupOrders + (gid to next)
    }

    fun resetGroupDraft(gid: String) {
        val fallback = latestCommittedGroups[gid] ?: state.groups.orderedIdsInGroup(state.mods, gid)
        draftGroupOrders = draftGroupOrders + (gid to fallback)
    }

    fun groupDraftIds(gid: String): List<String> {
        val members = state.mods.filter { state.groups.groupOf(it.id) == gid }.map { it.id }
        val memberSet = members.toSet()
        val saved = latestDraftGroups[gid] ?: return state.groups.orderedIdsInGroup(state.mods, gid)
        val kept = saved.filter { it in memberSet }.distinct()
        return kept + members.filterNot { it in kept.toSet() }
    }

    val focus = remember { FocusRequester() }
    val dragScope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), onImportMods)
    val launchImport = { picker.launch(zipTypes) }
    val cancelSelection = { selected = emptySet(); selecting = false }
    val exitReorder = { reorderMode = false; jumpDialogId = null }
    val back = {
        when {
            selecting -> cancelSelection()
            reorderMode -> exitReorder()
            searching -> { searching = false; query = "" }
            library && query.isNotEmpty() -> query = ""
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
    LaunchedEffect(highlightId) {
        if (highlightId != null) {
            delay(1300)
            highlightId = null
        }
    }
    LaunchedEffect(state.groups.groups) { if (!state.groups.exists(group)) group = null }
    LaunchedEffect(byId) { selected = selected.intersect(byId.keys) }
    LaunchedEffect(query) { if (query.isNotBlank()) collapsedGroups = emptySet() }

    val visible = remember(ordered, query, group, state.groups.assign, activeOnly, priority) {
        val keyword = query.trim()
        ordered.filter { mod ->
            (!activeOnly || mod.id in priority) && (group == null || state.groups.groupOf(mod.id) == group) &&
                (keyword.isEmpty() || mod.displayName.contains(keyword, true) || mod.originalName.contains(keyword, true) ||
                    mod.workshopId.contains(keyword) || mod.id.contains(keyword, true))
        }
    }
    val visibleIds = remember(visible) { visible.map { it.id } }
    val configOrderRank = remember(config?.orderIds) {
        config?.orderIds.orEmpty().withIndex().associate { it.value to it.index }
    }
    val displaySections = remember(librarySections, visible, group, query, activeOnly, isNewSave, configOrderRank) {
        val visSet = visible.map { it.id }.toSet()
        val filtering = query.isNotBlank() || activeOnly || group != null
        librarySections
            .asSequence()
            .filter { group == null || it.id == group }
            .map { sec ->
                val members = sec.mods.filter { it.id in visSet }
                val sortedMembers = if (isNewSave) {
                    members.sortedBy { configOrderRank[it.id] ?: Int.MAX_VALUE }
                } else members
                sec.copy(mods = sortedMembers)
            }
            .filter { sec -> sec.mods.isNotEmpty() || !filtering }
            .toList()
    }
    val canEdit = state.hasAccess && !state.saveBusy && !state.modsBackupBusy && state.busy == null
    val canReorder = !selecting && (library || enabledIds.size >= 2)
    val allSelected = visibleIds.isNotEmpty() && selected.containsAll(visibleIds)
    val missing = config?.missingRefs.orEmpty()
    val libScrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val librarySlogan = remember { LibrarySlogans.random() }
    val colors = MaterialTheme.colorScheme
    val showFab = !selecting && !reorderMode && (library || (slot != null && !searching))

    val enterReorder: () -> Unit = {
        // 清空筛选与搜索，进入排序模式时面对完整的启用优先级队列，避免只排半截造成理解偏差
        group = null
        activeOnly = false
        query = ""
        searching = false
        if (library) {
            val groupsDraft = state.groups.arrange(state.mods).associate { sec -> sec.id to sec.mods.map { m -> m.id } }
            draftGroupOrders = groupsDraft
            committedGroupOrders = groupsDraft
        } else {
            draftOrder = enabledIds
            lastCommittedOrder = enabledIds
        }
        reorderMode = true
        dragScope.launch { listState.scrollToItem(0) }
    }

    Scaffold(
        modifier = Modifier
            .imePadding()
            .then(if (library && !selecting) Modifier.nestedScroll(libScrollBehavior.nestedScrollConnection) else Modifier),
        containerColor = colors.background,
        topBar = {
            when {
                selecting -> {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surface),
                        title = { Text("已选 ${selected.size}", style = MaterialTheme.typography.titleLarge) },
                        navigationIcon = {
                            IconButton(onClick = back) { Icon(Icons.Filled.Clear, "取消多选") }
                        },
                        actions = {
                            TextButton(
                                onClick = { selected = if (allSelected) selected - visibleIds.toSet() else selected + visibleIds },
                                enabled = visibleIds.isNotEmpty(),
                            ) { Text(if (allSelected) "取消全选" else "全选") }
                        },
                    )
                }

                reorderMode -> {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                        title = {
                            Column {
                                Text(
                                    if (library) "分组与组内排序" else "调整 MOD 顺序",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    if (library) "上下移动分组，未分组固定最后"
                                    else "已启用 ${draftOrder.size} 个 · #1 最先生效",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = exitReorder) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "退出排序") }
                        },
                        actions = {
                            TextButton(onClick = exitReorder) {
                                Text("完成", fontWeight = FontWeight.SemiBold)
                            }
                        },
                    )
                }

                library -> {
                    // 顶栏与常驻搜索胶囊共用同一个实色容器，折叠滚动时不出现色差接缝，卡片从整块容器底部滑过
                    Surface(color = colors.surface) {
                        Column {
                            DdSloganTopBar(
                                title = "MOD 库",
                                slogan = librarySlogan,
                                scrollBehavior = libScrollBehavior,
                                containerColor = colors.surface,
                                actions = {
                                    IconButton(onClick = onOpenSettings) {
                                        Icon(Icons.Filled.Settings, contentDescription = "设置")
                                    }
                                    Box {
                                        var menu by remember { mutableStateOf(false) }
                                        IconButton(onClick = { menu = true }) {
                                            Icon(Icons.Filled.MoreVert, contentDescription = "更多库操作")
                                        }
                                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                            DropdownMenuItem(
                                                text = { Text("分组管理") },
                                                onClick = { menu = false; showGroups = true },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("MOD 备份") },
                                                onClick = {
                                                    menu = false
                                                    onLoadModsSnapshots()
                                                    showBackup = true
                                                },
                                            )
                                        }
                                    }
                                },
                            )
                            ModsSearchField(
                                query = query,
                                onQueryChange = { query = it },
                                focusRequester = null,
                                onClear = { query = "" },
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                                placeholder = "搜索名称、目录或工坊 ID",
                            )
                        }
                    }
                }

                else -> {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                        title = {
                            when {
                                searching -> ModsSearchField(query, { query = it }, focus, { query = "" })
                                else -> DdTopBarTitle(if (slot?.hasSave == true) slot.displayName else "新建存档 · ${(slotIndex ?: 0) + 1}")
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = back) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                            }
                        },
                        actions = {
                            if (!searching) {
                                if (ordered.isNotEmpty()) {
                                    IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, "搜索 MOD") }
                                }
                                IconButton(onClick = onOpenWorkshop) { Icon(Icons.Filled.ShoppingCart, "创意工坊") }
                                if (slot != null) SlotMenu(slot, slotActions, canEdit)
                            }
                        },
                    )
                }
            }
        },
        bottomBar = {
            when {
                selecting -> {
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
                }

                library && !reorderMode -> navigationBar()
            }
        },
        floatingActionButton = {
            when {
                library && !selecting && !reorderMode -> {
                    ExtendedFloatingActionButton(
                        onClick = launchImport,
                        containerColor = colors.primaryContainer,
                        contentColor = colors.onPrimaryContainer,
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("导入 MOD", fontWeight = FontWeight.Medium)
                    }
                }

                slot != null && !selecting && !searching && !reorderMode -> {
                    ExtendedFloatingActionButton(
                        onClick = { if (canEdit && state.packInstalled && slot.index in 0..2) onLaunchSlot(slot.index) },
                        containerColor = colors.primary,
                        contentColor = colors.onPrimary,
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (slot.hasSave) "进入游戏" else "创建并进入游戏",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
        },
        floatingActionButtonPosition = FabPosition.End,
    ) { inner ->
        if (reorderMode) {
            // 排序模式独立 LazyColumn 布局，直接拿同一 listState，关闭下拉刷新防误触
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .padding(inner)
                    .fillMaxSize()
                    .onGloballyPositioned {
                        val b = it.boundsInWindow()
                        viewportBoundsHolder[0] = b.top
                        viewportBoundsHolder[1] = b.bottom
                    }
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(top = 4.dp, bottom = 20.dp),
            ) {
                item(key = "reorder-hint") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = colors.surfaceContainer,
                        contentColor = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (library) "点手柄调整组内顺序，也可上下移动分组；改动自动保存。"
                                else "点序号直接输入位置，按住右侧手柄拖动；改动自动保存。",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                if (library) {
                    val groupOrderTitles = state.groups.groups.map { it.id to it.name } + ("" to ModGroups.UNGROUPED)
                    groupOrderTitles.forEach { (gid, title) ->
                        val gIndex = state.groups.groups.indexOfFirst { it.id == gid }
                        item(key = "reorder-group-hdr:$gid") {
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = colors.surfaceContainerHighest,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "${groupDraftIds(gid).size} 个",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    if (gid.isEmpty()) {
                                        Text(
                                            "固定最后",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.onSurfaceVariant,
                                        )
                                    } else {
                                        IconButton(
                                            onClick = { onMoveGroup(gIndex, gIndex - 1) },
                                            enabled = gIndex > 0,
                                            modifier = Modifier.size(36.dp),
                                        ) {
                                            Icon(Icons.Filled.KeyboardArrowUp, "上移分组", Modifier.size(20.dp))
                                        }
                                        IconButton(
                                            onClick = { onMoveGroup(gIndex, gIndex + 1) },
                                            enabled = gIndex >= 0 && gIndex < state.groups.groups.lastIndex,
                                            modifier = Modifier.size(36.dp),
                                        ) {
                                            Icon(Icons.Filled.KeyboardArrowDown, "下移分组", Modifier.size(20.dp))
                                        }
                                    }
                                }
                            }
                        }
                        val groupIds = groupDraftIds(gid)
                        val groupMods = groupIds.mapNotNull { byId[it] }
                        itemsIndexed(groupMods, key = { _, m -> "$REORDER_ITEM_KEY_PREFIX${m.id}" }) { index, mod ->
                            val handleTopHolder = remember(mod.id) { floatArrayOf(0f) }
                            DisposableEffect(mod.id) {
                                onDispose { itemWindows.remove(mod.id) }
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .onGloballyPositioned { coords ->
                                        val b = coords.boundsInWindow()
                                        itemWindows[mod.id] = b.top..b.bottom
                                    }
                                    .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                                    .animateItem(),
                            ) {
                                ReorderModRow(
                                    mod = mod,
                                    position = index + 1,
                                    highlighted = highlightId == mod.id,
                                    onPositionClick = { jumpDialogId = mod.id },
                                    onHandleTop = { handleTopHolder[0] = it },
                                    dragModifier = Modifier.reorderHandleDrag(
                                        modId = mod.id,
                                        listState = listState,
                                        scope = dragScope,
                                        itemWindows = { itemWindows },
                                        handleWindowTop = { handleTopHolder[0] },
                                        viewportBounds = { viewportBoundsHolder[0]..viewportBoundsHolder[1] },
                                        currentOrder = { groupDraftIds(gid) },
                                        onMove = { next -> draftGroupOrders = draftGroupOrders + (gid to next) },
                                        onDragStateChange = { },
                                        onCommit = { commitGroupDraft(gid) },
                                        onCancel = { resetGroupDraft(gid) },
                                    ),
                                )
                            }
                        }
                    }
                } else {
                    itemsIndexed(draftMods, key = { _, m -> "$REORDER_ITEM_KEY_PREFIX${m.id}" }) { index, mod ->
                        val handleTopHolder = remember(mod.id) { floatArrayOf(0f) }
                        DisposableEffect(mod.id) {
                            onDispose { itemWindows.remove(mod.id) }
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { coords ->
                                    val b = coords.boundsInWindow()
                                    itemWindows[mod.id] = b.top..b.bottom
                                }
                                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                                .animateItem(),
                        ) {
                            ReorderModRow(
                                mod = mod,
                                position = index + 1,
                                highlighted = highlightId == mod.id,
                                onPositionClick = { jumpDialogId = mod.id },
                                onHandleTop = { handleTopHolder[0] = it },
                                dragModifier = Modifier.reorderHandleDrag(
                                    modId = mod.id,
                                    listState = listState,
                                    scope = dragScope,
                                    itemWindows = { itemWindows },
                                    handleWindowTop = { handleTopHolder[0] },
                                    viewportBounds = { viewportBoundsHolder[0]..viewportBoundsHolder[1] },
                                    currentOrder = { latestDraftOrder },
                                    onMove = { draftOrder = it },
                                    onDragStateChange = { },
                                    onCommit = { commitDraft(latestDraftOrder) },
                                    onCancel = { draftOrder = lastCommittedOrder },
                                ),
                            )
                        }
                    }
                }
            }
        } else {
            PullToRefreshBox(
                isRefreshing = state.loading,
                onRefresh = { if (canEdit) onRefresh() },
                modifier = Modifier.padding(inner).fillMaxSize(),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 8.dp, bottom = if (showFab) 108.dp else 28.dp),
                ) {
                    if (!state.hasAccess && !state.loading) {
                        item {
                            Button(onClick = onGrant, modifier = Modifier.padding(horizontal = 16.dp)) {
                                Text("允许文件访问")
                            }
                        }
                        return@LazyColumn
                    }
                    if (!selecting && !searching) {
                        if (slot != null) {
                            item(key = "config") {
                                Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                                    SlotConfiguration(
                                        slot, state, onNewSaveNameChange, onNewSaveModeChange, onToggleDlc, onSetDlc,
                                        onOpenBackups = { slotActions.backup(slot.index) },
                                    )
                                }
                            }
                            if (missing.isNotEmpty()) {
                                item(key = "missing") {
                                    MissingModsBanner(
                                        count = missing.size,
                                        onClick = { showMissing = true },
                                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                                    )
                                }
                            }
                            (state.modSyncIssues[slotIndex] ?: config?.issue)?.let { issue ->
                                item(key = "mod-sync-issue") {
                                    Text(
                                        if (slot.hasSave) "MOD 未同步到存档：$issue" else issue,
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                                    )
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
                                canReorder = canReorder,
                                canReorderEnabled = canEdit && (library || enabledIds.size >= 2),
                                onReorder = enterReorder,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                        if (isNewSave && group == null && query.isBlank()) {
                            item(key = "new-save-order-hint") {
                                Text(
                                    if (hasManualOrder) "已手动调整该新档的加载顺序，可点「排序」继续修改。"
                                    else "默认按 MOD 库分组顺序排列，启用 MOD 也按此顺序写入新档。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                                )
                            }
                        }
                    }
                    if (visible.isEmpty() && !state.loading) {
                        item(key = "empty") {
                            val empty = ordered.isEmpty()
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(vertical = 32.dp),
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
                    val renderModRow: @Composable (Modifier, ModInfo) -> Unit = { rowModifier, mod ->
                            val active = mod.id in priority
                            val longSelect = { selected = setOf(mod.id); selecting = true }
                            Box(rowModifier) {
                                ModRow(
                                    mod = if (library) mod else mod.copy(enabled = active),
                                    libraryUsage = if (library) usage[mod.id] ?: "未使用" else null,
                                    hasUpdate = state.updates.containsKey(mod.id),
                                    busy = state.updateBusy,
                                    selectionMode = selecting,
                                    selected = mod.id in selected,
                                    priorityLabel = if (active) priority[mod.id]?.toString() else null,
                                    onLongSelect = if (!selecting) longSelect else null,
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

                    if (groupedView) {
                        for (section in displaySections) {
                            val gid = section.id
                            val expanded = gid !in collapsedGroups
                            item(key = "group-hdr:$gid") {
                                GroupSectionHeader(
                                    title = section.group?.name ?: ModGroups.UNGROUPED,
                                    count = section.mods.size,
                                    enabledCount = if (isNewSave) section.mods.count { it.id in priority } else null,
                                    expanded = expanded,
                                    groups = state.groups.groups,
                                    showMoveAll = library && section.group == null && section.mods.isNotEmpty() && state.groups.groups.isNotEmpty(),
                                    onMoveAll = { target -> onMoveModsToGroup(section.mods.map { it.id }, target) },
                                    onToggleGroupEnabled = if (isNewSave) ({ enable ->
                                        slotIndex?.let { idx -> onSetModsEnabled(idx, section.mods.map { it.id }, enable) }
                                    }) else null,
                                    switchEnabled = canEdit,
                                    onToggle = {
                                        collapsedGroups = if (expanded) collapsedGroups + gid else collapsedGroups - gid
                                    },
                                )
                            }
                            if (expanded) {
                                items(section.mods, key = { m -> "mod:${m.id}" }) { mod ->
                                    renderModRow(
                                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp).animateItem(),
                                        mod,
                                    )
                                }
                            }
                        }
                    } else {
                        items(visible, key = { m -> "mod:${m.id}" }) { mod ->
                            renderModRow(
                                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp).animateItem(),
                                mod,
                            )
                        }
                    }
                }
            }
        }
    }

    if (reorderMode) {
        if (library) {
            val jumpId = jumpDialogId
            if (jumpId != null) {
                val gid = state.groups.groupOf(jumpId)
                val ids = groupDraftIds(gid)
                val idx = ids.indexOf(jumpId)
                if (idx >= 0) {
                    MoveToPositionDialog(
                        modName = byId[jumpId]?.displayName.orEmpty(),
                        currentPos = idx + 1,
                        count = ids.size,
                        inGroup = true,
                        onDismiss = { jumpDialogId = null },
                        onConfirm = { targetPos ->
                            val clamped = targetPos.coerceIn(1, ids.size)
                            val next = ids.toMutableList().apply { add(clamped - 1, removeAt(idx)) }
                            draftGroupOrders = draftGroupOrders + (gid to next)
                            commitGroupDraft(gid, next)
                            jumpDialogId = null
                            highlightId = jumpId
                        },
                    )
                }
            }
        } else {
            val jumpId = jumpDialogId
            val idx = jumpId?.let { id -> draftOrder.indexOf(id) } ?: -1
            if (jumpId != null && idx >= 0) {
                MoveToPositionDialog(
                    modName = byId[jumpId]?.displayName.orEmpty(),
                    currentPos = idx + 1,
                    count = draftOrder.size,
                    onDismiss = { jumpDialogId = null },
                    onConfirm = { targetPos ->
                        val clamped = targetPos.coerceIn(1, draftOrder.size)
                        val next = draftOrder.toMutableList().apply { add(clamped - 1, removeAt(idx)) }
                        draftOrder = next
                        commitDraft(next)
                        jumpDialogId = null
                        highlightId = jumpId
                        // 用户明确跳到了目标序号：直接平滑滚动到该行顶部（上方只有 1 个 hint 项，第 p 位下标即 p）
                        val targetIndex = clamped.coerceAtMost(draftOrder.size)
                        dragScope.launch { listState.animateScrollToItem(targetIndex) }
                    },
                )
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
private fun ReorderModRow(
    mod: ModInfo,
    position: Int,
    highlighted: Boolean,
    onPositionClick: () -> Unit,
    onHandleTop: (Float) -> Unit,
    dragModifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val bg by animateColorAsState(
        targetValue = if (highlighted) colors.primaryContainer else colors.surfaceContainerLow,
        label = "reorderRowHighlight",
    )
    Surface(
        shape = MaterialTheme.shapes.large,
        color = bg,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = onPositionClick,
                shape = RoundedCornerShape(12.dp),
                color = if (highlighted) colors.primary else colors.primaryContainer,
                contentColor = if (highlighted) colors.onPrimary else colors.onPrimaryContainer,
                modifier = Modifier.semantics {
                    contentDescription = "修改 ${mod.displayName} 的位置，当前第 $position 位"
                },
            ) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "$position",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            ModIcon(mod, size = 44)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    mod.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = colors.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    buildString {
                        if (mod.version.isNotBlank()) append("v${mod.version} · ")
                        append(if (mod.prepared) "已转换" else "启动时转换")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(4.dp))
            Box(
                Modifier
                    .size(48.dp)
                    .onGloballyPositioned { onHandleTop(it.boundsInWindow().top) }
                    .then(dragModifier)
                    .semantics { contentDescription = "拖动 ${mod.displayName} 排序" },
                contentAlignment = Alignment.Center,
            ) {
                DragHandleIcon(tint = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun GroupSectionHeader(
    title: String,
    count: Int,
    enabledCount: Int?,
    expanded: Boolean,
    groups: List<ModGroup>,
    showMoveAll: Boolean,
    onMoveAll: (String?) -> Unit,
    onToggleGroupEnabled: ((Boolean) -> Unit)?,
    switchEnabled: Boolean,
    onToggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var moveMenu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().background(colors.background).padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onToggle)
                .padding(start = 2.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = if (expanded) "收起分组" else "展开分组",
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(50),
                color = colors.primaryContainer,
                contentColor = colors.onPrimaryContainer,
            ) {
                Text(
                    if (enabledCount != null) "$enabledCount/$count" else "$count",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                )
            }
        }
        if (showMoveAll) {
            Box {
                TextButton(onClick = { moveMenu = true }) { Text("全部移入…") }
                GroupMenu(
                    expanded = moveMenu,
                    groups = groups,
                    showUngrouped = false,
                    onDismiss = { moveMenu = false },
                    onPick = { gid ->
                        moveMenu = false
                        onMoveAll(gid)
                    },
                )
            }
        }
        if (onToggleGroupEnabled != null && count > 0 && enabledCount != null) {
            CompactSwitch(
                checked = enabledCount == count,
                enabled = switchEnabled,
                onCheckedChange = onToggleGroupEnabled,
            )
        }
    }
}

@Composable
private fun MoveToPositionDialog(
    modName: String,
    currentPos: Int,
    count: Int,
    inGroup: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var pos by remember {
        val s = currentPos.toString()
        mutableStateOf(TextFieldValue(s, selection = TextRange(0, s.length)))
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val target = pos.text.toIntOrNull()?.takeIf { it > 0 }
    val submit = {
        val t = target
        if (t != null) {
            onConfirm(t)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("移到第几位？") },
        text = {
            Column {
                Text(
                    modName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = pos,
                    onValueChange = { v ->
                        val digits = v.text.filter { it.isDigit() }.take(4)
                        pos = TextFieldValue(digits, selection = TextRange(digits.length))
                    },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true,
                    label = { Text("目标位置（1–$count）") },
                    supportingText = {
                        Text(
                            if (inGroup) "当前在组内第 $currentPos 位 · 组内共 $count 个 MOD"
                            else "当前在第 $currentPos 位 · 共 $count 个已启用 MOD",
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    shape = MaterialTheme.shapes.medium,
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { onConfirm(1) },
                        enabled = currentPos != 1,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) { Text("移到最前", maxLines = 1) }
                    FilledTonalButton(
                        onClick = { onConfirm(count) },
                        enabled = currentPos != count,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) { Text("移到末尾", maxLines = 1) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = target != null) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun MissingModsBanner(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = colors.tertiaryContainer,
        contentColor = colors.onTertiaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                "缺少 $count 个 MOD",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            Text("查看", style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Material You 无描边填充筛选胶囊：未选中为柔和表面色，选中为 secondaryContainer + 对勾。 */
@Composable
internal fun DdFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            )
        },
        modifier = modifier,
        shape = RoundedCornerShape(50),
        border = null,
        leadingIcon = if (selected) {
            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
        } else null,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = colors.surfaceContainer,
            labelColor = colors.onSurfaceVariant,
            selectedContainerColor = colors.secondaryContainer,
            selectedLabelColor = colors.onSecondaryContainer,
        ),
    )
}

/** swap_vert 上下双箭头小图标，表示调整顺序。 */
@Composable
private fun SortGlyphIcon(tint: androidx.compose.ui.graphics.Color) {
    androidx.compose.foundation.Canvas(Modifier.size(18.dp)) {
        val u = size.minDimension / 24f
        val sw = 2f * u
        // 左箭头向上
        drawLine(tint, Offset(8f * u, 19f * u), Offset(8f * u, 5f * u), sw)
        drawLine(tint, Offset(4f * u, 9f * u), Offset(8f * u, 5f * u), sw)
        drawLine(tint, Offset(12f * u, 9f * u), Offset(8f * u, 5f * u), sw)
        // 右箭头向下
        drawLine(tint, Offset(16f * u, 5f * u), Offset(16f * u, 19f * u), sw)
        drawLine(tint, Offset(12f * u, 15f * u), Offset(16f * u, 19f * u), sw)
        drawLine(tint, Offset(20f * u, 15f * u), Offset(16f * u, 19f * u), sw)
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
    canReorder: Boolean,
    canReorderEnabled: Boolean,
    onReorder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    val library = onActiveOnly == null
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (library) {
                Text(
                    "已安装 $count",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = colors.onSurface)) {
                            append("已启用 $enabledCount")
                        }
                        withStyle(SpanStyle(color = colors.onSurfaceVariant)) {
                            append(" / $count")
                        }
                    },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            if (canReorder) {
                TextButton(
                    onClick = onReorder,
                    enabled = canReorderEnabled,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    SortGlyphIcon(LocalContentColor.current)
                    Spacer(Modifier.width(4.dp))
                    Text("排序", maxLines = 1)
                }
            }
            if (canSelect) {
                TextButton(onClick = onSelect, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("多选", maxLines = 1)
                }
            }
            if (!library) {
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
        if (!library || groups.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (onActiveOnly != null) {
                    item(key = "filter-active") {
                        DdFilterChip(selected = activeOnly, onClick = onActiveOnly, label = "已启用")
                    }
                }
                if (groups.isNotEmpty()) {
                    item(key = "filter-all") {
                        DdFilterChip(selected = group == null, onClick = { onGroup(null) }, label = "全部")
                    }
                    items(groups, key = { it.id }) { g ->
                        DdFilterChip(
                            selected = group == g.id,
                            onClick = { onGroup(if (group == g.id) null else g.id) },
                            label = g.name,
                        )
                    }
                    item(key = "filter-ungrouped") {
                        val ungrouped = ModGroup("", ModGroups.UNGROUPED)
                        DdFilterChip(
                            selected = group == ungrouped.id,
                            onClick = { onGroup(if (group == ungrouped.id) null else ungrouped.id) },
                            label = ungrouped.name,
                        )
                    }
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
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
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
