package moe.ddlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// ---------------- 页面骨架 ----------------

/**
 * Material You 的大标题顶栏：展开时标题独占一行，滚动后折叠回顶栏。
 *
 * 标题始终单行（放不下就省略），系统字体放大也不会折行。
 * 折叠后的小标题和操作按钮排在同一行，所以每个页面最多留三个图标按钮。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DdLargeTopBar(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null,
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.background,
    scrolledContainerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surfaceContainer,
) {
    LargeTopAppBar(
        title = title,
        modifier = modifier,
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
            }
        },
        actions = actions,
        colors = TopAppBarDefaults.largeTopAppBarColors(
            containerColor = containerColor,
            scrolledContainerColor = scrolledContainerColor,
        ),
        scrollBehavior = scrollBehavior,
    )
}

/** 标题文字：单行 + 省略，放进 [DdLargeTopBar] 的标题槽里用 */
@Composable
fun DdTopBarTitle(text: String) {
    Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/**
 * 带副标题 slogan 的 Material You 展开式顶栏。
 * 顶部 64dp 为图标行；大标题与 slogan 排在图标行下方，任何字重/字体放大都不与右侧图标重叠。
 * 向下滚动时 slogan 先淡出，再平滑折叠成单行紧凑标题，状态栏区域与顶栏同色。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DdSloganTopBar(
    title: String,
    slogan: String,
    scrollBehavior: TopAppBarScrollBehavior,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.background,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val expandedContentHeight = 128.dp
    val collapsedContentHeight = 64.dp
    val density = LocalDensity.current
    val limitPx = with(density) { (expandedContentHeight - collapsedContentHeight).toPx() }
    val state = scrollBehavior.state
    SideEffect { state.heightOffsetLimit = -limitPx }
    // 读取 heightOffset 使滚动折叠时这里逐帧重组
    val fraction = ((-state.heightOffset) / limitPx).coerceIn(0f, 1f)
    val contentHeight = expandedContentHeight - (expandedContentHeight - collapsedContentHeight) * fraction

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = containerColor,
        contentColor = colors.onSurface,
        tonalElevation = 0.dp,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(TopAppBarDefaults.windowInsets)
                .height(contentHeight),
        ) {
            val expandedAlpha = (1f - fraction * 1.8f).coerceIn(0f, 1f)
            if (expandedAlpha > 0f) {
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 20.dp, end = 20.dp, bottom = 14.dp)
                        .graphicsLayer { alpha = expandedAlpha },
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        slogan,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            val collapsedAlpha = ((fraction - 0.35f) / 0.65f).coerceIn(0f, 1f)
            if (collapsedAlpha > 0f) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .height(collapsedContentHeight)
                        .fillMaxWidth()
                        .padding(start = if (onBack != null) 56.dp else 20.dp, end = 164.dp)
                        .graphicsLayer { alpha = collapsedAlpha },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (onBack != null) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .height(collapsedContentHeight)
                        .padding(start = 4.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            }

            Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .height(collapsedContentHeight)
                    .padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

/** 二级页面的统一骨架：大标题顶栏（随列表滚动折叠）+ 可选的底部操作条和提示条 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DdScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    slogan: String? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (slogan != null) {
                DdSloganTopBar(
                    title = title,
                    slogan = slogan,
                    onBack = onBack,
                    scrollBehavior = scrollBehavior,
                    actions = actions,
                )
            } else {
                DdLargeTopBar(
                    title = { DdTopBarTitle(title) },
                    onBack = onBack,
                    actions = actions,
                    scrollBehavior = scrollBehavior,
                )
            }
        },
        bottomBar = bottomBar,
        snackbarHost = { snackbarHostState?.let { SnackbarHost(it) } },
        content = content,
    )
}

// ---------------- 设置列表 ----------------

/** 小节标题：Material You 设置页的样式 —— 主色、小号加粗、贴着卡片左上 */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
    )
}

/**
 * 一组设置行共用的色调卡片。
 * 行与行之间用 [SettingsDivider] 隔开；卡片本身不描边，靠色调和背景区分。
 */
