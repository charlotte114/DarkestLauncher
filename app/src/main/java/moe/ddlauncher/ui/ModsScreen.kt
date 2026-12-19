package moe.ddlauncher.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.DataPack
import moe.ddlauncher.Game
import moe.ddlauncher.ModGroup
import moe.ddlauncher.ModAliases
import moe.ddlauncher.ModGroups
import moe.ddlauncher.ModInfo
import moe.ddlauncher.R
import moe.ddlauncher.ModRepo
import moe.ddlauncher.SaveSlots
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ModsApp(
    state: AppViewModel.Ui,
    onGrant: () -> Unit,
    onRefresh: () -> Unit,
    onLaunch: () -> Unit,
    onDismissLaunchError: () -> Unit,
    onToggle: (ModInfo, Boolean) -> Unit,
    onRenameMod: (String, String) -> Boolean,
    onDelete: (ModInfo) -> Unit,
    onDeleteMany: (List<ModInfo>) -> Unit = {},
    onImport: (List<Uri>) -> Unit,
    onImportPack: (Uri) -> Unit,
    onCheckPack: () -> Unit,
    onOpenWorkshop: () -> Unit,
    onOpenSettings: () -> Unit,
    onUpdateMod: (String) -> Unit,
    onToggleAllMods: (Boolean) -> Unit,
    onToggleGroupMods: (String, List<String>) -> Unit = { _, _ -> },
    onLoadSnapshots: () -> Unit,
    onBackupSaves: () -> Unit,
    onImportSave: (Uri) -> Unit,
    onRestoreSave: (String) -> Unit,
    onDeleteSave: (String) -> Unit,
    onWipeSnapshots: () -> Unit,
    onExportSave: (String, Uri?) -> Unit,
    exportNote: String?,
    onLoadModsSnapshots: () -> Unit,
    onBackupMods: () -> Unit,
    onRestoreModsBackup: (String) -> Unit,
    onDeleteModsBackup: (String) -> Unit,
    onOpenGameSettings: () -> Unit,
    onCreateGroup: (String) -> Boolean,
    onRenameGroup: (String, String) -> Boolean,
    onDeleteGroup: (String) -> Unit,
    onMoveGroup: (Int, Int) -> Unit,
    onMoveModsToGroup: (List<String>, String?) -> Unit,
    onReorderGroup: (String?, List<String>) -> Unit,
    onForceSync: () -> Unit = {},
    onDismissSyncReport: () -> Unit = {},
    onSelectSlot: (Int) -> Unit = {},
) {
    var showConflicts by remember { mutableStateOf(false) }
    var detailId by remember { mutableStateOf<String?>(null) }
    var showGroups by remember { mutableStateOf(false) }
    var showSaves by remember { mutableStateOf(false) }
    var showModsBackup by remember { mutableStateOf(false) }
    var pendingExportId by remember { mutableStateOf<String?>(null) }
    // 多选批量删除：先记下要删的 mod，弹确认框确认后才真删
    var pendingDeleteIds by remember { mutableStateOf<List<String>?>(null) }

    // 游戏版本以导入的数据包为准（从包里的清单读出来的），不再用 APK 的 versionName 冒充
    val launcherVer = state.versionName.ifBlank { "启动器" }
    val gameVer = when {
        !state.packInstalled -> "数据包未导入"
        state.gameVersion != null -> "游戏 ${state.gameVersion}"
        else -> "游戏版本未知"
    }

    // 分组列表：折叠状态、拖动中的 mod
    val listState = rememberLazyListState()
    val dragScope = rememberCoroutineScope()
    // 分组折叠状态：组 id → 是否展开。没有记录的组按默认值处理（有分组时默认折叠）
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    var draggingId by remember { mutableStateOf<String?>(null) }
    // 多选：点顶部“多选”进入，点条目勾选，底部条整体移动到某个组
    var selecting by remember { mutableStateOf(false) }
    val selected = remember { mutableStateMapOf<String, Boolean>() }
    // 搜索：顶栏图标展开成输入框，只按已安装 mod 的名称过滤
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val searchFocusRequester = remember { FocusRequester() }

    // 打开搜索时自动聚焦并弹键盘，省一次点击
    LaunchedEffect(searching) {
        if (searching) runCatching { searchFocusRequester.requestFocus() }
    }

    // 返回键先关搜索 / 退出多选，别一键把 App 退了
    BackHandler(enabled = searching) {
        searching = false
        query = ""
    }
    BackHandler(enabled = selecting && !searching) {
        selected.clear()
        selecting = false
    }
    val latestSections = rememberUpdatedState(state.sections)
    val latestReorder = rememberUpdatedState(onReorderGroup)
    val latestMove = rememberUpdatedState(onMoveModsToGroup)

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> onImport(uris) }

    val packPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onImportPack(uri) }

    // 存档 zip：有些 ROM 把 zip 标成 octet-stream，多列几种类型不然选择器里看不到
    val savePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onImportSave(uri) }

    // 导出存档：让用户挑文件夹；取消就当没点（「导出到 Download」按钮不用这个选择器）
    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        pendingExportId?.let { onExportSave(it, uri) }
        pendingExportId = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                title = {
                    if (searching) {
                        // 搜索态：标题换成玻璃搜索条，返回箭头收起搜索
                        ModsSearchField(
                            query = query,
                            onQueryChange = { query = it },
                            focusRequester = searchFocusRequester,
                            onClear = { query = "" },
                        )
                    } else {
                        Column {
                            Text(
                                "Darkest 启动器",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                launcherVer,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (!searching) {
                        IconButton(onClick = {
                            // 进搜索时把多选关掉，两套交互别叠在一起
                            selecting = false
                            selected.clear()
                            searching = true
                        }) {
                            Icon(Icons.Filled.Search, contentDescription = "搜索")
                        }
                        IconButton(onClick = onOpenWorkshop) {
                            Icon(Icons.Filled.ShoppingCart, contentDescription = "创意工坊")
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Filled.Settings, contentDescription = "设置")
                        }
                        IconButton(onClick = onRefresh) {
                            Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (selecting) {
                SelectionBar(
                    count = selected.size,
                    total = state.mods.size,
                    groups = state.groups.groups,
                    onSelectAll = {
                        if (selected.size == state.mods.size) selected.clear()
                        else state.mods.forEach { selected[it.id] = true }
                    },
                    onMove = { gid ->
                        val ids = selected.keys.toList()
                        selected.clear()
                        selecting = false
                        onMoveModsToGroup(ids, gid)
                    },
                    onDelete = {
                        val ids = selected.keys.toList()
                        if (ids.isNotEmpty()) pendingDeleteIds = ids
                    },
                    onCancel = {
                        selected.clear()
                        selecting = false
                    },
                )
            }
        },
    ) { inner ->
        LazyColumn(
            state = listState,
            modifier = Modifier.padding(inner),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            // 块与块的留白由下面的 Spacer 控制，组内 mod 行要紧贴成一张卡
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            if (!state.hasAccess || !state.packInstalled) {
                item {
                    SetupGuideCard(
                        hasAccess = state.hasAccess,
                        packInstalled = state.packInstalled,
                        onGrant = onGrant,
                        onPick = {
                            packPicker.launch(
                                arrayOf("application/vnd.android.package-archive", "application/zip", "application/octet-stream", "*/*")
                            )
                        },
                        onCheck = onCheckPack,
                    )
                }
                item { Spacer(Modifier.height(18.dp)) }
            }

            if (!searching) {
                item {
                    GameCard(
                        packInstalled = state.packInstalled,
                        packSize = state.packSize,
                        version = gameVer,
                        onLaunch = onLaunch,
                    )
                }

                item { Spacer(Modifier.height(16.dp)) }

                item {
                    SlotPickerRow(
                        slots = state.saveSlots,
                        active = state.activeSlot,
                        pending = state.pendingSlotOrder,
                        onSelect = onSelectSlot,
                    )
                }

                item { Spacer(Modifier.height(14.dp)) }

                item {
                    SummaryRow(
                        mods = state.mods,
                        onToggleAll = onToggleAllMods,
                        onForceSync = onForceSync,
                        syncRunning = state.syncRunning,
                        onStartSelecting = {
                            selected.clear()
                            selecting = true
                        },
                        canImport = state.hasAccess,
                        onImport = {
                            picker.launch(
                                arrayOf(
                                    "application/zip",
                                    "application/x-zip-compressed",
                                    "application/octet-stream",
                                    "*/*",
                                )
                            )
                        },
                    )
                }

                if (state.conflicts.isNotEmpty()) {
                    item("conflict-summary") {
                        TextButton(onClick = { showConflicts = true }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "${state.conflicts.size} 个文件被多个 MOD 以不同内容提供（按顺序覆盖）",
                                modifier = Modifier.weight(1f),
                            )
                            Text("查看详情")
                        }
                    }
                }
                if (state.overlaps.assets > 0 || state.overlaps.merged > 0 || state.duplicateTitles.isNotEmpty()) {
                    item("overlap-summary") {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                            if (state.overlaps.assets > 0) {
                                Text(
                                    "${state.overlaps.assets} 个贴图 / 资源按顺序覆盖（正常，排在前面的生效）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (state.overlaps.merged > 0) {
                                Text(
                                    "${state.overlaps.merged} 个汉化 / 布局文件由移植层合并",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (state.duplicateTitles.isNotEmpty()) {
                                Text(
                                    "有 ${state.duplicateTitles.size} 组 MOD 的 Title 相同：游戏只会启用其中一个，建议改名或禁用多余的那个",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.tertiary,
                                )
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }

                item {
                    ToolsRow(
                        onGame = onOpenGameSettings,
                        onSaves = {
                            onLoadSnapshots()
                            showSaves = true
                        },
                        onModsBackup = {
                            onLoadModsSnapshots()
                            showModsBackup = true
                        },
                        onGroups = { showGroups = true },
                    )
                }

                item { Spacer(Modifier.height(10.dp)) }

                if (state.hasAccess && state.mods.isEmpty() && !state.loading) {
                    item {
                        EmptyHint(
                            onImport = {
                                picker.launch(
                                    arrayOf(
                                        "application/zip",
                                        "application/x-zip-compressed",
                                        "application/octet-stream",
                                        "*/*",
                                    )
                                )
                            },
                        )
                    }
                }

            }

            // 搜索：只按名称过滤，过滤后重新分段（空组自动不显示）
            val keyword = query.trim()
            val hit = if (keyword.isEmpty()) emptyList() else
                state.mods.filter { it.displayName.contains(keyword, ignoreCase = true) }
            val sections = if (keyword.isEmpty()) {
                state.sections
            } else {
                state.groups.arrangeForSlot(hit, state.groups.activeSlot)
            }
            if (keyword.isNotEmpty() && hit.isNotEmpty()) {
                item {
                    Text(
                        "找到 ${hit.size} 个 mod",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 6.dp),
                    )
                }
            }
            if (keyword.isNotEmpty() && hit.isEmpty() && state.mods.isNotEmpty()) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(50))
                                .background(glassSurface()),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.Search,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "没有找到「$keyword」",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "只搜索已安装 mod 的名称",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            // 有自定义分组时默认全部折叠，只看组名和条数，点开才展开；
            // 一个分组都没建的时候（只有「未分组」一段）没什么可折叠的，保持展开。
            // 搜索时强制展开，否则搜到了还得一个个点开。
            val defaultOpen = state.groups.groups.isEmpty()
            if (state.mods.isNotEmpty()) sections.forEach { section ->
                val key = section.group?.id.orEmpty()
                val isOpen = if (keyword.isNotEmpty()) true else expanded[key] ?: defaultOpen
                stickyHeader(key = "hdr:$key") {
                    GroupHeader(
                        title = section.group?.name ?: ModGroups.UNGROUPED,
                        count = section.mods.size,
                        expanded = isOpen,
                        ungrouped = section.group == null,
                        groups = state.groups.groups,
                        // 搜索时分组头不可折叠，避免点了没有反应
                        onToggle = { if (keyword.isEmpty()) expanded[key] = !isOpen },
                        onMoveAll = { target -> latestMove.value(section.mods.map { it.id }, target) },
                        onToggleMods = if (keyword.isNotEmpty()) null else {
                            {
                                onToggleGroupMods(
                                    section.group?.name ?: ModGroups.UNGROUPED,
                                    section.mods.map { it.id },
                                )
                            }
                        },
                        enabledCount = section.mods.count { it.enabled },
                    )
                }
                if (isOpen) {
                    itemsIndexed(section.mods, key = { _, m -> "mod:${m.id}" }) { index, mod ->
                        ModRow(
                            mod = mod,
                            hasUpdate = state.updates.containsKey(mod.id),
                            busy = state.updateBusy,
                            dragging = draggingId == mod.id,
                            selectionMode = selecting,
                            selected = selected.containsKey(mod.id),
                            first = index == 0,
                            last = index == section.mods.lastIndex,
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(180),
                                placementSpec = tween(220),
                                fadeOutSpec = tween(120),
                            ).then(
                                if (selecting) {
                                    Modifier
                                } else {
                                    Modifier.modDragToSort(
                                        modId = mod.id,
                                        listState = listState,
                                        scope = dragScope,
                                        sections = { latestSections.value },
                                        onReorder = { group, ids -> latestReorder.value(group, ids) },
                                        onDragState = { on -> draggingId = if (on) mod.id else null },
                                    )
                                },
                            ),
                            onToggle = { onToggle(mod, it) },
                            onClick = {
                                if (selecting) {
                                    if (selected.containsKey(mod.id)) selected.remove(mod.id)
                                    else selected[mod.id] = true
                                } else {
                                    detailId = mod.id
                                }
                            },
                            onUpdate = { onUpdateMod(mod.id) },
                        )
                    }
                }
            }
        }
    }

    val detailMod = state.mods.firstOrNull { it.id == detailId }
    if (detailMod != null) {
        ModSheet(
            mod = detailMod,
            groups = state.groups.groups,
            currentGroup = state.groups.groupOf(detailMod.id),
            onMoveToGroup = { gid -> onMoveModsToGroup(listOf(detailMod.id), gid) },
            onDismiss = { detailId = null },
            onToggle = { onToggle(detailMod, it) },
            onRename = { name -> onRenameMod(detailMod.id, name) },
            onDelete = {
                detailId = null
                onDelete(detailMod)
            },
        )
    }

    if (showGroups) {
        GroupManagerDialog(
            groups = state.groups.groups,
            modCounts = state.mods.groupingBy { state.groups.groupOf(it.id) }.eachCount(),
            ungrouped = state.mods.filter { state.groups.groupOf(it.id).isEmpty() }.map { it.id },
            onCreate = onCreateGroup,
            onRename = onRenameGroup,
            onDelete = onDeleteGroup,
            onMoveGroup = onMoveGroup,
            onMoveAll = onMoveModsToGroup,
            onDismiss = { showGroups = false },
        )
    }

    if (showSaves) {
        SaveDialog(
            snapshots = state.snapshots,
            busy = state.saveBusy,
            onBackup = onBackupSaves,
            onImportSave = {
                savePicker.launch(
                    arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                )
            },
            onRestore = onRestoreSave,
            onDelete = onDeleteSave,
            onWipe = onWipeSnapshots,
            onExport = { id ->
                pendingExportId = id
                exportPicker.launch(null)
            },
            onExportDefault = { id -> onExportSave(id, null) },
            exportNote = exportNote,
            onDismiss = { showSaves = false },
        )
    }

    if (showModsBackup) {
        ModsBackupDialog(
            snapshots = state.modsSnaps,
            busy = state.modsBackupBusy,
            onBackup = onBackupMods,
            onRestore = onRestoreModsBackup,
            onDelete = onDeleteModsBackup,
            onDismiss = { showModsBackup = false },
        )
    }

    pendingDeleteIds?.let { ids ->
        val targets = state.mods.filter { ids.contains(it.id) }
        GlassDialog(
            onDismissRequest = { pendingDeleteIds = null },
            title = { Text("删除 ${targets.size} 个 mod？") },
            text = {
                Text(
                    "会删掉这些 mod 的整个文件夹，以及移植层为它们生成的转换备份（.port-nx-original）。不可恢复。",
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDeleteIds = null
                    selected.clear()
                    selecting = false
                    onDeleteMany(targets)
                }) { Text("删除", color = dangerColor()) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteIds = null }) { Text("取消") }
            },
        )
    }

    state.packProgress?.let { progress ->
        GlassDialog(
            onDismissRequest = {},
            confirmButton = {},
            icon = { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) },
            title = { Text("正在导入数据包") },
            text = {
                Column {
                    Text(progress, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            },
        )
    }

    state.busy?.let { BusyDialog(it) }
    state.launchError?.let { message ->
        GlassDialog(
            onDismissRequest = onDismissLaunchError,
            title = { Text("无法启动游戏") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = onDismissLaunchError) { Text("知道了") } },
        )
    }

    // 只从首页的文件覆盖条目打开；启动不再弹确认框。只渲染可见行，以免大型整合包产生数千个控件。
    if (showConflicts) {
        val conflicts = state.conflicts
        val slot = state.activeSlot
        val dismiss = { showConflicts = false }
        GlassDialog(
            onDismissRequest = dismiss,
            title = { Text("存档 ${slot + 1} · ${conflicts.size} 个文件被多个 MOD 以不同内容提供") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 410.dp)) {
                    item {
                        Text(
                            "这些是数据文件（.json / .darkest）。游戏按下方顺序取第一个 MOD 的版本，后面的被覆盖——" +
                                "顺序稳定，通常可以正常启动，只在两个 MOD 都要依赖该文件时才可能行为异常。" +
                                "贴图和汉化按顺序覆盖属于正常用法，没有列在这里。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    items(conflicts, key = { it.path }) { conflict ->
                        HorizontalDivider(Modifier.padding(vertical = 10.dp))
                        Text(
                            if (conflict.isData) "数据文件被覆盖" else "资源文件被覆盖",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(conflict.path, style = MaterialTheme.typography.bodySmall)
                        Text(
                            conflict.mods.joinToString("  →  "),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = dismiss) { Text("关闭") }
            },
        )
    }

    state.syncReport?.let { report ->
        val itemRegex = remember(report) { Regex("^\\d+\\.\\s+") }
        val lines = remember(report) { report.lines().filter { it.isNotBlank() } }
        val header = remember(report, lines) { lines.filterNot { itemRegex.containsMatchIn(it) } }
        val names = remember(report, lines) {
            lines.mapNotNull { line ->
                itemRegex.find(line)?.let { line.substring(it.value.length) }
            }
        }
        GlassDialog(
            onDismissRequest = onDismissSyncReport,
            title = { Text("Mod 同步结果") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    header.forEachIndexed { i, line ->
                        if (i > 0) Spacer(Modifier.height(6.dp))
                        Text(
                            line,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (line.startsWith("同步失败")) dangerColor()
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (names.isNotEmpty()) {
                        Spacer(Modifier.height(14.dp))
                        names.forEachIndexed { i, name ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    "${i + 1}.",
                                    modifier = Modifier.width(28.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    name,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissSyncReport) { Text("知道了") }
            },
        )
    }
}

@Composable
private fun SetupGuideCard(
    hasAccess: Boolean,
    packInstalled: Boolean,
    onGrant: () -> Unit,
    onPick: () -> Unit,
    onCheck: () -> Unit,
) {
    Card(
        colors = glassCardColors(),
        border = glassCardBorder(),
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                "准备工作",
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 1.4.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            SetupStep(
                index = 1,
                title = "授权 mod 目录",
                done = hasAccess,
                action = "授权",
                onAction = onGrant,
            )
            SetupStep(
                index = 2,
                title = "导入游戏数据包",
                done = packInstalled,
                action = "导入",
                onAction = onPick,
            )
            TextButton(
                onClick = onCheck,
                contentPadding = PaddingValues(horizontal = 0.dp),
            ) {
                Text("已有数据包？检查一次", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun SetupStep(
    index: Int,
    title: String,
    done: Boolean,
    action: String,
    onAction: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(50))
                .background(
                    if (done) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (done) {
                Icon(
                    Icons.Filled.Check,
                    null,
                    Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            } else {
                Text(
                    "$index",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            color = if (done) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (done) {
            Text(
                "已完成",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            TextButton(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 10.dp),
            ) {
                Text(action, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun GameCard(
    packInstalled: Boolean,
    packSize: Long,
    version: String,
    onLaunch: () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val shape = RoundedCornerShape(20.dp)
    // 磨砂玻璃：一块纯色半透明底，不做渐变
    val glassColor = glassSurface()
    val borderColor = glassBorderColor()
    val titleColor = if (dark) MaterialTheme.colorScheme.onSurface else Color(0xFF0A2E2C)
    val subColor = if (dark) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF2F6662)
    val pillBg = if (dark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.62f)

    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(glassColor)
            .border(1.dp, borderColor, shape)
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = painterResource(R.mipmap.ic_launcher),
                contentDescription = null,
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .border(
                        1.dp,
                        if (dark) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.8f),
                        RoundedCornerShape(14.dp),
                    ),
                contentScale = ContentScale.Crop,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Darkest Dungeon",
                    style = MaterialTheme.typography.titleLarge,
                    color = titleColor,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    when {
                        !packInstalled -> "数据包未导入"
                        packSize <= 0L -> "数据包已就绪"
                        else -> "${DataPack.gb(packSize)} · $version"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = subColor,
                )
            }
            if (packInstalled) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(pillBg)
                        .border(
                            1.dp,
                            if (dark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.7f),
                            RoundedCornerShape(50),
                        )
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (dark) Miku else Color(0xFF12A79C)),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "就绪",
                        style = MaterialTheme.typography.labelSmall,
                        color = subColor,
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        Button(
            onClick = onLaunch,
            enabled = packInstalled,
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (dark) Color(0xFF7BEDE3) else Color(0xFF6FE6DA),
                contentColor = Color(0xFF0A423D),
                disabledContainerColor = Color(0xFF6FE6DA).copy(alpha = 0.35f),
                disabledContentColor = Color(0xFF0A423D).copy(alpha = 0.45f),
            ),
            contentPadding = PaddingValues(vertical = 13.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Filled.PlayArrow, null, Modifier.size(20.dp))
            Spacer(Modifier.width(7.dp))
            Text(
                "启动游戏",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/**
 * 存档位选择器。
 *
 * 游戏里每个存档各有一份 mod 启用列表和加载顺序（`profile_N/persist.game.json` 的
 * `applied_ugcs_1_0`），所以要先选「正在给哪个存档排」。
 * 展示成一条等宽分段：三段铺满整行，右侧不留空，也不额外加卡片。
 */
@Composable
private fun SlotPickerRow(
    slots: List<SaveSlots.Slot>,
    active: Int,
    pending: Map<Int, List<String>> = emptyMap(),
    onSelect: (Int) -> Unit,
) {
    if (slots.isEmpty()) return
    val current = slots.firstOrNull { it.index == active }
    val queued = pending[active]
    val primary = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)

    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "存档",
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 1.2.sp,
                color = muted,
            )
            Spacer(Modifier.width(10.dp))
            Row(
                Modifier
                    .weight(1f)
                    .height(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(track)
                    .padding(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                slots.forEachIndexed { i, slot ->
                    val selected = slot.index == active
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(end = if (i != slots.lastIndex) 2.dp else 0.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) primary.copy(alpha = 0.16f) else Color.Transparent)
                            .clickable { onSelect(slot.index) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "%02d".format(slot.index + 1),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) primary
                                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                            )
                            Spacer(Modifier.width(6.dp))
                            Box(
                                Modifier
                                    .size(4.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(
                                        if (!slot.hasSave) MaterialTheme.colorScheme.outlineVariant
                                        else primary.copy(alpha = if (selected) 1f else 0.6f)
                                    ),
                            )
                        }
                    }
                }
            }
        }

        // 选中槽位补一行信息：最后保存时间 + 记下的 mod 数，空槽位单独提示
        val note = when {
            current == null -> null
            !current.hasSave && !queued.isNullOrEmpty() ->
                "已记下 ${queued.size} 个 · 进入存档后写入"
            !current.hasSave -> "未创建存档"
            current.modified > 0 -> buildString {
                append("上次保存 ")
                append(SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(current.modified)))
                if (current.modCount > 0) {
                    append(" · ")
                    append(current.modCount)
                    append(" 个 mod")
                }
            }
            else -> "已有存档"
        }
        if (note != null) {
            Text(
                note,
                style = MaterialTheme.typography.labelSmall,
                color = if (!current!!.hasSave && !queued.isNullOrEmpty())
                    MaterialTheme.colorScheme.tertiary
                else muted.copy(alpha = 0.75f),
                maxLines = 1,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp),
            )
        }
    }
}

/** 顶栏搜索条：玻璃胶囊样式，和创意工坊页的搜索条保持一致 */
@Composable
private fun ModsSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    focusRequester: FocusRequester,
    onClear: () -> Unit,
) {
    val focus = LocalFocusManager.current
    Surface(
        color = glassSurface(),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, glassBorderColor()),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .padding(start = 13.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.Search,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(9.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(
                        "搜索已安装的 mod",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
            }
            if (query.isNotEmpty()) {
                IconButton(onClick = onClear, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.Filled.Clear,
                        contentDescription = "清空",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryRow(
    mods: List<ModInfo>,
    onToggleAll: (Boolean) -> Unit,
    onForceSync: () -> Unit,
    syncRunning: Boolean,
    onStartSelecting: () -> Unit = {},
    canImport: Boolean = false,
    onImport: () -> Unit = {},
) {
    val enabled = mods.count { it.enabled }
    val allOn = mods.isNotEmpty() && enabled == mods.size
    // sizeBytes < 0 表示后台还没统计完
    val pending = mods.any { it.sizeBytes < 0 }
    val toConvert = mods.count { it.enabled && !it.prepared }
    val total = mods.sumOf { if (it.sizeBytes > 0) it.sizeBytes else 0L }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth()) {
        // 第一行：分组标题 + 导入入口 + 全部开关
        Row(
            Modifier.fillMaxWidth().padding(start = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "MOD 列表",
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 1.4.sp,
                color = muted,
            )
            if (canImport && mods.isNotEmpty()) {
                Spacer(Modifier.width(10.dp))
                GlassActionChip("＋ 导入", onClick = onImport, small = true)
            }
            Spacer(Modifier.weight(1f))
            Text(
                "全部",
                style = MaterialTheme.typography.labelSmall,
                color = muted,
            )
            Spacer(Modifier.width(2.dp))
            Switch(checked = allOn, onCheckedChange = onToggleAll)
        }
        Spacer(Modifier.height(4.dp))
        // 第二行：统计 + 多选 / 强制同步
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).padding(start = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "$enabled",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    " / ${mods.size} 启用",
                    style = MaterialTheme.typography.labelMedium,
                    color = muted,
                    maxLines = 1,
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .size(3.dp)
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (pending) "统计中…" else humanSize(total),
                    style = MaterialTheme.typography.labelMedium,
                    color = muted,
                    maxLines = 1,
                )
                if (toConvert > 0) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "$toConvert 待转换",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        maxLines = 1,
                    )
                }
            }
            if (mods.isNotEmpty()) {
                GlassActionChip("多选", onClick = onStartSelecting)
                Spacer(Modifier.width(6.dp))
                GlassActionChip(
                    if (syncRunning) "同步中" else "强制同步",
                    onClick = onForceSync,
                    enabled = !syncRunning,
                )
            }
        }
    }
}

/** 首页的小玻璃胶囊按钮：多选 / 强制同步 / 导入共用一套尺寸 */
@Composable
private fun GlassActionChip(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    small: Boolean = false,
) {
    val accent = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .clip(shape)
            .background(accent.copy(alpha = if (enabled) 0.12f else 0.05f))
            .border(1.dp, accent.copy(alpha = if (enabled) 0.30f else 0.12f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(
                horizontal = if (small) 9.dp else 12.dp,
                vertical = if (small) 3.dp else 7.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = if (small) MaterialTheme.typography.labelSmall
            else MaterialTheme.typography.labelMedium,
            color = if (enabled) accent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            maxLines = 1,
        )
    }
}

@Composable
private fun ToolsRow(
    onGame: () -> Unit,
    onSaves: () -> Unit,
    onModsBackup: () -> Unit,
    onGroups: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val entries = listOf(
        Triple(ToolGlyph.Sliders, "游戏设置", onGame),
        Triple(ToolGlyph.Calendar, "存档备份", onSaves),
        Triple(ToolGlyph.Archive, "MOD 备份", onModsBackup),
        Triple(ToolGlyph.Folder, "分组管理", onGroups),
    )
    Row(
        Modifier
            .fillMaxWidth()
            .height(62.dp)
            .clip(shape)
            .background(glassSurface())
            .border(1.dp, glassBorderColor(), shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        entries.forEachIndexed { i, (glyph, label, action) ->
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable { action() },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                ToolGlyphIcon(glyph, MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(5.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (i != entries.lastIndex) {
                Box(
                    Modifier
                        .width(1.dp)
                        .height(24.dp)
                        .background(glassBorderColor()),
                )
            }
        }
    }
}

private enum class ToolGlyph { Sliders, Calendar, Archive, Folder }

/** 手画的一套 24dp 线性图标，避免引入整套 material-icons-extended */
@Composable
private fun ToolGlyphIcon(kind: ToolGlyph, tint: Color, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val sw = 1.7f * u
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(tint, Offset(x1 * u, y1 * u), Offset(x2 * u, y2 * u), sw, StrokeCap.Round)

        when (kind) {
            ToolGlyph.Sliders -> {
                listOf(7f, 12f, 17f).forEach { y -> line(3f, y, 21f, y) }
                drawCircle(tint, 2f * u, Offset(8.5f * u, 7f * u))
                drawCircle(tint, 2f * u, Offset(15.5f * u, 12f * u))
                drawCircle(tint, 2f * u, Offset(10f * u, 17f * u))
            }
            ToolGlyph.Calendar -> {
                drawRoundRect(
                    tint,
                    topLeft = Offset(3.5f * u, 5.5f * u),
                    size = Size(17f * u, 15f * u),
                    cornerRadius = CornerRadius(2.5f * u, 2.5f * u),
                    style = stroke,
                )
                line(8f, 2.8f, 8f, 6.8f)
                line(16f, 2.8f, 16f, 6.8f)
                line(3.5f, 10.5f, 20.5f, 10.5f)
            }
            ToolGlyph.Archive -> {
                drawRoundRect(
                    tint,
                    topLeft = Offset(3.5f * u, 5.5f * u),
                    size = Size(17f * u, 15f * u),
                    cornerRadius = CornerRadius(2.5f * u, 2.5f * u),
                    style = stroke,
                )
                line(3.5f, 10.5f, 20.5f, 10.5f)
                line(9.5f, 14.5f, 14.5f, 14.5f)
            }
            ToolGlyph.Folder -> {
                val path = Path().apply {
                    moveTo(3.5f * u, 7f * u)
                    lineTo(9.5f * u, 7f * u)
                    lineTo(11.5f * u, 9.5f * u)
                    lineTo(20.5f * u, 9.5f * u)
                    lineTo(20.5f * u, 19f * u)
                    lineTo(3.5f * u, 19f * u)
                    close()
                }
                drawPath(path, tint, style = stroke)
            }
        }
    }
}

@Composable
private fun ModRow(
    mod: ModInfo,
    hasUpdate: Boolean,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onClick: () -> Unit,
    onUpdate: () -> Unit,
    modifier: Modifier = Modifier,
    dragging: Boolean = false,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    first: Boolean = false,
    last: Boolean = false,
) {
    // 一组 mod 共用一张玻璃卡：行本身没有卡片，只在组的首尾切圆角，
    // 行与行之间画一条发丝线。这样 40 多个 mod 也只有几张卡，不是 40 多个框。
    Row(
        modifier
            .glassPanelRow(
                first = first,
                last = last,
                enabled = mod.enabled,
                highlight = dragging || selected,
                elevation = if (dragging) 10.dp else 0.dp,
            )
            .clickable(onClick = onClick)
            .padding(
                start = if (selectionMode) 4.dp else 12.dp,
                end = 6.dp,
                top = 11.dp,
                bottom = 11.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onClick() },
                modifier = Modifier.size(40.dp),
            )
            Spacer(Modifier.width(2.dp))
        }
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModIcon(mod.iconFile, mod.displayName, size = 46)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        mod.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (mod.enabled) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // 可更新：点这个徽标就是更新，行尾只留开关
                    if (hasUpdate && !selectionMode) {
                        Spacer(Modifier.width(6.dp))
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                                .clickable(enabled = !busy, onClick = onUpdate)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (busy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(11.dp),
                                    strokeWidth = 1.5.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Icon(
                                    Icons.Filled.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (busy) "更新中" else "更新",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                val stateText = when {
                    !mod.enabled -> "已禁用"
                    mod.prepared -> "已转换"
                    else -> "待转换"
                }
                val stateColor = when {
                    !mod.enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    mod.prepared -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.tertiary
                }
                Text(
                    buildAnnotatedString {
                        if (mod.version.isNotBlank()) append("v${mod.version} · ")
                        withStyle(SpanStyle(color = stateColor, fontWeight = FontWeight.SemiBold)) {
                            append(stateText)
                        }
                        append(" · ")
                        append(
                            if (mod.fileCount < 0) "统计中…"
                            else humanSize(mod.sizeBytes)
                        )
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!selectionMode) {
                Switch(checked = mod.enabled, onCheckedChange = onToggle)
            }
        }
    }
}

/**
 * 只解码到需要的尺寸：先读图片头拿到宽高，算一个 2 的幂次采样率再真解码。
 * 直接用 decodeFile 读 1024×1024 的预览图，每张要占 4 MB，几十张一起就是几百 MB 的 GC 压力。
 * .dds 是引擎的格式，Android 解不了，直接放弃（省一次无效 IO）。
 */
private fun decodeSampledIcon(file: File, targetPx: Int): ImageBitmap? {
    if (!file.isFile) return null
    if (file.name.endsWith(".dds", ignoreCase = true)) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeFile(file.absolutePath, opts)?.asImageBitmap()
}

@Composable
private fun ModIcon(file: File?, name: String, size: Int = 52) {
    // 图标后台解码 + 按显示尺寸采样。
    // 以前是 remember { BitmapFactory.decodeFile(...) }：在组合阶段同步全尺寸解码，
    // 34 个 mod 一进列表就要在 UI 线程上解几十张大图，首帧直接卡住。
    val density = LocalDensity.current
    val targetPx = with(density) { (size * 2).dp.roundToPx() } // 2 倍留点余量，缩放不糊
    val bitmap by produceState<ImageBitmap?>(
        initialValue = null,
        file?.absolutePath, file?.lastModified(), file?.length(), targetPx,
    ) {
        value = if (file == null) null else withContext(Dispatchers.IO) {
            runCatching { decodeSampledIcon(file, targetPx) }.getOrNull()
        }
    }
    if (bitmap != null) {
        Image(
            bitmap!!,
            contentDescription = null,
            modifier = Modifier.size(size.dp).clip(RoundedCornerShape(10.dp)),
            contentScale = ContentScale.Crop,
        )
    } else {
        Box(
            Modifier
                .size(size.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                name.take(1).uppercase(Locale.ROOT),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ModSheet(
    mod: ModInfo,
    groups: List<ModGroup>,
    currentGroup: String,
    onMoveToGroup: (String?) -> Unit,
    onDismiss: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onRename: (String) -> Boolean,
    onDelete: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmDelete by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ModIcon(mod.iconFile, mod.displayName, 56)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(mod.displayName, style = MaterialTheme.typography.titleLarge)
                    if (mod.hasCustomName) {
                        Text(
                            "原名：${mod.originalName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        buildString {
                            if (mod.version.isNotBlank()) append("v${mod.version}")
                            if (mod.workshopId.isNotBlank()) {
                                if (isNotEmpty()) append(" · ")
                                append("工坊 ID ${mod.workshopId}")
                            }
                            if (isEmpty()) append("本地 mod")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = mod.enabled, onCheckedChange = onToggle)
            }

            Spacer(Modifier.height(10.dp))
            GroupPicker(
                current = currentGroup,
                groups = groups,
                onPick = onMoveToGroup,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { renaming = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Edit, null, Modifier.size(18.dp))
                Spacer(Modifier.width(7.dp))
                Text(if (mod.hasCustomName) "修改自定义名称" else "自定义名称")
            }

            if (mod.tags.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    mod.tags.forEach { tag ->
                        AssistChip(onClick = {}, label = { Text(tag, fontSize = 12.sp) })
                    }
                }
            }

            if (mod.description.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        mod.description,
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            InfoLine("目录", mod.id)
            InfoLine(
                "文件",
                if (mod.fileCount < 0) "统计中…" else "${mod.fileCount} 个 · ${humanSize(mod.sizeBytes)}",
            )
            if (mod.language.isNotBlank()) InfoLine("语言", mod.language)
            InfoLine(
                "状态",
                when {
                    !mod.enabled -> "已禁用"
                    mod.prepared -> "已转换为手机格式"
                    else -> "等游戏启动时自动转换"
                }
            )
            InfoLine("路径", mod.dir.absolutePath)

            if (mod.notes.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                mod.notes.forEach {
                    Text(
                        "· $it",
                        style = MaterialTheme.typography.bodySmall,
                        color = dangerColor(),
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { confirmDelete = true }) {
                    Icon(
                        Icons.Filled.Delete,
                        null,
                        Modifier.size(18.dp),
                        tint = dangerColor(),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("删除", color = dangerColor())
                }
                Button(onClick = { onToggle(!mod.enabled) }, modifier = Modifier.weight(1f)) {
                    Text(if (mod.enabled) "禁用这个 mod" else "启用这个 mod")
                }
            }
        }
    }

    if (confirmDelete) {
        GlassDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除 ${mod.displayName}？") },
            text = {
                Text("会删掉整个 mod 文件夹，以及移植层为它生成的转换备份（.port-nx-original）。不可恢复。")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text("删除", color = dangerColor()) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }

    if (renaming) {
        RenameModDialog(
            mod = mod,
            onDismiss = { renaming = false },
            onSave = { name ->
                if (onRename(name)) renaming = false
            },
        )
    }
}

@Composable
private fun RenameModDialog(
    mod: ModInfo,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    // 一律从空白开始：改名本来就是要换掉原名字，预填原名得先全选/删干净才能改
    var name by remember(mod.id) { mutableStateOf("") }
    val focus = remember { FocusRequester() }

    LaunchedEffect(mod.id) {
        // 弹出来直接把键盘叫起来，光标已经在输入框里，想改什么直接打
        runCatching { focus.requestFocus() }
    }

    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义 mod 名称") },
        text = {
            Column {
                Text(
                    "只改启动器列表里显示的名字，不改文件夹、project.xml 或游戏内名称。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(ModAliases.MAX_LENGTH) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true,
                    label = { Text("新名称") },
                    placeholder = { Text(mod.displayName, maxLines = 1) },
                    supportingText = {
                        Text(
                            if (name.isBlank()) {
                                "原名：${mod.originalName}（留空保存还是原名）"
                            } else {
                                "原名：${mod.originalName}"
                            }
                        )
                    },
                )
                if (mod.hasCustomName) {
                    TextButton(
                        onClick = { onSave("") },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    ) {
                        Text(
                            "恢复原名",
                            style = MaterialTheme.typography.labelMedium,
                            color = dangerColor(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name) }) { Text("保存") }
        },
        dismissButton = {
            // 这里只放一个按钮：AlertDialog 会把 confirmButton / dismissButton 排进同一个
            // FlowRow，塞两个就会在窄屏上挤成两行。「恢复原名」放到上面的输入框下面。
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(46.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun EmptyHint(onImport: () -> Unit) {
    Card(
        colors = glassCardColors(),
        border = glassCardBorder(),
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Filled.Add,
                contentDescription = null,
                modifier = Modifier.size(34.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(10.dp))
            Text("还没有 mod", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(14.dp))
            Button(onClick = onImport, shape = RoundedCornerShape(50)) {
                Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("导入 zip")
            }
        }
    }
}

@Composable
private fun BusyDialog(text: String) {
    GlassDialog(
        onDismissRequest = {},
        confirmButton = {},
        title = { Text("处理中") },
        text = {
            Column {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(14.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        },
        icon = { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) },
    )
}

// ---------------- 分组 ----------------

/**
 * 分组卡片的头部。
 *
 * 整组做成一张卡：头是卡片的顶（带圆角），下面的 mod 是卡片的行。
 * 所以这里要画出「上圆角、下直角」的形状，跟组内的行接得上。
 */
@Composable
private fun GroupHeader(
    title: String,
    count: Int,
    expanded: Boolean,
    ungrouped: Boolean,
    groups: List<ModGroup>,
    onToggle: () -> Unit,
    onMoveAll: (String?) -> Unit,
    /** 一键全开/全关这一组；null 表示不显示（搜索中） */
    onToggleMods: (() -> Unit)? = null,
    /** 这一组里已启用几个，用来决定图标外观 */
    enabledCount: Int = 0,
    /** 卡片形状：折叠时上下都圆角，展开时上圆角下直角 */
    @Suppress("UNUSED_PARAMETER")
    shape2: RoundedCornerShape = RoundedCornerShape(14.dp),
) {
    var menu by remember { mutableStateOf(false) }
    val allOn = count > 0 && enabledCount == count
    val arrow by animateFloatAsState(
        targetValue = if (expanded) 0f else -90f,
        animationSpec = tween(180),
        label = "groupArrow",
    )
    // 吸顶段头需要不透明底挡住滚过来的列表内容；用页面背景色，观感和普通段头一致，不产生色带
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 16.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onToggle() }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起" else "展开",
                    modifier = Modifier.size(18.dp).rotate(arrow),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                        .padding(horizontal = 7.dp, vertical = 1.dp),
                ) {
                    Text(
                        "$count",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (ungrouped && groups.isNotEmpty() && count > 0) {
                Box {
                    TextButton(
                        onClick = { menu = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("全部移入", style = MaterialTheme.typography.labelMedium)
                    }
                    GroupMenu(
                        expanded = menu,
                        groups = groups,
                        showUngrouped = false,
                        onDismiss = { menu = false },
                        onPick = { gid ->
                            menu = false
                            onMoveAll(gid)
                        },
                    )
                }
            }
            // 分组一键开关：自己画的小开关，尺寸跟组名文字一样高，
            // Material 的 Switch 默认太大了（0.8 缩放还是比文字高一倍）。
            if (onToggleMods != null && count > 0) {
                MiniSwitch(
                    checked = allOn,
                    onClick = onToggleMods,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

/**
 * 小号开关：高度跟 `titleSmall` 的文字（约 14sp）齐平。
 *
 * Material3 的 `Switch` 默认 52x32dp，哪怕缩到 0.8 也比旁边的组名高一倍，
 * 在这种一行标题里很突兀。这个自己画：宽高按文字行高来，滑块是个小圆点。
 */
@Composable
private fun MiniSwitch(
    checked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = if (checked) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val knob = if (checked) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.surface
    }
    val height = 18.dp
    val width = 32.dp
    val knobSize = 14.dp
    Row(
        modifier = modifier
            .height(height)
            .width(width)
            .clip(RoundedCornerShape(50))
            .background(track)
            .clickable { onClick() }
            .padding(2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (checked) Arrangement.End else Arrangement.Start,
    ) {
        Box(
            Modifier
                .size(knobSize)
                .clip(RoundedCornerShape(50))
                .background(knob),
        )
    }
}

/** 分组下拉菜单：未分组 + 所有组 */
@Composable
private fun GroupMenu(
    expanded: Boolean,
    groups: List<ModGroup>,
    onDismiss: () -> Unit,
    onPick: (String?) -> Unit,
    showUngrouped: Boolean = true,
) {
    GlassDropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (showUngrouped) {
            DropdownMenuItem(
                text = { Text(ModGroups.UNGROUPED) },
                onClick = { onPick(null) },
            )
        }
        groups.forEach { g ->
            DropdownMenuItem(
                text = { Text(g.name) },
                onClick = { onPick(g.id) },
            )
        }
    }
}

/** 多选模式下贴底的操作条：全选 / 整体移动到某个组 / 批量删除 / 取消 */
@Composable
private fun SelectionBar(
    count: Int,
    total: Int,
    groups: List<ModGroup>,
    onSelectAll: () -> Unit,
    onMove: (String?) -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Surface(
            color = glassSurface(),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, glassBorderColor()),
            shadowElevation = 10.dp,
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("已选 $count", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = onSelectAll,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(
                        if (count == total && total > 0) "取消全选" else "全选",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Box {
                    Button(
                        onClick = { menu = true },
                        enabled = count > 0,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text("移动", style = MaterialTheme.typography.labelMedium)
                    }
                    GroupMenu(
                        expanded = menu,
                        groups = groups,
                        onDismiss = { menu = false },
                        onPick = { gid ->
                            menu = false
                            onMove(gid)
                        },
                    )
                }
                IconButton(onClick = onDelete, enabled = count > 0, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = "删除",
                        modifier = Modifier.size(19.dp),
                        tint = if (count > 0) dangerColor()
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    )
                }
                IconButton(onClick = onCancel, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Filled.Clear,
                        contentDescription = "取消",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** 单个 mod 换组（mod 详情面板里用） */
@Composable
private fun GroupPicker(current: String, groups: List<ModGroup>, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = groups.firstOrNull { it.id == current }?.name ?: ModGroups.UNGROUPED
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "分组",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        Box {
            TextButton(onClick = { open = true }) { Text(label) }
            GroupMenu(
                expanded = open,
                groups = groups,
                onDismiss = { open = false },
                onPick = { gid ->
                    open = false
                    onPick(gid)
                },
            )
        }
    }
}

/** 分组管理：新建 / 改名 / 删除 / 未分组批量迁移 */
@Composable
private fun GroupManagerDialog(
    groups: List<ModGroup>,
    modCounts: Map<String, Int>,
    ungrouped: List<String>,
    onCreate: (String) -> Boolean,
    onRename: (String, String) -> Boolean,
    onDelete: (String) -> Unit,
    onMoveGroup: (Int, Int) -> Unit,
    onMoveAll: (List<String>, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<ModGroup?>(null) }
    var deleteTarget by remember { mutableStateOf<ModGroup?>(null) }
    var moveMenu by remember { mutableStateOf(false) }

    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text("分组管理") },
        text = {
            Column(
                Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = {
                            newName = it
                            error = null
                        },
                        label = { Text("新分组名称") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (onCreate(newName)) {
                                newName = ""
                                error = null
                            } else {
                                error = "名字为空或已经有同名分组"
                            }
                        },
                        enabled = newName.isNotBlank(),
                    ) { Text("创建") }
                }
                error?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = dangerColor(),
                    )
                }
                Spacer(Modifier.height(12.dp))
                if (groups.isEmpty()) {
                    Text(
                        "还没有分组，先建一个，再回列表里把 mod 移进去",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                groups.forEachIndexed { index, g ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            g.name,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${modCounts[g.id] ?: 0} 个",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        IconButton(
                            onClick = { onMoveGroup(index, index - 1) },
                            enabled = index > 0,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Filled.KeyboardArrowUp, "上移", Modifier.size(16.dp))
                        }
                        IconButton(
                            onClick = { onMoveGroup(index, index + 1) },
                            enabled = index < groups.lastIndex,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Filled.KeyboardArrowDown, "下移", Modifier.size(16.dp))
                        }
                        IconButton(onClick = { renaming = g }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Filled.Edit, "重命名", Modifier.size(16.dp))
                        }
                        IconButton(onClick = { deleteTarget = g }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Filled.Delete,
                                "删除分组",
                                Modifier.size(16.dp),
                                tint = dangerColor(),
                            )
                        }
                    }
                }
                if (ungrouped.isNotEmpty() && groups.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "未分组 ${ungrouped.size} 个 mod",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Box {
                            TextButton(onClick = { moveMenu = true }) { Text("全部移入…") }
                            GroupMenu(
                                expanded = moveMenu,
                                groups = groups,
                                showUngrouped = false,
                                onDismiss = { moveMenu = false },
                                onPick = { gid ->
                                    moveMenu = false
                                    onMoveAll(ungrouped, gid)
                                },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )

    renaming?.let { g ->
        NameDialog(
            title = "重命名分组",
            initial = g.name,
            onConfirm = { onRename(g.id, it) },
            onDismiss = { renaming = null },
        )
    }

    deleteTarget?.let { g ->
        GlassDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除分组「${g.name}」？") },
            text = { Text("组里的 mod 不会被删除，只会回到未分组。") },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(g.id)
                    deleteTarget = null
                }) { Text("删除", color = dangerColor()) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun NameDialog(
    title: String,
    initial: String,
    onConfirm: (String) -> Boolean,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    label = { Text("名称") },
                    singleLine = true,
                )
                error?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = dangerColor(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (onConfirm(text)) onDismiss() else error = "名字为空或已经有同名分组"
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/**
 * 本组内拖动排序。手指滑到哪一行，就把被拖的 mod 插到那一行的位置。
 * 长按整行进入拖动；多选由顶部“多选”按钮进入。
 */
private fun Modifier.modDragToSort(
    modId: String,
    listState: LazyListState,
    scope: CoroutineScope,
    sections: () -> List<ModGroups.Section>,
    onReorder: (String?, List<String>) -> Unit,
    onDragState: (Boolean) -> Unit,
): Modifier = this.pointerInput(modId) {
    var pointerY = 0f
    var moved = 0f
    var speed = 0f
    var scrollJob: Job? = null

    // 手指停在上下边缘时持续滚动，速度随离边缘的距离加深
    fun updateEdgeSpeed() {
        val info = listState.layoutInfo
        val edge = 140f
        val maxSpeed = 46f
        speed = when {
            pointerY < info.viewportStartOffset + edge -> {
                val t = ((info.viewportStartOffset + edge - pointerY) / edge).coerceIn(0f, 1f)
                -(10f + t * (maxSpeed - 10f))
            }
            pointerY > info.viewportEndOffset - edge -> {
                val t = ((pointerY - (info.viewportEndOffset - edge)) / edge).coerceIn(0f, 1f)
                10f + t * (maxSpeed - 10f)
            }
            else -> 0f
        }
    }

    fun moveToHovered() {
        val hovered = (listState.layoutInfo.visibleItemsInfo
            .firstOrNull { pointerY >= it.offset && pointerY <= it.offset + it.size }
            ?.key as? String)
            ?.takeIf { it.startsWith("mod:") }
            ?.removePrefix("mod:")
        if (hovered == null || hovered == modId) return
        val section = sections().firstOrNull { s -> s.mods.any { it.id == modId } }
        if (section == null || section.mods.none { it.id == hovered }) return
        val ids = section.mods.map { it.id }.toMutableList()
        val from = ids.indexOf(modId)
        val to = ids.indexOf(hovered)
        if (from >= 0 && to >= 0) {
            ids.add(to, ids.removeAt(from))
            onReorder(section.group?.id, ids)
        }
    }

    val start: (Offset) -> Unit = { offset ->
        // 用整行的中心做基准，手指在行内任何位置按下都不会算偏
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "mod:$modId" }
        pointerY = info?.let { it.offset + it.size / 2f } ?: offset.y
        moved = 0f
        speed = 0f
        onDragState(true)
        scrollJob?.cancel()
        scrollJob = scope.launch {
            while (isActive) {
                if (speed != 0f) {
                    listState.scrollBy(speed)
                    // 滚动后手指下面的行变了，要重新判断插到哪
                    moveToHovered()
                }
                delay(16)
            }
        }
    }
    val drag: (PointerInputChange, Offset) -> Unit = { change, amount ->
        change.consume()
        moved += kotlin.math.abs(amount.x) + kotlin.math.abs(amount.y)
        pointerY += amount.y
        updateEdgeSpeed()
        if (moved >= 8f) moveToHovered()
    }
    val end: () -> Unit = {
        speed = 0f
        scrollJob?.cancel()
        scrollJob = null
        onDragState(false)
    }

    detectDragGesturesAfterLongPress(
        onDragStart = start,
        onDragEnd = end,
        onDragCancel = end,
        onDrag = drag,
    )
}

private fun humanSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0)
    bytes >= 1024L * 1024 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
    bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
