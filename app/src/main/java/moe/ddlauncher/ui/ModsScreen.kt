package moe.ddlauncher.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
    onPreconvertMod: (String) -> Unit = {},
    onPreconvertAll: () -> Unit = {},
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
                    Column {
                        Text(
                            "Darkest 启动器",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "$launcherVer · ${state.mods.size} 个 mod",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenWorkshop) {
                        Icon(Icons.Filled.ShoppingCart, contentDescription = "创意工坊")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "设置")
                    }
                    // 图标分组：工坊/设置是一组，刷新单独隔开
                    Box(
                        Modifier
                            .padding(horizontal = 2.dp)
                            .width(1.dp)
                            .height(18.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                    }
                }
            )
        },
        floatingActionButton = {
            if (state.hasAccess && !selecting) {
                ExtendedFloatingActionButton(
                    onClick = {
                        picker.launch(
                            arrayOf(
                                "application/zip",
                                "application/x-zip-compressed",
                                "application/octet-stream",
                                "*/*",
                            )
                        )
                    },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("导入 zip") },
                )
            }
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
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!state.hasAccess) {
                item { PermissionCard(onGrant) }
            }

            if (!state.packInstalled) {
                item {
                    DataPackMissingCard(
                        onPick = {
                            packPicker.launch(
                                arrayOf("application/vnd.android.package-archive", "application/zip", "application/octet-stream", "*/*")
                            )
                        },
                        onCheck = onCheckPack,
                    )
                }
            }

            item {
                GameCard(
                    packInstalled = state.packInstalled,
                    packSize = state.packSize,
                    version = gameVer,
                    onLaunch = onLaunch,
                )
            }

            item {
                SlotPickerRow(
                    slots = state.saveSlots,
                    active = state.activeSlot,
                    onSelect = onSelectSlot,
                )
            }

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
                    onPreconvertAll = onPreconvertAll,
                    preconvertBusy = state.busy != null,
                )
            }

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

            val sections = state.sections
            // 有自定义分组时默认全部折叠，只看组名和条数，点开才展开；
            // 一个分组都没建的时候（只有「未分组」一段）没什么可折叠的，保持展开。
            val defaultOpen = state.groups.groups.isEmpty()
            if (state.mods.isNotEmpty()) sections.forEach { section ->
                val key = section.group?.id.orEmpty()
                val isOpen = expanded[key] ?: defaultOpen
                stickyHeader(key = "hdr:$key") {
                    GroupHeader(
                        title = section.group?.name ?: ModGroups.UNGROUPED,
                        count = section.mods.size,
                        expanded = isOpen,
                        ungrouped = section.group == null,
                        groups = state.groups.groups,
                        onToggle = { expanded[key] = !isOpen },
                        onMoveAll = { target -> latestMove.value(section.mods.map { it.id }, target) },
                    )
                }
                if (isOpen) {
                    items(section.mods, key = { "mod:${it.id}" }) { mod ->
                        ModRow(
                            mod = mod,
                            hasUpdate = state.updates.containsKey(mod.id),
                            busy = state.updateBusy,
                            dragging = draggingId == mod.id,
                            selectionMode = selecting,
                            selected = selected.containsKey(mod.id),
                            modifier = Modifier.animateItem().then(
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
            onPreconvert = { onPreconvertMod(detailMod.id) },
            preconverting = state.busy != null,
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
        AlertDialog(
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
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteIds = null }) { Text("取消") }
            },
        )
    }

    state.packProgress?.let { progress ->
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            icon = { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) },
            title = { Text("正在导入数据包") },
            text = {
                Column {
                    Text("3.5 GB，大概几分钟，别退出。", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Text(progress, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            },
        )
    }

    state.busy?.let { BusyDialog(it) }

    state.syncReport?.let { text ->
        AlertDialog(
            onDismissRequest = onDismissSyncReport,
            title = { Text("Mod 同步结果") },
            text = {
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(onClick = onDismissSyncReport) { Text("知道了") }
            },
        )
    }
}

@Composable
private fun PermissionCard(onGrant: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Spacer(Modifier.width(8.dp))
                Text(
                    "还差一步：授权访问 mod 目录",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Android 11 以后，mods 目录在 Android/media 下，被系统锁给了游戏本身。" +
                    "启动器需要「所有文件访问」才能读写它。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "授权后如果仍然读不到，去 系统设置 → 应用 → Darkest → 权限 里再确认一次。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.8f),
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = onGrant) { Text("去授权") }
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
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.linearGradient(listOf(HeroTop, HeroMid, HeroBottom))
            )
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
                        HeroAccent.copy(alpha = 0.45f),
                        RoundedCornerShape(14.dp),
                    ),
                contentScale = ContentScale.Crop,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Darkest Dungeon",
                    style = MaterialTheme.typography.titleLarge,
                    color = HeroText,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    when {
                        !packInstalled -> "数据包未导入，点下面导入一次"
                        packSize <= 0L -> "数据包已导入 · 正在统计容量"
                        else -> "数据包 ${DataPack.gb(packSize)} · $version"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = HeroSub,
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // 启动按钮轻微呼吸，视线引导到主操作；数据包没导入时保持静止
        val pulse = rememberInfiniteTransition(label = "launchPulse")
        val breath by pulse.animateFloat(
            initialValue = 1f,
            targetValue = 1.012f,
            animationSpec = infiniteRepeatable(
                animation = tween(1600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "launchScale",
        )
        Button(
            onClick = onLaunch,
            enabled = packInstalled,
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(
                containerColor = HeroAccent,
                contentColor = Color(0xFF04302C),
                disabledContainerColor = HeroAccent.copy(alpha = 0.28f),
                disabledContentColor = Color(0xFF04302C).copy(alpha = 0.55f),
            ),
            contentPadding = PaddingValues(vertical = 13.dp),
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    if (packInstalled) {
                        scaleX = breath
                        scaleY = breath
                    }
                },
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

@Composable
private fun DataPackMissingCard(onPick: () -> Unit, onCheck: () -> Unit) {
    val ctx = LocalContext.current
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(16.dp)) {
            Text(
                "还差游戏数据包",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "这个启动器只带运行时（约 11 MB），游戏本体数据要单独导入一次：选原版的 APK，" +
                    "启动器会把里面 assets/nx 的 3.5 GB 数据抽出来放进自己的数据目录。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "导入后启动器就是个完整的游戏，mods 和存档路径跟官方版完全一样。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onPick, modifier = Modifier.weight(1f)) {
                    Text("导入数据包")
                }
                OutlinedButton(onClick = onCheck, modifier = Modifier.weight(1f)) {
                    Text("检查数据包")
                }
                OutlinedButton(
                    onClick = { openDataPackDownload(ctx) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("下载数据包")
                }
            }
        }
    }
}

/** 浏览器打开游戏 APK 下载页 */
private const val DATA_PACK_DOWNLOAD_URL =
    "https://dl.apkvision.org/darkest-dungeon/Darkest-Dungeon-v2.2.2-APKVISION.apk?v=0b84730f228f4308"

private fun openDataPackDownload(ctx: android.content.Context) {
    runCatching {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(DATA_PACK_DOWNLOAD_URL))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}


/**
 * 存档位选择器。
 *
 * 游戏里每个存档各有一份 mod 启用列表和加载顺序（`profile_N/persist.game.json` 的
 * `applied_ugcs_1_0`），所以这里必须先选「正在给哪个存档排」，下面的列表和拖动排序
 * 只影响这一个位子。
 */
@Composable
private fun SlotPickerRow(
    slots: List<SaveSlots.Slot>,
    active: Int,
    onSelect: (Int) -> Unit,
) {
    if (slots.isEmpty()) return
    Column {
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            slots.forEach { slot ->
                val selected = slot.index == active
                AssistChip(
                    onClick = { onSelect(slot.index) },
                    label = {
                        Text(
                            buildString {
                                append("存档 ${slot.index + 1}")
                                if (!slot.hasSave) append("（空）")
                                else if (slot.modCount >= 0) append(" · ${slot.modCount} 个")
                            },
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                    leadingIcon = if (selected) {
                        { Icon(Icons.Filled.Check, null, Modifier.size(14.dp)) }
                    } else {
                        null
                    },
                )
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
    onStartSelecting: () -> Unit,
    onPreconvertAll: () -> Unit = {},
    preconvertBusy: Boolean = false,
) {
    val enabled = mods.count { it.enabled }
    val allOn = mods.isNotEmpty() && enabled == mods.size
    // sizeBytes < 0 表示后台还没统计完
    val pending = mods.any { it.sizeBytes < 0 }
    val toConvert = mods.count { it.enabled && !it.prepared }
    val total = mods.sumOf { if (it.sizeBytes > 0) it.sizeBytes else 0L }

    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatPill("已启用", "$enabled / ${mods.size}", Modifier.weight(1f))
            StatPill("总体积", if (pending) "统计中" else humanSize(total), Modifier.weight(1f))
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "MOD 列表",
                style = MaterialTheme.typography.labelMedium,
                letterSpacing = 1.2.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            if (toConvert > 0) {
                TextButton(
                    onClick = onPreconvertAll,
                    enabled = !preconvertBusy,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(
                        if (preconvertBusy) "转换中…" else "预转换 $toConvert 个",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
            if (mods.isNotEmpty()) {
                TextButton(
                    onClick = onForceSync,
                    enabled = !syncRunning,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(
                        if (syncRunning) "同步中…" else "强制同步",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                TextButton(
                    onClick = onStartSelecting,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text("多选", style = MaterialTheme.typography.labelMedium)
                }
                TextButton(
                    onClick = { onToggleAll(!allOn) },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(
                        if (allOn) "全部关闭" else "全部开启",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    alert: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val container = if (alert) MaterialTheme.colorScheme.errorContainer
    else MaterialTheme.colorScheme.surfaceVariant
    val content = if (alert) MaterialTheme.colorScheme.onErrorContainer
    else MaterialTheme.colorScheme.onSurface
    val sub = if (alert) content.copy(alpha = 0.75f)
    else MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(container)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(label, style = MaterialTheme.typography.labelSmall, color = sub)
    }
}

/** 游戏设置 / 存档备份 / 分组 / 运行日志 四个入口 */
@Composable
private fun ToolsRow(
    onGame: () -> Unit,
    onSaves: () -> Unit,
    onModsBackup: () -> Unit,
    onGroups: () -> Unit,
) {
    // 运行日志挪到设置页了（那里有启动器/游戏/崩溃诊断三个入口），这里保持一排四个
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ToolButton(Icons.Filled.Build, "游戏设置", onGame, Modifier.weight(1f))
        ToolButton(Icons.Filled.DateRange, "存档备份", onSaves, Modifier.weight(1f))
        ToolButton(Icons.Filled.Done, "Mods备份", onModsBackup, Modifier.weight(1f))
        ToolButton(Icons.Filled.Menu, "分组", onGroups, Modifier.weight(1f))
    }
}

@Composable
private fun ToolButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(vertical = 10.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.height(3.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
) {
    Card(
        onClick = onClick,
        modifier = modifier,
        elevation = CardDefaults.cardElevation(defaultElevation = if (dragging) 10.dp else 0.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
            else if (mod.enabled) MaterialTheme.colorScheme.surface
            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        ),
        border = when {
            dragging -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            selected -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            mod.enabled -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
            else -> null
        },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = if (selectionMode) 2.dp else 10.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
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
                ModIcon(mod.iconFile, mod.displayName)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        mod.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (mod.enabled) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        buildString {
                            if (mod.version.isNotBlank()) append("v${mod.version}")
                            if (mod.workshopId.isNotBlank()) {
                                if (isNotEmpty()) append(" · ")
                                append("工坊 ${mod.workshopId}")
                            }
                            if (isEmpty()) append(mod.id)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val state = when {
                        !mod.enabled -> "已禁用"
                        mod.prepared -> "已转换"
                        else -> "进游戏时转换"
                    }
                    Text(
                        if (mod.fileCount < 0) state
                        else "$state · ${mod.fileCount} 文件 · ${humanSize(mod.sizeBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (!mod.enabled) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        else if (mod.prepared) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.tertiary,
                        maxLines = 1,
                    )
                    if (hasUpdate) {
                        Text(
                            "工坊有新版本",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (hasUpdate && !selectionMode) {
                    TextButton(onClick = onUpdate, enabled = !busy) {
                        Text("更新")
                    }
                }
                if (!selectionMode) {
                    Switch(checked = mod.enabled, onCheckedChange = onToggle)
                }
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
    onPreconvert: () -> Unit = {},
    preconverting: Boolean = false,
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
                    !mod.enabled -> "已禁用（project.xml 已改名，游戏不会加载）"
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
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            // 预转换：在启动器里先转成手机格式，启动游戏时引擎就不用现场转了
            if (mod.enabled && !mod.prepared) {
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onPreconvert,
                    enabled = !preconverting,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (preconverting) "正在转换…" else "现在就转换（不用等进游戏）")
                }
                Text(
                    "也可以不转：点「启动游戏」时启动器会自动转换，游戏本身也会兜底",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
                        tint = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
                Button(onClick = { onToggle(!mod.enabled) }, modifier = Modifier.weight(1f)) {
                    Text(if (mod.enabled) "禁用这个 mod" else "启用这个 mod")
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除 ${mod.displayName}？") },
            text = {
                Text("会删掉整个 mod 文件夹，以及移植层为它生成的转换备份（.port-nx-original）。不可恢复。")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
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

    AlertDialog(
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
                            color = MaterialTheme.colorScheme.error,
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
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
        shape = RoundedCornerShape(18.dp),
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
            Spacer(Modifier.height(6.dp))
            Text(
                "从工坊下载，或把 zip 导进来。解压过的文件夹请先压成 zip。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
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
    AlertDialog(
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

/** 分组段落标题：点一下折叠，未分组那段还能「全部移入」某个组 */
@Composable
private fun GroupHeader(
    title: String,
    count: Int,
    expanded: Boolean,
    ungrouped: Boolean,
    groups: List<ModGroup>,
    onToggle: () -> Unit,
    onMoveAll: (String?) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    // 吸顶段头需要不透明底挡住滚过来的列表内容；用页面背景色，观感和普通段头一致，不产生色带
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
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
                    if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowRight,
                    contentDescription = if (expanded) "收起" else "展开",
                    modifier = Modifier.size(18.dp),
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
        }
        if (ungrouped && groups.isEmpty() && count > 0) {
            Text(
                "想分类的话，先点上排「分组」建一个组，再把它们移进去",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 22.dp, bottom = 2.dp),
            )
        }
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
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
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
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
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
                    Text("移动到", style = MaterialTheme.typography.labelMedium)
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
            TextButton(
                onClick = onDelete,
                enabled = count > 0,
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Text(
                    "删除",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (count > 0) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = onCancel,
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Text("取消", style = MaterialTheme.typography.labelMedium)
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

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("分组管理") },
        text = {
            Column(
                Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    "分组只是启动器里的分类，不会动 mods 里的文件夹，游戏照旧读取。" +
                        "列表里长按某个 mod 可以拖动排序，点“多选”可批量移动。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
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
                        color = MaterialTheme.colorScheme.error,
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
                                tint = MaterialTheme.colorScheme.error,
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
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除分组「${g.name}」？") },
            text = { Text("组里的 mod 不会被删除，只会回到未分组。") },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(g.id)
                    deleteTarget = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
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
    AlertDialog(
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
                        color = MaterialTheme.colorScheme.error,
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