@Composable
fun SettingsGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun SettingsDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.padding(horizontal = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

/**
 * 设置行：标题（可换行）+ 可选的副标题 + 尾部控件。
 *
 * 标题和副标题都不限行数，系统字体放大时整行跟着长高；
 * 尾部控件最多占半行，不会把标题挤成一列一个字。
 */
@Composable
fun SettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val titleColor = MaterialTheme.colorScheme.onSurface
    val subColor = MaterialTheme.colorScheme.onSurfaceVariant
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
    ) {
        val rowMaxWidth = maxWidth
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(16.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) titleColor else titleColor.copy(alpha = DisabledAlpha),
                )
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (enabled) subColor else subColor.copy(alpha = DisabledAlpha),
                    )
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                // 尾部控件不限行数，但最多占半行：先量它，标题拿剩下的宽度，
                // 不会像「标题 weight + 尾部自适应」那样把标题挤成一列一个字
                Box(Modifier.widthIn(max = rowMaxWidth * 0.5f), contentAlignment = Alignment.CenterEnd) {
                    trailing()
                }
            }
        }
    }
}

/** 开关行：整行可点，按 Material You 的做法由整行承担切换，开关本身只负责显示 */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    SettingsRow(
        title = title,
        subtitle = subtitle,
        enabled = enabled,
        modifier = modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
        trailing = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
    )
}

/** 选择行：右侧是当前值 + 下拉箭头，整行可点开选项弹窗 */
@Composable
fun PickerRow(
    title: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    SettingsRow(
        title = title,
        subtitle = subtitle,
        enabled = enabled,
        onClick = onClick,
        modifier = modifier,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    value,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = DisabledAlpha),
                    textAlign = TextAlign.End,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

/**
 * 滑块行：标题 + 当前值在上，滑块占满整行。
 * 档位型选项（Gamma、帧率档）也用它，比 −/+ 步进器更省空间，也不怕字体放大。
 */
@Composable
fun SliderRow(
    title: String,
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    enabled: Boolean = true,
    subtitle: String? = null,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val titleColor = MaterialTheme.colorScheme.onSurface
    val subColor = MaterialTheme.colorScheme.onSurfaceVariant
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val rowMaxWidth = maxWidth
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (enabled) titleColor else titleColor.copy(alpha = DisabledAlpha),
                    )
                    if (subtitle != null) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (enabled) subColor else subColor.copy(alpha = DisabledAlpha),
                        )
                    }
                }
                Text(
                    valueText,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (enabled) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = DisabledAlpha),
                    textAlign = TextAlign.End,
                    // 当前值最多占四成，标题拿剩下的宽度
                    modifier = Modifier.widthIn(max = rowMaxWidth * 0.4f),
                )
            }
            Slider(
                value = value,
                onValueChange = onValueChange,
                valueRange = valueRange,
                steps = steps,
                enabled = enabled,
                onValueChangeFinished = onValueChangeFinished,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// ---------------- 小组件 ----------------

/** 状态胶囊：已导入 / 未导入、版本号这类短标签 */
@Composable
fun StatusPill(
    text: String,
    positive: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val bg = if (positive) MaterialTheme.colorScheme.primaryContainer
    else MaterialTheme.colorScheme.surfaceContainerHighest
    val fg = if (positive) MaterialTheme.colorScheme.onPrimaryContainer
    else MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = fg,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** 页面内的错误提示条：错误容器色 + 图标，不用弹窗打断操作 */
@Composable
fun ErrorBanner(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Warning, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * 单选弹窗：每行一个单选钮，点整行即选中并关闭。
 * 选项多时列表自己滚动，弹窗高度不会撑出屏幕。
 */
@Composable
fun ChoiceDialog(
    title: String,
    choices: List<String>,
    selected: String,
    labelOf: (String) -> String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    enabledOf: (String) -> Boolean = { true },
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                itemsIndexed(choices, key = { index, _ -> index }) { _, choice ->
                    val enabled = enabledOf(choice)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = choice == selected,
                                enabled = enabled,
                                role = Role.RadioButton,
                                onClick = { onPick(choice) },
                            )
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = choice == selected, onClick = null, enabled = enabled)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            labelOf(choice),
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (enabled) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = DisabledAlpha),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 不可用内容的透明度（Material 3 规范值） */
private const val DisabledAlpha = 0.38f
