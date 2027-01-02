package moe.ddlauncher.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

/** 创意工坊顶栏 slogan 候选池：目前只有一句时固定显示该句；补充候选句后每次进入自动随机抽取。 */
private val WorkshopSlogans = listOf(
    "集众人之智，铸手中利器。",
)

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
    onBack: (() -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {},
    groups: List<ModGroup> = emptyList(),
    downloadGroup: String? = null,
    onSetDownloadGroup: (String?) -> Unit = {},
    onCreateGroup: (String) -> Boolean = { false },
    initialScrollIndex: Int = 0,
    initialScrollOffset: Int = 0,
    onSaveScroll: (Int, Int) -> Unit = { _, _ -> },
) {
    var keyDraft by remember { mutableStateOf(state.apiKey) }
    val workshopSlogan = remember { WorkshopSlogans.random() }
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

    DdScaffold(
        title = if (state.item != null) "工坊详情" else "创意工坊",
        onBack = if (state.item != null) ({ onCloseDetail() }) else onBack,
        slogan = if (state.item == null) workshopSlogan else null,
        bottomBar = { if (state.item == null) bottomBar() },
        actions = {
            if (state.item == null) {
                // 顶栏图标最多三个：我的订阅 / Steam 账号 / 更多（刷新、工坊设置）
                IconButton(onClick = onMySubs) {
                    Icon(
                        Icons.AutoMirrored.Filled.List,
                        contentDescription = if (state.showSubs) "退出我的订阅" else "我的订阅",
                        tint = if (state.showSubs) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { if (state.loggedIn) onShowSettings(true) else onShowLogin() }) {
                    Icon(
                        Icons.Filled.Person,
                        contentDescription = if (state.loggedIn) "Steam 账号" else "登录 Steam",
                        tint = if (state.loggedIn) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box {
                    var more by remember { mutableStateOf(false) }
                    IconButton(onClick = { more = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "更多工坊选项")
                    }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        DropdownMenuItem(
                            text = { Text("刷新") },
                            onClick = { more = false; onResetSource() },
                        )
                        DropdownMenuItem(
                            text = { Text("工坊设置") },
                            onClick = { more = false; onShowSettings(true) },
                        )
                    }
                }
            }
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
        AlertDialog(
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
        AlertDialog(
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
    var scrollVersion by remember { mutableStateOf(state.resetScroll) }
    LaunchedEffect(state.resetScroll) {
        if (scrollVersion != state.resetScroll) listState.scrollToItem(0)
        scrollVersion = state.resetScroll
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last ->
                val s = latestState.value
                if (s.loadingList || s.onlineLoadingMore || s.pageFailed || s.queryDraft.trim() != s.query) return@collect
                val loaded = s.shown.size
                val moreOnline = s.hasNextPage && s.visible >= loaded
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
                loading = state.submittingSameQuery,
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
            if (state.onlineSource && state.query.isNotBlank()) {
                Text(
                    "关键词搜索按相关度排序，不限时间",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@item
            }
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterMenuPill(
                    label = "排序 · ${state.sort.label}",
                    options = WorkshopCatalog.Sort.entries.toList(),
                    optionLabel = { it.label },
                    selected = state.sort,
                    active = state.sort != WorkshopCatalog.Sort.Popular,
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
                        active = state.timeWindow != WorkshopCatalog.TimeWindow.All,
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
                        state.onlineSource && state.estimatedTotal -> "已加载 ${state.results.size} 个 MOD"
                        state.onlineSource && state.onlineTotal > 0 ->
                            "匹配 ${state.onlineTotal} 个 · 已加载 ${state.results.size} 个"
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
                TextButton(onClick = onOnlineSearch, enabled = !state.submittingSameQuery) {
                    Text(
                        if (state.submittingSameQuery) "搜索中…" else "搜索整个工坊",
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
                ErrorBanner(err, Modifier.padding(top = 10.dp))
            }
        }

        val shown = state.shown
        if (shown.isNotEmpty()) {
            item { Spacer(Modifier.height(10.dp)) }
        }
        itemsIndexed(shown, key = { _, e -> e.id }) { _, entry ->
            Box(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                ModCard(
                    entry = entry,
                    installedAt = state.installed[entry.id],
                    onClick = { onOpen(entry) },
                )
            }
        }

        if (state.onlineSource && state.visible < state.results.size) {
            item {
                TextButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) {
                    Text("再显示 36 个（还有 ${state.results.size - state.visible}）")
                }
            }
        } else if (state.hasNextPage) {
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
                        Text(when {
                            state.pageFailed -> "重试第 ${state.onlinePage + 1} 页"
                            state.estimatedTotal -> "加载下一页"
                            else -> "加载下一页（已 ${state.results.size} / 共 ${state.onlineTotal}）"
                        })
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

/** 工坊搜索条：Material You 的胶囊搜索框；粘贴了工坊链接 / ID 时右侧按钮变成「打开」 */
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
    val submit: () -> Unit = {
        focus.clearFocus()
        if (isId) onLookup() else onSubmit()
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(50),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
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
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Text(
                        "搜标题 / 标签，或粘贴工坊链接",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            AnimatedVisibility(
                visible = value.isNotEmpty(),
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(100)),
            ) {
                IconButton(onClick = onClear) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "清空",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextButton(
                onClick = submit,
                enabled = if (isId) !looking else !loading,
            ) {
                Text(
                    when {
                        isId && looking -> "…"
                        isId -> "打开"
                        loading -> "…"
                        else -> "搜索"
                    }
                )
            }
        }
    }
}
/** 排序 / 时间窗：筛选胶囊 + 下拉菜单。选了非默认项时胶囊是选中态（带色调） */
@Composable
private fun <T> FilterMenuPill(
    label: String,
    options: List<T>,
    optionLabel: (T) -> String,
    selected: T,
    active: Boolean,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = active,
            onClick = { open = true },
            label = {
                Text(
                    label,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                )
            },
            // 下拉菜单胶囊：不画左侧对勾，用右侧箭头表达展开菜单
            trailingIcon = {
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            shape = RoundedCornerShape(50),
            border = null,
            colors = FilterChipDefaults.filterChipColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(optionLabel(option)) },
                    leadingIcon = {
                        if (option == selected) {
                            Icon(Icons.Filled.Check, contentDescription = null)
                        } else {
                            Spacer(Modifier.size(24.dp))
                        }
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
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = RoundedCornerShape(50),
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
        )
    }
}
@Composable
private fun MetaPill(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = RoundedCornerShape(50),
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
        )
    }
}
@Composable
private fun ModCard(
    entry: WorkshopCatalog.Entry,
    installedAt: Long?,
    onClick: () -> Unit,
) {
    // Material You 独立圆角卡片：靠色调与间距分层，不再把整列连成一块
    val shape = MaterialTheme.shapes.large
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClick = onClick),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(50.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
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
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    buildString {
                        append("订阅 ${entry.subs}")
                        if (entry.size > 0) append(" · ${DataPack.gb(entry.size)}")
                        if (entry.updated > 0) append(" · ${date(entry.updated)}")
                    },
                    style = MaterialTheme.typography.bodySmall,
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
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    busy -> status ?: "处理中…"
                    updates.isNotEmpty() -> "${updates.size} 个 Mod 可更新"
                    else -> "检查 Mod 更新"
                },
                style = MaterialTheme.typography.bodyLarge,
                color = if (updates.isNotEmpty()) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (updates.isNotEmpty()) {
                TextButton(onClick = onUpdateAll, enabled = !busy) { Text("全部更新") }
            }
            IconButton(onClick = onCheck, enabled = !busy) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Filled.Refresh, contentDescription = "检查更新")
                }
            }
        }
    }
}
@OptIn(ExperimentalLayoutApi::class)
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
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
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
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    Column(Modifier.padding(vertical = 16.dp)) {
                        Text(
                            item.title,
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            MetaPill(DataPack.gb(item.sizeBytes))
                            MetaPill("订阅 ${item.subscriptions}")
                            if (item.updated > 0) MetaPill("更新 ${date(item.updated)}")
                        }
                        if (item.tags.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                item.tags.joinToString(" · ") { WorkshopCatalog.tagLabel(it) },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                        val installedAt = state.installed[item.id]
                        if (installedAt != null) {
                            Spacer(Modifier.height(10.dp))
                            Box(Modifier.padding(horizontal = 16.dp)) {
                                if (item.updated > installedAt) {
                                    UpdateBadge("已安装 · 工坊有更新")
                                } else {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            "已安装",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                        if (item.description.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                item.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        SettingsRow(
                            title = "下载到",
                            trailing = {
                                Box {
                                    TextButton(onClick = { groupMenu = true }) {
                                        Text(currentGroupName)
                                        Spacer(Modifier.width(4.dp))
                                        Icon(
                                            Icons.Filled.KeyboardArrowDown,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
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
                            },
                        )
                        Button(
                            onClick = onDownload,
                            enabled = !state.downloading && !state.looking,
                            contentPadding = PaddingValues(vertical = 14.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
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
                        Spacer(Modifier.height(4.dp))
                        TextButton(
                            onClick = {
                                if (!state.loggedIn) onShowLogin()
                                else onToggleSubscribe(item.id, item.title, !subscribed)
                            },
                            enabled = !subBusy,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        ) {
                            Icon(
                                if (subscribed) Icons.Filled.Check else Icons.Filled.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                when {
                                    subBusy -> "处理中…"
                                    subscribed -> "已订阅（点此取消）"
                                    state.loggedIn -> "订阅到 Steam 账号"
                                    else -> "登录后订阅到 Steam"
                                }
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
            item { ErrorBanner(err) }
        }

    }

    if (newGroupOpen) {
        AlertDialog(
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
    val shown by animateFloatAsState(
        targetValue = (progress ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(420),
        label = "dlProgress",
    )

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (downloading) {
                    CircularProgressIndicator(
                        Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        status.ifBlank { if (downloading) "下载中" else "已完成" },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (detail.isNotBlank()) {
                        Text(
                            detail,
                            style = MaterialTheme.typography.bodySmall,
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

            Spacer(Modifier.height(14.dp))

            if (progress == null) {
                // 还不知道总大小：走不确定进度条
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(
                    progress = { shown },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (downloading) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onCancel) { Text("取消下载") }
                }
            }
        }
    }
}
