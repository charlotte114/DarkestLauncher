package moe.ddlauncher.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.DataPack
import moe.ddlauncher.ModGroup
import moe.ddlauncher.WorkshopCatalog
import moe.ddlauncher.WorkshopRepo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkshopScreen(
    state: AppViewModel.WorkshopState,
    onQueryChange: (String) -> Unit,
    onOpen: (WorkshopCatalog.Entry) -> Unit,
    onLookup: () -> Unit,
    onSetSort: (WorkshopCatalog.Sort) -> Unit,
    onSetTimeWindow: (WorkshopCatalog.TimeWindow) -> Unit,
    onSetTag: (String?) -> Unit,
    onSetCollection: (String?) -> Unit,
    onLoadMore: () -> Unit,
    onOnlineSearch: () -> Unit,
    onSubmitQuery: () -> Unit,
    onClearQuery: () -> Unit,
    onResetSource: () -> Unit,
    onDownload: () -> Unit,
    onCloseDetail: () -> Unit,
    onShowSettings: (Boolean) -> Unit,
    onSaveKey: (String) -> Unit,
    onShowLogin: () -> Unit,
    onMySubs: () -> Unit,
    onToggleSubscribe: (Long, String, Boolean) -> Unit,
    onLogout: () -> Unit,
    onSetChunks: (Int) -> Unit,
    onSelfCheck: () -> Unit,
    onCloseSelfCheck: () -> Unit,
    onCancelDownload: () -> Unit,
    updates: Map<String, Long>,
    updateBusy: Boolean,
    updateStatus: String?,
    onCheckUpdates: () -> Unit,
    onUpdateAll: () -> Unit,
    onBack: () -> Unit,
    groups: List<ModGroup> = emptyList(),
    downloadGroup: String? = null,
    onSetDownloadGroup: (String?) -> Unit = {},
    onCreateGroup: (String) -> Boolean = { false },
    initialScrollIndex: Int = 0,
    initialScrollOffset: Int = 0,
    onSaveScroll: (Int, Int) -> Unit = { _, _ -> },
) {
    var keyDraft by remember { mutableStateOf(state.apiKey) }
    // 放在详情切换之外，返回列表时不丢滚动位置
    val browseListState = rememberLazyListState(initialScrollIndex, initialScrollOffset)

    androidx.compose.runtime.DisposableEffect(browseListState) {
        onDispose {
            onSaveScroll(
                browseListState.firstVisibleItemIndex,
                browseListState.firstVisibleItemScrollOffset,
            )
        }
    }

    LaunchedEffect(state.showSettings) {
        if (state.showSettings) keyDraft = state.apiKey
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                title = {
                    Column {
                        Text(
                            if (state.item != null) "工坊详情" else "创意工坊",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            when {
                                state.item != null -> "Steam Workshop"
                                state.showSubs -> "我的订阅"
                                state.onlineSource -> "在线搜索"
                                else -> "内置目录 · ${state.total} 个 Mod"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (state.item != null) onCloseDetail() else onBack() }) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (state.item == null) {
                        TextButton(onClick = onMySubs) {
                            Text(
                                when {
                                    !state.loggedIn -> "订阅"
                                    state.subsLoading -> "读取中…"
                                    else -> "我的订阅"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (state.showSubs) FontWeight.Bold else null,
                                color = if (state.showSubs) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = onResetSource) {
                            Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                        }
                        if (!state.loggedIn) {
                            TextButton(onClick = onShowLogin) {
                                Text("登录", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        IconButton(onClick = { onShowSettings(true) }) {
                            Icon(Icons.Filled.Settings, contentDescription = "设置 API Key")
                        }
                    }
                },
            )
        },
    ) { inner ->
        Box(Modifier.padding(inner).fillMaxSize()) {
            if (state.item != null) {
                DetailPane(
                    state = state,
                    onDownload = onDownload,
                    onToggleSubscribe = onToggleSubscribe,
                    onShowLogin = onShowLogin,
                    onCancelDownload = onCancelDownload,
                    groups = groups,
                    downloadGroup = downloadGroup,
                    onSetDownloadGroup = onSetDownloadGroup,
                    onCreateGroup = onCreateGroup,
                )
            } else {
                BrowsePane(
                    state = state,
                    listState = browseListState,
                    onQueryChange = onQueryChange,
                    onOpen = onOpen,
                    onLookup = onLookup,
                    onSetSort = onSetSort,
                    onSetTimeWindow = onSetTimeWindow,
                    onSetTag = onSetTag,
                    onSetCollection = onSetCollection,
                    onLoadMore = onLoadMore,
                    onOnlineSearch = onOnlineSearch,
                    onSubmitQuery = onSubmitQuery,
                    onClearQuery = onClearQuery,
                    onResetSource = onResetSource,
                    onShowLogin = onShowLogin,
                    updates = updates,
                    updateBusy = updateBusy,
                    updateStatus = updateStatus,
                    onCheckUpdates = onCheckUpdates,
                    onUpdateAll = onUpdateAll,
                )
            }
        }
    }

    if (state.showSettings) {
        GlassDialog(
            onDismissRequest = { onShowSettings(false) },
            title = { Text("Steam Web API Key") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("API Key") },
                        placeholder = { Text("32 位十六进制") },
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "怎么拿：在能打开 Steam 社区的网络上访问 steamcommunity.com/dev/apikey，" +
                            "域名随便填（例如 localhost），提交后复制那串 Key。一次填写，长期有效。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.loggedIn) {
                        Spacer(Modifier.height(16.dp))
                        Text(
                            "已登录 Steam：${state.accountName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(6.dp))
                        TextButton(
                            onClick = {
                                onLogout()
                                onShowSettings(false)
                            },
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Text(
                                "退出登录（删除本地 token）",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    Text("并发下载线程", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(2, 4, 6, 8).forEach { n ->
                            FilterChip(
                                selected = state.chunkConcurrency == n,
                                onClick = { onSetChunks(n) },
                                label = { Text("$n") },
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    OutlinedButton(
                        onClick = onSelfCheck,
                        enabled = !state.selfCheckBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (state.selfCheckBusy) "自检中…" else "工坊自检")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onSaveKey(keyDraft) }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { onShowSettings(false) }) { Text("取消") }
            },
        )
    }

    state.selfCheck?.let { lines ->
        GlassDialog(
            onDismissRequest = onCloseSelfCheck,
            title = { Text("工坊自检") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    lines.forEach { line ->
                        Text(
                            line,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.padding(vertical = 3.dp),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = onCloseSelfCheck) { Text("关闭") } },
        )
    }
}

@Composable
private fun BrowsePane(
    state: AppViewModel.WorkshopState,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onQueryChange: (String) -> Unit,
    onOpen: (WorkshopCatalog.Entry) -> Unit,
    onLookup: () -> Unit,
    onSetSort: (WorkshopCatalog.Sort) -> Unit,
    onSetTimeWindow: (WorkshopCatalog.TimeWindow) -> Unit,
    onSetTag: (String?) -> Unit,
    onSetCollection: (String?) -> Unit,
    onLoadMore: () -> Unit,
    onOnlineSearch: () -> Unit,
    onSubmitQuery: () -> Unit,
    onClearQuery: () -> Unit,
    onResetSource: () -> Unit,
    onShowLogin: () -> Unit,
    updates: Map<String, Long>,
    updateBusy: Boolean,
    updateStatus: String?,
    onCheckUpdates: () -> Unit,
    onUpdateAll: () -> Unit,
) {
    // 滚到底附近才自动翻页。
    // - 打字只改 queryDraft，不动 results，不会连锁触发请求；
    // - 这里只以「可见项下标变化」为准（也就是用户真的滚了），
    //   不要把 results.size 当 key，否则每加载一页效果就重启一次，会自己连翻到底。
    val latestState = rememberUpdatedState(state)
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last ->
                val s = latestState.value
                if (s.loadingList || s.onlineLoadingMore) return@collect
                val loaded = s.results.size
                val moreOnline = s.onlineSource && s.visible >= loaded && loaded < s.onlineTotal
                val moreLocal = !s.onlineSource && s.visible < s.total
                if (last >= loaded - 3 && (moreOnline || moreLocal)) onLoadMore()
            }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        item {
            WorkshopSearchBar(
                value = state.queryDraft,
                onValueChange = onQueryChange,
                onSubmit = onSubmitQuery,
                onClear = onClearQuery,
                onLookup = onLookup,
                looking = state.looking,
                loading = state.loadingList,
            )
        }

        item { Spacer(Modifier.height(10.dp)) }

        item {
            InstalledUpdateCard(
                updates = updates,
                busy = updateBusy,
                status = updateStatus,
                onCheck = onCheckUpdates,
                onUpdateAll = onUpdateAll,
            )
        }

        item { Spacer(Modifier.height(10.dp)) }

        item {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterMenuPill(
                    label = "排序 · ${state.sort.label}",
                    options = WorkshopCatalog.Sort.entries.toList(),
                    optionLabel = { it.label },
                    selected = state.sort,
                    onSelect = onSetSort,
                )
                AnimatedVisibility(
                    visible = state.sort.supportsTimeWindow,
                    enter = fadeIn(tween(150)) + expandHorizontally(tween(160), expandFrom = Alignment.Start),
                    exit = fadeOut(tween(100)) + shrinkHorizontally(tween(140), shrinkTowards = Alignment.Start),
                ) {
                    FilterMenuPill(
                        label = "时间 · ${state.timeWindow.label}",
                        options = WorkshopCatalog.TimeWindow.entries.toList(),
                        optionLabel = { it.label },
                        selected = state.timeWindow,
                        onSelect = onSetTimeWindow,
                    )
                }
            }
        }

        item {
            Row(
                Modifier.padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    when {
                        state.showSubs -> "我的订阅 ${state.total} 个"
                        state.onlineSource && state.onlineTotal > 0 ->
                            "匹配 ${state.total} 个 · 已加载 ${state.results.size}/${state.onlineTotal}"
                        state.query.isBlank() && state.tag == null -> "共 ${state.total} 个 mod"
                        else -> "匹配 ${state.total} 个"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (state.loadingList) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                // 匿名也能搜（CM / 网页兜底），所以这里不再挂「需登录」
                TextButton(onClick = onOnlineSearch, enabled = !state.loadingList) {
                    Text(
                        if (state.loadingList) "搜索中…" else "搜索整个工坊",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }

        if (state.status.isNotBlank()) {
            item {
                Text(
                    state.status,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
        }

        state.error?.let { err ->
            item {
                Surface(
                    modifier = Modifier.padding(top = 10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        err,
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }

        if (state.shown.isNotEmpty()) {
            item { Spacer(Modifier.height(10.dp)) }
        }
        itemsIndexed(state.shown, key = { _, e -> e.id }) { index, entry ->
            ModCard(
                entry = entry,
                installedAt = state.installed[entry.id],
                first = index == 0,
                last = index == state.shown.lastIndex,
                onClick = { onOpen(entry) },
            )
        }

        if (state.onlineSource && state.visible < state.results.size) {
            item {
                TextButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) {
                    Text("再显示 36 个（还有 ${state.results.size - state.visible}）")
                }
            }
        } else if (state.onlineSource && state.results.size < state.onlineTotal) {
            item {
                if (state.onlineLoadingMore || state.loadingList) {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        LinearProgressIndicator(Modifier.width(120.dp))
                    }
                } else {
                    TextButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) {
                        Text("加载下一页（已 ${state.results.size} / 共 ${state.onlineTotal}）")
                    }
                }
            }
        } else if (!state.onlineSource && state.visible < state.total) {
            item {
                TextButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) {
                    Text("再显示 36 个（还有 ${state.total - state.visible}）")
                }
            }
        }

        if (state.total == 0 && state.error == null && !state.loadingList && state.query.isNotBlank()) {
            item {
                Text(
                    "没有匹配的条目。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 工坊搜索条：一块玻璃底，比默认输入框矮一截 */
@Composable
private fun WorkshopSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    onLookup: () -> Unit,
    looking: Boolean,
    loading: Boolean,
) {
    val focus = LocalFocusManager.current
    val isId = WorkshopRepo.parseId(value) != null
    var focused by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (focused) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
        else glassBorderColor(),
        animationSpec = tween(160),
        label = "searchBorder",
    )
    val submit: () -> Unit = {
        focus.clearFocus()
        if (isId) onLookup() else onSubmit()
    }
    Surface(
        color = glassSurface(),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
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
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Text(
                        "搜标题 / 标签，或粘贴工坊链接",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            AnimatedVisibility(
                visible = value.isNotEmpty(),
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(100)),
            ) {
                IconButton(onClick = onClear, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "清空",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextButton(
                onClick = submit,
                enabled = if (isId) !looking else !loading,
                contentPadding = PaddingValues(horizontal = 10.dp),
            ) {
                Text(
                    when {
                        isId && looking -> "…"
                        isId -> "打开"
                        loading -> "…"
                        else -> "搜索"
                    },
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

/** 排序 / 时间窗用的下拉胶囊，替代一整排 chip */
@Composable
private fun <T> FilterMenuPill(
    label: String,
    options: List<T>,
    optionLabel: (T) -> String,
    selected: T,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    Box {
        Row(
            Modifier
                .clip(shape)
                .background(glassSurface())
                .border(1.dp, glassBorderColor(), shape)
                .clickable { open = true }
                .padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(3.dp))
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            optionLabel(option),
                            color = if (option == selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    onClick = {
                        open = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

/** 小圆角徽章：详情的元信息、列表的「可更新」共用 */
@Composable
private fun UpdateBadge(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
        shape = RoundedCornerShape(50),
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun MetaPill(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
        shape = RoundedCornerShape(50),
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun ModCard(
    entry: WorkshopCatalog.Entry,
    installedAt: Long?,
    first: Boolean,
    last: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .glassPanelRow(first = first, last = last)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(50.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (entry.preview.isNotBlank()) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(thumb(entry.preview))
                        .crossfade(220)
                        .build(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                buildString {
                    append("订阅 ${entry.subs}")
                    if (entry.size > 0) append(" · ${DataPack.gb(entry.size)}")
                    if (entry.updated > 0) append(" · ${date(entry.updated)}")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (installedAt != null) {
            Spacer(Modifier.width(8.dp))
            if (entry.updated > installedAt) {
                UpdateBadge("可更新")
            } else {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = "已安装",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Icon(
            Icons.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        )
    }
}

/** 已安装 mod 的更新检查：从主界面搬过来的，放在工坊页更顺手 */
@Composable
private fun InstalledUpdateCard(
    updates: Map<String, Long>,
    busy: Boolean,
    status: String?,
    onCheck: () -> Unit,
    onUpdateAll: () -> Unit,
) {
    Surface(
        color = glassSurface(),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, glassBorderColor()),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    busy -> status ?: "处理中…"
                    updates.isNotEmpty() -> "${updates.size} 个 Mod 可更新"
                    else -> "检查 Mod 更新"
                },
                style = MaterialTheme.typography.labelLarge,
                color = if (updates.isNotEmpty()) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (updates.isNotEmpty()) {
                TextButton(onClick = onUpdateAll, enabled = !busy) {
                    Text("全部更新", style = MaterialTheme.typography.labelMedium)
                }
            }
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !busy, onClick = onCheck),
                contentAlignment = Alignment.Center,
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = "检查更新",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailPane(
    state: AppViewModel.WorkshopState,
    onDownload: () -> Unit,
    onToggleSubscribe: (Long, String, Boolean) -> Unit,
    onShowLogin: () -> Unit,
    onCancelDownload: () -> Unit,
    groups: List<ModGroup>,
    downloadGroup: String?,
    onSetDownloadGroup: (String?) -> Unit,
    onCreateGroup: (String) -> Boolean,
) {
    val item = state.item ?: return
    var groupMenu by remember { mutableStateOf(false) }
    var newGroupOpen by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf("") }
    var newGroupError by remember { mutableStateOf<String?>(null) }
    val currentGroupName = groups.firstOrNull { it.id == downloadGroup }?.name ?: "未分组"
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = glassCardColors(),
                border = glassCardBorder(),
            ) {
                Column {
                    if (item.previewUrl.isNotBlank()) {
                        AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current)
                                .data(item.previewUrl)
                                .crossfade(220)
                                .build(),
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(190.dp)
                                .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    Column(Modifier.padding(16.dp)) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            MetaPill(DataPack.gb(item.sizeBytes))
                            MetaPill("订阅 ${item.subscriptions}")
                            if (item.updated > 0) MetaPill("更新 ${date(item.updated)}")
                        }
                        if (item.tags.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                item.tags.joinToString(" · ") { WorkshopCatalog.tagLabel(it) },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        val installedAt = state.installed[item.id]
                        if (installedAt != null) {
                            Spacer(Modifier.height(8.dp))
                            if (item.updated > installedAt) {
                                UpdateBadge("已安装 · 工坊有更新")
                            } else {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        "已安装",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                        if (item.description.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                item.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "下载到",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.weight(1f))
                            Box {
                                TextButton(
                                    onClick = { groupMenu = true },
                                    contentPadding = PaddingValues(horizontal = 10.dp),
                                ) {
                                    Text(
                                        currentGroupName,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        Icons.Filled.KeyboardArrowDown,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                DropdownMenu(
                                    expanded = groupMenu,
                                    onDismissRequest = { groupMenu = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("未分组") },
                                        onClick = {
                                            groupMenu = false
                                            onSetDownloadGroup(null)
                                        },
                                    )
                                    groups.forEach { g ->
                                        DropdownMenuItem(
                                            text = { Text(g.name) },
                                            onClick = {
                                                groupMenu = false
                                                onSetDownloadGroup(g.id)
                                            },
                                        )
                                    }
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text("＋ 新建分组…") },
                                        onClick = {
                                            groupMenu = false
                                            newGroupName = ""
                                            newGroupError = null
                                            newGroupOpen = true
                                        },
                                    )
                                }
                            }
                        }
                        Button(
                            onClick = onDownload,
                            enabled = !state.downloading && !state.looking,
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                        ) {
                            Text(
                                when {
                                    state.downloading -> state.status.ifBlank { "处理中…" }
                                    state.installed.containsKey(item.id) -> "重新下载并覆盖安装"
                                    else -> "下载并安装到 mods"
                                },
                            )
                        }
                        val subscribed = state.subscriptions.any { it.id == item.id }
                        val subBusy = state.subscribing.contains(item.id)
                        Spacer(Modifier.height(8.dp))
                        TextButton(
                            onClick = {
                                if (!state.loggedIn) onShowLogin()
                                else onToggleSubscribe(item.id, item.title, !subscribed)
                            },
                            enabled = !subBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                if (subscribed) Icons.Filled.Check else Icons.Filled.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                when {
                                    subBusy -> "处理中…"
                                    subscribed -> "已订阅（点此取消）"
                                    state.loggedIn -> "订阅到 Steam 账号"
                                    else -> "登录后订阅到 Steam"
                                },
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }

        if (state.downloading || state.progress != null) {
            item {
                DownloadCard(
                    status = state.status,
                    detail = state.detail,
                    progress = state.progress,
                    downloading = state.downloading,
                    onCancel = onCancelDownload,
                )
            }
        }

        state.error?.let { err ->
            item {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(12.dp)) {
                    Text(
                        err,
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }

    }

    if (newGroupOpen) {
        GlassDialog(
            onDismissRequest = { newGroupOpen = false },
            title = { Text("新建分组") },
            text = {
                Column {
                    OutlinedTextField(
                        value = newGroupName,
                        onValueChange = {
                            newGroupName = it
                            newGroupError = null
                        },
                        label = { Text("分组名称") },
                        singleLine = true,
                    )
                    newGroupError?.let {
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
                TextButton(
                    onClick = {
                        val group = newGroupName.trim()
                        if (group.isBlank()) {
                            newGroupError = "名字不能为空"
                        } else if (!onCreateGroup(group)) {
                            newGroupError = "已经有同名分组"
                        } else {
                            newGroupOpen = false
                        }
                    },
                ) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { newGroupOpen = false }) { Text("取消") }
            },
        )
    }
}

/** 缩略图：索要 256 宽的小图，别把原图拉进内存 */
private fun thumb(url: String): String {
    if (url.isBlank()) return url
    val sep = if (url.contains('?')) "&" else "?"
    return "$url${sep}impolicy=Letterbox&imw=256"
}

private fun date(epochSeconds: Long): String =
    if (epochSeconds <= 0) "—"
    else SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(epochSeconds * 1000))

/** 下载进度卡：只显示「到哪了」，不刷文件名 */
@Composable
private fun DownloadCard(
    status: String,
    detail: String,
    progress: Float?,
    downloading: Boolean,
    onCancel: () -> Unit,
) {
    val bar = MaterialTheme.colorScheme.primary
    val pill = RoundedCornerShape(50)
    val shown by animateFloatAsState(
        targetValue = (progress ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(420),
        label = "dlProgress",
    )

    Surface(
        color = glassSurface(),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, glassBorderColor()),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (downloading) {
                    CircularProgressIndicator(
                        Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        status.ifBlank { if (downloading) "下载中" else "已完成" },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (detail.isNotBlank()) {
                        Text(
                            detail,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                progress?.let {
                    Text(
                        "${(it * 100).toInt()}%",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            BoxWithConstraints(
                Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(pill)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                if (progress == null) {
                    // 还不知道总大小：一小段胶囊来回滑
                    val transition = rememberInfiniteTransition(label = "dl")
                    val phase by transition.animateFloat(
                        initialValue = 0f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1200, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart,
                        ),
                        label = "phase",
                    )
                    Box(
                        Modifier
                            .width(maxWidth * 0.3f)
                            .fillMaxHeight()
                            .offset(x = maxWidth * 0.7f * phase)
                            .clip(pill)
                            .background(bar),
                    )
                } else {
                    Box(
                        Modifier
                            .fillMaxWidth(shown)
                            .fillMaxHeight()
                            .clip(pill)
                            .background(bar),
                    )
                }
            }

            if (downloading) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = onCancel,
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Text(
                            "取消下载",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
