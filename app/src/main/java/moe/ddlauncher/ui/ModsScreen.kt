package moe.ddlauncher.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Scale
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.DataPack
import moe.ddlauncher.ModAliases
import moe.ddlauncher.ModGroup
import moe.ddlauncher.ModGroups
import moe.ddlauncher.ModInfo
import moe.ddlauncher.R
import moe.ddlauncher.WeekFailure

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModsApp(
    state: AppViewModel.Ui,
    onGrant: () -> Unit,
    onRefresh: () -> Unit,
    onLaunch: () -> Unit,
    onOpenWorkshop: () -> Unit,
    onOpenSettings: () -> Unit,
    onImportPack: (Uri) -> Unit,
    onCheckPack: () -> Unit,
    onLoadSnapshots: () -> Unit,
    onBackupSaves: () -> Unit,
    onImportSave: (Uri) -> Unit,
    onRestoreSave: (String) -> Unit,
    onDeleteSave: (String) -> Unit,
    weekBackupFailure: WeekFailure? = null,
    onDismissWeekBackupFailure: () -> Unit = {},
    onOpenWeekBackupLogs: () -> Unit = {},
    onExportSave: (String, Uri?) -> Unit,
    exportNote: String?,
    onOpenGameSettings: () -> Unit,
    onOpenSlotMods: (Int) -> Unit,
    onLaunchSlot: (Int) -> Unit,
    slotActions: SlotActions,
    onOpenLibrary: () -> Unit,
) {
    var showSaves by rememberSaveable { mutableStateOf(false) }
    var pendingExportId by rememberSaveable { mutableStateOf<String?>(null) }

    val packPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onImportPack(uri) }

    val savePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onImportSave(uri) }

    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        val id = pendingExportId
        if (id != null && uri != null) onExportSave(id, uri)
        pendingExportId = null
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                    title = { DdTopBarTitle("Darkest 启动器") },
                    actions = {
                        IconButton(onClick = onOpenWorkshop) {
                            Icon(Icons.Filled.ShoppingCart, contentDescription = "创意工坊")
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Filled.Settings, contentDescription = "设置")
                        }
                    },
                )
                LauncherTabs(state = state, library = false, onSwitch = onOpenLibrary)
            }
        },
    ) { inner ->
        PullToRefreshBox(
            isRefreshing = state.loading,
            onRefresh = { if (state.hasAccess) onRefresh() },
            modifier = Modifier.padding(inner).fillMaxSize(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                weekBackupFailure?.let { failure ->
                    item(key = "week_auto_backup_failure") {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                Text(
                                    "第 ${failure.week} 周自动备份失败：${failure.message}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    TextButton(onClick = onOpenWeekBackupLogs) { Text("查看日志") }
                                    TextButton(onClick = onDismissWeekBackupFailure) { Text("关闭") }
                                }
                            }
                        }
                    }
                }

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
                }

                item {
                    GameCard(
                        packInstalled = state.packInstalled,
                        packSize = state.packSize,
                        version = state.gameVersion,
                        busy = state.busy != null,
                        onOpenGameSettings = onOpenGameSettings,
                        onLaunch = onLaunch,
                    )
                }

                if (state.hasAccess) {
                    item {
                        SaveSlotsSection(
                            state = state,
                            actions = slotActions,
                            onOpenSlotMods = onOpenSlotMods,
                            onLaunchSlot = onLaunchSlot,
                            onOpenFullSaveDialog = {
                                onLoadSnapshots()
                                showSaves = true
                            },
                        )
                    }
                }
            }
        }
    }

    if (showSaves && state.hasAccess) {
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
            onExport = { id ->
                pendingExportId = id
                exportPicker.launch(null)
            },
            onExportDefault = { id -> onExportSave(id, null) },
            exportNote = exportNote,
            onDismiss = { showSaves = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LauncherTabs(state: AppViewModel.Ui, library: Boolean, onSwitch: () -> Unit) {
    val selectedIndex = if (library) 1 else 0
    PrimaryTabRow(
        selectedTabIndex = selectedIndex,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        val labels = listOf("存档 ${state.saveSlots.count { it.hasSave }}", "MOD 库 ${state.mods.size}")
        labels.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Tab(
                selected = selected,
                onClick = { if (!selected) onSwitch() },
                selectedContentColor = MaterialTheme.colorScheme.primary,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = { Text(label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium) },
            )
        }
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
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                "准备工作",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            SetupStep(
                index = 1,
                title = "授权 MOD 目录",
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
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Text("已有数据包？检查一次")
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
                    else MaterialTheme.colorScheme.surfaceContainerHighest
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
            style = MaterialTheme.typography.bodyLarge,
            color = if (done) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (done) {
            Text(
                "已完成",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            FilledTonalButton(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) {
                Text(action)
            }
        }
    }
}

@Composable
private fun GameCard(
    packInstalled: Boolean,
    packSize: Long,
    version: String?,
    busy: Boolean,
    onOpenGameSettings: () -> Unit,
    onLaunch: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (LocalConfiguration.current.screenWidthDp >= 360) {
                Image(
                    painter = painterResource(R.mipmap.ic_launcher),
                    contentDescription = null,
                    modifier = Modifier.size(40.dp).clip(MaterialTheme.shapes.medium),
                    contentScale = ContentScale.Crop,
                )
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "Darkest Dungeon",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (!packInstalled) "数据包未导入" else buildString {
                        if (!version.isNullOrBlank()) append("v$version")
                        if (packSize > 0L) {
                            if (isNotEmpty()) append(" · ")
                            append(DataPack.gb(packSize))
                        }
                        if (isEmpty()) append("已导入")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onOpenGameSettings,
                modifier = Modifier.semantics { contentDescription = "游戏设置" },
            ) {
                ToolGlyphIcon(ToolGlyph.Sliders, MaterialTheme.colorScheme.onPrimaryContainer)
            }
            OutlinedButton(
                onClick = onLaunch,
                enabled = packInstalled && !busy,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text("启动到菜单", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** 顶栏搜索条：Material You 的胶囊搜索框，和创意工坊页的搜索条保持一致 */
@Composable
internal fun ModsSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    focusRequester: FocusRequester,
    onClear: () -> Unit,
) {
    val focus = LocalFocusManager.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(50),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.Search,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(
                        "搜索已安装的 MOD",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                IconButton(onClick = onClear) {
                    Icon(
                        Icons.Filled.Clear,
                        contentDescription = "清空",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

internal enum class ToolGlyph { Sliders, Archive, Folder }

/** 手画的一套 24dp 线性图标，避免引入整套 material-icons-extended */
@Composable
internal fun ToolGlyphIcon(kind: ToolGlyph, tint: Color, size: Dp = 20.dp) {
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
internal fun ModRow(
    mod: ModInfo,
    hasUpdate: Boolean,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onClick: () -> Unit,
    onUpdate: () -> Unit,
    modifier: Modifier = Modifier,
    dragModifier: Modifier = Modifier,
    onLongSelect: (() -> Unit)? = null,
    dragging: Boolean = false,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    first: Boolean = false,
    last: Boolean = false,
    /** 在此存档启用列表里的优先级序号（从 1 起；null 不显示） */
    priorityLabel: String? = null,
    /** 非空时展示 MOD 库中的存档使用情况。 */
    libraryUsage: String? = null,
) {
    val emphasized = libraryUsage != null || mod.enabled
    val shape = RoundedCornerShape(
        topStart = if (first) 16.dp else 0.dp,
        topEnd = if (first) 16.dp else 0.dp,
        bottomStart = if (last) 16.dp else 0.dp,
        bottomEnd = if (last) 16.dp else 0.dp,
    )
    val container = when {
        selected -> MaterialTheme.colorScheme.secondaryContainer
        emphasized -> MaterialTheme.colorScheme.surfaceContainer
        else -> MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.5f)
    }
    Column(
        modifier
            .shadow(if (dragging) 10.dp else 0.dp, shape)
            .clip(shape)
            .background(container)
            .then(
                if (dragging) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape)
                else Modifier
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongSelect, onLongClickLabel = "多选")
            .then(dragModifier),
    ) {
        if (!first) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    start = if (selectionMode) 4.dp else 14.dp,
                    end = 6.dp,
                    top = 10.dp,
                    bottom = 10.dp,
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
            ModIcon(mod, size = 46)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        mod.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (emphasized) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (hasUpdate && !selectionMode) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            onClick = onUpdate,
                            enabled = !busy,
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (busy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 1.5.dp,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                } else {
                                    Icon(
                                        Icons.Filled.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    if (busy) "更新中" else "更新",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                val stateText = when {
                    libraryUsage != null -> libraryUsage
                    !mod.enabled -> "未启用"
                    else -> buildString {
                        if (priorityLabel != null) append("优先级 #$priorityLabel · ")
                        append(if (mod.prepared) "已转换" else "待转换")
                    }
                }
                val stateColor = when {
                    libraryUsage != null -> MaterialTheme.colorScheme.primary
                    !mod.enabled -> MaterialTheme.colorScheme.onSurfaceVariant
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
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!selectionMode) {
                Spacer(Modifier.width(4.dp))
                if (libraryUsage != null) {
                    IconButton(onClick = { onToggle(true) }) {
                        Icon(
                            Icons.Filled.Add,
                            contentDescription = "将${mod.displayName}添加到存档",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                } else {
                    CompactSwitch(
                        checked = mod.enabled, onCheckedChange = onToggle,
                        modifier = Modifier.semantics { contentDescription = "启用 ${mod.displayName}" },
                    )
                }
            }
        }
    }
}

/** 列表和详情共用 Coil 的有界缓存，预览图只解码到显示所需尺寸。 */
@Composable
private fun ModIcon(mod: ModInfo, size: Int) {
    val context = LocalContext.current
    val target = with(LocalDensity.current) { (size * 2).dp.roundToPx() }
    val file = mod.iconFile
    val request = remember(context, file, mod.iconVersion, target) {
        if (file == null || file.extension.equals("dds", ignoreCase = true)) null
        else ImageRequest.Builder(context)
            .data(file)
            .memoryCacheKey("mod:${file.absolutePath}:${mod.iconVersion}:$target")
            .size(target)
            .scale(Scale.FIT)
            .build()
    }
    var failed by remember(request) { mutableStateOf(false) }
    val modifier = Modifier.size(size.dp).clip(RoundedCornerShape(10.dp))
    if (request != null && !failed) {
        AsyncImage(
            model = request,
            contentDescription = null,
            modifier = modifier,
            contentScale = ContentScale.Crop,
            onError = { failed = true },
        )
    } else {
        Box(
            modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                mod.displayName.take(1).uppercase(Locale.ROOT),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ModSheet(
    mod: ModInfo,
    groups: List<ModGroup>,
    currentGroup: String,
    onMoveToGroup: (String?) -> Unit,
    onDismiss: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onRename: (String) -> Boolean,
    onDelete: () -> Unit,
    /** 单档模式只允许切换当前存档的启用状态。 */
    forSave: Boolean = false,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmDelete by remember(mod.id, forSave) { mutableStateOf(false) }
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
                ModIcon(mod, size = 56)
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
                            if (isEmpty()) append("本地 MOD")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (forSave) {
                    CompactSwitch(
                        checked = mod.enabled,
                        onCheckedChange = onToggle,
                        modifier = Modifier.semantics { contentDescription = "在此存档启用" },
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            if (!forSave) {
                Button(onClick = { onToggle(true) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("添加到存档")
                }
                GroupPicker(current = currentGroup, groups = groups, onPick = onMoveToGroup)
                OutlinedButton(
                    onClick = { renaming = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Edit, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(7.dp))
                    Text(if (mod.hasCustomName) "修改自定义名称" else "自定义名称")
                }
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
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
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
            if (forSave) {
                InfoLine(
                    "状态",
                    when {
                        !mod.enabled -> "未启用"
                        mod.prepared -> "已转换"
                        else -> "启动时转换"
                    },
                )
            }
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

            if (!forSave) {
                Spacer(Modifier.height(18.dp))
                HorizontalDivider()
                Spacer(Modifier.height(16.dp))
                TextButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Delete, null, Modifier.size(18.dp), tint = dangerColor())
                    Spacer(Modifier.width(6.dp))
                    Text("删除文件", color = dangerColor())
                }
            }
        }
    }

    if (!forSave && confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除 ${mod.displayName}？") },
            text = {
                Text("将永久删除此 MOD 的文件夹和转换备份，影响全部存档，且不可恢复。")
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

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义 MOD 名称") },
        text = {
            Column {
                Text(
                    "自定义名称仅在启动器中显示。",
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
                                "原名：${mod.originalName}（留空恢复原名）"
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
internal fun BusyDialog(text: String) {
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

@Composable
internal fun GroupMenu(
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
internal fun GroupManagerDialog(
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
        AlertDialog(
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
 * 在**一个平面列表**里拖动排序（用于单个存档的优先级列表）。
 * 长按后上下拖动换位；长按不动松手进入多选。
 * [visibleIds] 返回当前可见的已启用 MOD 顺序（key 需为 `"mod:<id>"`），
 * [onReorder] 收到拖动后的新可见 id 列表。
 */
internal fun Modifier.modDragToSort(
    modId: String,
    listState: LazyListState,
    scope: CoroutineScope,
    visibleIds: () -> List<String>,
    modCount: () -> Int,
    onReorder: (List<String>) -> Unit,
    onDragState: (Boolean) -> Unit,
    onCommit: () -> Unit,
    onLongSelect: () -> Unit,
): Modifier = this.pointerInput(modId) {
    var pointerY = 0f
    var moved = 0f
    var speed = 0f
    var dragging = false
    var scrollJob: Job? = null
    val slop = viewConfiguration.touchSlop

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
        val layout = listState.layoutInfo
        val hovered = layout.visibleItemsInfo.firstOrNull { pointerY >= it.offset && pointerY < it.offset + it.size } ?: return
        // MOD 行连续排在末尾。预览重排时动画可能尚未完成，用落点的行号而非旧行的 id。
        val to = hovered.index - (layout.totalItemsCount - modCount())
        val cur = visibleIds()
        val from = cur.indexOf(modId)
        if (from < 0 || to !in cur.indices || from == to) return
        val ids = cur.toMutableList()
        ids.add(to, ids.removeAt(from))
        onReorder(ids)
    }

    val start: (Offset) -> Unit = { offset ->
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "mod:$modId" }
        pointerY = (info?.offset ?: 0) + offset.y
        moved = 0f
        speed = 0f
        dragging = false
        scrollJob?.cancel()
        scrollJob = scope.launch {
            while (isActive) {
                if (dragging && speed != 0f) {
                    listState.scrollBy(speed)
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
        if (!dragging && moved >= slop) {
            dragging = true
            onDragState(true)
        }
        if (dragging) moveToHovered()
    }
    val end: () -> Unit = {
        speed = 0f
        scrollJob?.cancel()
        scrollJob = null
        if (dragging) {
            dragging = false
            onDragState(false)
        }
    }

    detectDragGesturesAfterLongPress(
        onDragStart = start,
        onDragEnd = {
            if (dragging) onCommit() else onLongSelect()
            end()
        },
        onDragCancel = end,
        onDrag = drag,
    )
}

internal fun humanSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0)
    bytes >= 1024L * 1024 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
    bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
