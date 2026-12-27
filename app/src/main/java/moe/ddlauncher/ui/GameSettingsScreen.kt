package moe.ddlauncher.ui

import android.content.Intent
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import moe.ddlauncher.AntiAliasing
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.BattleSidebar
import moe.ddlauncher.battle.BattleLayout
import moe.ddlauncher.FrameRate
import moe.ddlauncher.GameFont
import moe.ddlauncher.GameOptions
import moe.ddlauncher.GamePadOverlay
import moe.ddlauncher.PadLayoutActivity
import moe.ddlauncher.RenderOptions
import moe.ddlauncher.TextureLab
import moe.ddlauncher.TextureReadLimit
import moe.ddlauncher.UpscaleLimit
import moe.ddlauncher.Upscaling
import moe.ddlauncher.WideScreen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 游戏内设置。常规选项读写 persist.options.json；宽屏、贴图与画面增强、目标帧率、跳过片头和虚拟手柄
 * 由启动器单独处理，排在「启动器增强」里。
 *
 * 版式跟其它设置页一致：小节标题 + 色调卡片 + 行。控件原则不变 —— 能选就不打字：
 * 语言 / 字幕 / 分辨率是弹窗选，音量是滑块，开关是 Switch，档位也用滑块。
 * 说明性文字一律不写，只保留「当前状态」和风险警告。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameSettingsScreen(
    state: AppViewModel.Opts,
    onBack: () -> Unit,
    onReload: () -> Unit,
    onSave: (Map<String, String>) -> Unit,
    onSaveRaw: (String) -> Unit,
    onRestoreLatest: () -> Unit,
    onDump: () -> Unit,
    onSetIntroSkip: (Boolean) -> Unit,
    onSetFont: (Int) -> Unit,
) {
    val ctx = LocalContext.current
    var showRaw by remember { mutableStateOf(false) }
    val edits = remember { mutableStateMapOf<String, String>() }
    val snackbar = remember { SnackbarHostState() }

    // 普通档位仍写入游戏配置。宽屏只在启动时接管绘制层，关闭后沿用用户之前的档位。
    val size = remember(ctx, LocalConfiguration.current) { WideScreen.landscapeSize(ctx) }
    val unavailable = remember(ctx, size) { WideScreen.unavailableReason(ctx, size) }
    val frameSupport = remember(ctx, LocalConfiguration.current) { FrameRate.support(ctx) }
    var targetFps by remember(ctx) { mutableStateOf(FrameRate.selected(ctx)) }
    var wide by remember(ctx) { mutableStateOf(WideScreen.enabled(ctx)) }
    var raid by remember(ctx) { mutableStateOf(BattleSidebar.selected(ctx)) }
    var padEnabled by remember(ctx) { mutableStateOf(GamePadOverlay.isEnabled(ctx)) }
    var effects by remember(ctx) { mutableStateOf(RenderOptions.selected(ctx)) }
    val useWide = wide && unavailable == null
    val presets = remember(size) {
        val base = listOf("1920x1080", "2560x1440", "1600x900", "1280x720", "1024x576", "640x360")
        val native = size?.let { (w, h) ->
            // 2.2.1 会忽略非 16:9 的配置值，不能用这里的原生档位代替宽屏开关。
            if (w > 0 && h > 0 && w * 9 == h * 16) "${w}x${h}" else null
        }
        (listOfNotNull(native) + base).distinct()
    }

    // 文件重新读了就清空编辑缓存，免得把上一次的脏值带过来
    LaunchedEffect(state.raw, state.modifiedAt) {
        edits.clear()
    }
    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it) }
    }
    LaunchedEffect(state.fontMessage) {
        state.fontMessage?.let { snackbar.showSnackbar(it) }
    }

    val dirty = edits.isNotEmpty()
    val commit = {
        onSave(edits.toMap())
        edits.clear()
    }

    DdScaffold(
        title = "游戏内设置",
        onBack = onBack,
        bottomBar = {
            if (dirty) {
                UnsavedBar(
                    count = edits.size,
                    saving = state.saving,
                    onDiscard = { edits.clear() },
                    onSave = commit,
                )
            }
        },
        snackbarHostState = snackbar,
    ) { pad ->
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(pad),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                FileCard(
                    state = state,
                    onReload = onReload,
                    onRestoreLatest = onRestoreLatest,
                    onDump = onDump,
                    onShowRaw = { showRaw = true },
                )
            }

            state.error?.let { err ->
                item { ErrorBanner(err) }
            }

            item { SectionHeader("启动器增强") }
            item {
                SettingsGroup {
                    SwitchRow(
                        title = "全屏适配（实验）",
                        subtitle = unavailable,
                        checked = useWide,
                        enabled = unavailable == null,
                        onCheckedChange = {
                            WideScreen.select(ctx, it)
                            wide = it
                        },
                    )
                    SettingsDivider()
                    EffectPicker(
                        title = "副本操作（实验）",
                        selected = raid.layout,
                        choices = BattleLayout.entries,
                        label = { it.label },
                        subtitle = when {
                            padEnabled && raid.enabled -> "虚拟手柄已开启，副本操作已隐藏"
                            useWide && raid.layout == BattleLayout.SIDEBAR -> "全屏下无法使用双侧栏"
                            else -> null
                        },
                    ) {
                        raid = raid.copy(layout = it)
                        BattleSidebar.select(ctx, raid)
                    }
                    SettingsDivider()
                    SwitchRow(
                        title = "门与奇物交互按钮",
                        checked = raid.interaction,
                        onCheckedChange = {
                            raid = raid.copy(interaction = it)
                            BattleSidebar.select(ctx, raid)
                        },
                    )
                    SettingsDivider()
                    EffectPicker("抗锯齿", effects.aa, AntiAliasing.entries, { it.label }) {
                        effects = effects.copy(aa = it)
                        effects.save(ctx)
                    }
                    SettingsDivider()
                    EffectPicker(
                        title = "超分辨率",
                        selected = effects.sr,
                        choices = Upscaling.entries,
                        label = { it.label },
                        subtitle = upscalePreview(size, useWide, edits["resolution"]
                            ?: state.options.find { it.key == "resolution" }?.text, effects),
                    ) {
                        effects = effects.copy(sr = it)
                        effects.save(ctx)
                    }
                    if (effects.sr != Upscaling.OFF) {
                        SettingsDivider()
                        EffectPicker("超分上限", effects.limit, UpscaleLimit.entries, { "${it.factor}×" }) {
                            effects = effects.copy(limit = it)
                            effects.save(ctx)
                        }
                    }
                    SettingsDivider()
                    FrameRateRow(
                        support = frameSupport,
                        selected = targetFps,
                        stockValue = state.options.find { it.key == "framerate" }?.text,
                    ) {
                        FrameRate.select(ctx, it)
                        targetFps = it
                    }
                    SettingsDivider()
                    SwitchRow(
                        title = "跳过开屏动画",
                        subtitle = if (!state.introSkipAvailable) "需要先导入数据包" else "下次启动直接进入标题页，保留新战役剧情",
                        checked = state.introSkipEnabled,
                        enabled = state.introSkipAvailable && !state.saving,
                        onCheckedChange = onSetIntroSkip,
                    )
                    SettingsDivider()
                    FontBlock(state = state, onSetFont = onSetFont)
                    SettingsDivider()
                    GamePadSettings(padEnabled) {
                        padEnabled = it
                        GamePadOverlay.setEnabled(ctx, it)
                    }
                }
            }
            item { TextureCard(useWide) }

            if (state.options.isNotEmpty()) {
                // 有配套运行时时只保留一个帧率入口。旧运行时仍可照旧编辑游戏的原始档位。
                val visible = state.options.filterNot {
                    (useWide && it.kind == GameOptions.Kind.RESOLUTION) ||
                        (frameSupport.targets.isNotEmpty() && it.key == "framerate")
                }
                visible.groupBy { it.group }.forEach { (group, list) ->
                    item(key = "group:$group") { SectionHeader(group) }
                    item(key = "card:$group") {
                        SettingsGroup {
                            list.forEachIndexed { index, opt ->
                                if (index != 0) SettingsDivider()
                                OptionRow(
                                    opt = opt,
                                    value = edits[opt.key] ?: opt.text,
                                    presets = presets,
                                    onChange = { edits[opt.key] = it },
                                )
                            }
                        }
                    }
                }
            } else if (!state.loading && state.error == null) {
                item {
                    Text(
                        "没有读到设置项",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    if (showRaw) {
        RawDialog(
            text = state.raw,
            onDismiss = { showRaw = false },
            onApply = {
                showRaw = false
                onSaveRaw(it)
            },
        )
    }
}

/**
 * 虚拟手柄开关：总开关 + 三个分组（方向键 / ABXY / 肩键）+ 震动。
 * 手柄直接画在游戏窗口里，不需要悬浮窗权限。
 */
@Composable
private fun GamePadSettings(on: Boolean, onToggle: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    var stick by remember { mutableStateOf(GamePadOverlay.dpadOn(ctx)) }
    var face by remember { mutableStateOf(GamePadOverlay.faceOn(ctx)) }
    var shoulder by remember { mutableStateOf(GamePadOverlay.shoulderOn(ctx)) }
    var haptics by remember { mutableStateOf(GamePadOverlay.hapticsOn(ctx)) }

    SwitchRow(
        title = "虚拟手柄",
        checked = on,
        onCheckedChange = onToggle,
    )
    if (!on) return
    SettingsDivider()
    SwitchRow(
        title = "方向键",
        checked = stick,
        onCheckedChange = {
            stick = it
            GamePadOverlay.setDpad(ctx, it)
        },
    )
    SwitchRow(
        title = "ABXY",
        checked = face,
        onCheckedChange = {
            face = it
            GamePadOverlay.setFace(ctx, it)
        },
    )
    SwitchRow(
        title = "肩键",
        checked = shoulder,
        onCheckedChange = {
            shoulder = it
            GamePadOverlay.setShoulder(ctx, it)
        },
    )
    SwitchRow(
        title = "震动反馈",
        checked = haptics,
        onCheckedChange = {
            haptics = it
            GamePadOverlay.setHaptics(ctx, it)
        },
    )
    SettingsDivider()
    SettingsRow(
        title = "布局与大小",
        trailing = {
            TextButton(onClick = {
                ctx.startActivity(Intent(ctx, PadLayoutActivity::class.java))
            }) { Text("调整") }
        },
    )
}

/** 有未保存改动时贴底的保存条：放弃在左、保存在右 */
@Composable
private fun UnsavedBar(
    count: Int,
    saving: Boolean,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 8.dp,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "$count 项改动未保存",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDiscard, enabled = !saving) { Text("放弃") }
            Spacer(Modifier.width(4.dp))
            Button(onClick = onSave, enabled = !saving) { Text("保存") }
        }
    }
}

/**
 * 设置文件本身：状态一行，操作收进右上角的菜单。
 * 菜单只有图标，不随系统字体放大，窄屏大字体下也不会把按钮挤成两行。
 */
@Composable
private fun FileCard(
    state: AppViewModel.Opts,
    onReload: () -> Unit,
    onRestoreLatest: () -> Unit,
    onDump: () -> Unit,
    onShowRaw: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    SettingsGroup {
        SettingsRow(
            title = "设置文件",
            subtitle = when {
                state.loading -> "读取中…"
                state.modifiedAt > 0 -> "最后修改 " +
                    SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(state.modifiedAt)) +
                    " · ${state.raw.length} 字符"
                else -> null
            },
            trailing = {
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "设置文件操作")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("重新读取") },
                            onClick = {
                                menu = false
                                onReload()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(if (state.backups.isEmpty()) "还原备份" else "还原备份（${state.backups.size} 份）")
                            },
                            enabled = state.backups.isNotEmpty(),
                            onClick = {
                                menu = false
                                onRestoreLatest()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("导出") },
                            onClick = {
                                menu = false
                                onDump()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("原始 JSON") },
                            onClick = {
                                menu = false
                                onShowRaw()
                            },
                        )
                    }
                }
            },
        )
    }
}

/** 开了超分辨率才有的一行预计输出：分辨率 → 输出尺寸 */
private fun upscalePreview(
    size: Pair<Int, Int>?,
    wide: Boolean,
    resolution: String?,
    effects: RenderOptions,
): String? {
    if (effects.sr == Upscaling.OFF) return null
    if (size == null) return "仅在游戏分辨率低于显示区域时放大"
    val plan = RenderOptions.preview(size.first, size.second, wide, resolution, effects.limit) ?: return null
    val ratio = String.format(Locale.ROOT, "%.2f", plan.outH.toDouble() / plan.h)
    return "${plan.w} × ${plan.h} → ${plan.outW} × ${plan.outH}（约 $ratio×）"
}

@Composable
private fun <T : Enum<T>> EffectPicker(
    title: String,
    selected: T,
    choices: List<T>,
    label: (T) -> String,
    subtitle: String? = null,
    onPick: (T) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    PickerRow(
        title = title,
        value = label(selected),
        subtitle = subtitle,
        onClick = { picking = true },
    )
    if (picking) {
        val byName = choices.associateBy { it.name }
        ChoiceDialog(
            title = title,
            choices = byName.keys.toList(),
            selected = selected.name,
            labelOf = { label(byName.getValue(it)) },
            onPick = {
                picking = false
                onPick(byName.getValue(it))
            },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun FrameRateRow(
    support: FrameRate.Support,
    selected: Int,
    stockValue: String?,
    onChange: (Int) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    val stock = stockValue?.toIntOrNull()?.let { if (it == 0) 60 else 30 }
    val original = if (stock != null && support.targets.isNotEmpty()) "原版（$stock FPS）" else "原版"
    val active = selected in support.targets
    val subtitle = when {
        support.reason != null -> support.reason
        selected != 0 && !active -> "当前屏幕不支持 $selected FPS"
        else -> null
    }
    if (support.targets.isEmpty()) {
        SettingsRow(
            title = "游戏帧率",
            subtitle = subtitle,
            trailing = {
                Text(
                    "原版",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
    } else {
        PickerRow(
            title = "游戏帧率",
            value = if (active) "$selected FPS" else original,
            subtitle = subtitle,
            onClick = { picking = true },
        )
    }
    if (picking) {
        ChoiceDialog(
            title = "目标帧率",
            choices = (listOf(0) + support.targets).map { it.toString() },
            selected = if (active) selected.toString() else "0",
            labelOf = { if (it == "0") original else "$it FPS" },
            onPick = {
                picking = false
                onChange(it.toInt())
            },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun FontBlock(
    state: AppViewModel.Opts,
    onSetFont: (Int) -> Unit,
) {
    val enabled = state.font.available && !state.fontBusy
    var draft by remember(state.font.percent) {
        mutableFloatStateOf(state.font.percent.toFloat())
    }
    SliderRow(
        title = "游戏字体大小",
        subtitle = if (!state.font.available) "先导入数据包" else null,
        valueText = "${draft.roundToInt()}%",
        value = draft,
        onValueChange = { draft = it },
        valueRange = GameFont.MIN.toFloat()..GameFont.MAX.toFloat(),
        steps = (GameFont.MAX - GameFont.MIN) / GameFont.STEP - 1,
        enabled = enabled,
        onValueChangeFinished = {
            val pct = GameFont.normalize(draft.roundToInt())
            if (pct != state.font.percent) onSetFont(pct)
        },
    )
    if (state.fontBusy) {
        LinearProgressIndicator(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        )
    }
    if (state.font.percent != GameFont.NORMAL && enabled) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 4.dp)) {
            TextButton(onClick = { onSetFont(GameFont.NORMAL) }) { Text("恢复原版字体") }
        }
    }
}

/**
 * MOD 贴图增强：模式一行（弹窗选），手动保底容量只在非「关闭」时出现。
 * 容量输入下面跟一排可换行的预设胶囊 —— 字体放大时换行，不再被裁掉。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TextureCard(wide: Boolean) {
    val ctx = LocalContext.current
    var mode by remember { mutableStateOf(TextureLab.mode(ctx)) }
    var picking by remember { mutableStateOf(false) }
    val astc = remember { TextureLab.supportsAstc(ctx) }
    val last = remember { TextureLab.last(ctx) }
    var manualText by remember {
        mutableStateOf(TextureLab.manualFloor(ctx).takeIf { it > 0 }?.toString().orEmpty())
    }
    val manualFloor = TextureReadLimit.parseManual(manualText)
    val manualInvalid = manualFloor == null
    val floor = manualFloor ?: 0
    val updateManual: (String) -> Unit = { raw ->
        val clean = raw.filter { it.isDigit() }.take(5)
        manualText = clean
        TextureReadLimit.parseManual(clean)?.let { TextureLab.selectManualFloor(ctx, it) }
    }

    SettingsGroup {
        PickerRow(
            title = "MOD 贴图增强",
            value = mode.label,
            subtitle = last,
            onClick = { picking = true },
        )
        if (wide && mode != TextureLab.Mode.STOCK) {
            Text(
                "与全屏适配同时开启尚未充分验证，可能出现显示异常或闪退。遇到问题请关闭其中一项并重启游戏。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            )
        }
        if (mode != TextureLab.Mode.STOCK) {
            SettingsDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text("手动保底容量", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = manualText,
                    onValueChange = updateManual,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("自动") },
                    suffix = { Text("MiB") },
                    singleLine = true,
                    isError = manualInvalid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(32, 64, 128, 256, 512, 1024).forEach { preset ->
                        FilterChip(
                            selected = manualText == preset.toString(),
                            onClick = { updateManual(if (manualText == preset.toString()) "" else preset.toString()) },
                            label = { Text("$preset") },
                        )
                    }
                }
                when {
                    manualInvalid -> WarningText(
                        "请输入 ${TextureReadLimit.STOCK}–${TextureReadLimit.MAX} 之间的整数",
                    )
                    floor > 0 -> {
                        val total = TextureReadLimit.totalMiB(floor)
                        Text(
                            "保底 $floor MiB/缓冲 · 六个缓冲合计 ${formatBufferMemory(total)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        if (floor >= 64) {
                            WarningText(
                                if (floor >= 256) {
                                    "高危：六个缓冲至少预占 ${formatBufferMemory(total)}，极易因内存不足闪退或被系统杀掉。请确认设备内存充足并先备份存档。"
                                } else {
                                    "内存占用较高，中低端设备可能加载变慢、卡顿或闪退。出现异常请调低或清空。"
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (picking) {
        val byName = TextureLab.Mode.entries.associateBy { it.name }
        ChoiceDialog(
            title = "MOD 贴图增强",
            choices = byName.keys.toList(),
            selected = mode.name,
            labelOf = { byName.getValue(it).label },
            enabledOf = { it != TextureLab.Mode.ASTC.name || astc },
            onPick = {
                picking = false
                val picked = byName.getValue(it)
                TextureLab.select(ctx, picked)
                mode = picked
            },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun WarningText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(top = 8.dp),
    )
}

private fun formatBufferMemory(miB: Long): String =
    if (miB >= 1024) String.format(Locale.ROOT, "%.1f GiB", miB / 1024.0) else "$miB MiB"

@Composable
private fun OptionRow(
    opt: GameOptions.Option,
    value: String,
    presets: List<String>,
    onChange: (String) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }

    when (opt.kind) {
        GameOptions.Kind.TOGGLE -> SwitchRow(
            title = opt.label,
            checked = value.trim() == "1",
            onCheckedChange = { onChange(if (it) "1" else "0") },
        )

        GameOptions.Kind.VOLUME -> SliderRow(
            title = opt.label,
            valueText = value,
            value = (value.toIntOrNull() ?: 0).coerceIn(0, 100).toFloat(),
            onValueChange = { onChange(it.roundToInt().toString()) },
            valueRange = 0f..100f,
            steps = 19,
        )

        GameOptions.Kind.INT -> {
            val current = value.toIntOrNull() ?: opt.min
            if (opt.max > opt.min) {
                SliderRow(
                    title = opt.label,
                    // 帧率档的 0 是「游戏默认档」，其余档位型选项直接显示数字
                    valueText = if (opt.key == "framerate" && current == 0) "默认" else "$current",
                    value = current.coerceIn(opt.min, opt.max).toFloat(),
                    onValueChange = { onChange(it.roundToInt().toString()) },
                    valueRange = opt.min.toFloat()..opt.max.toFloat(),
                    steps = (opt.max - opt.min - 1).coerceAtLeast(0),
                )
            } else {
                SettingsRow(
                    title = opt.label,
                    trailing = {
                        Text(
                            value,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }
        }

        GameOptions.Kind.TEXT, GameOptions.Kind.RESOLUTION -> PickerRow(
            title = opt.label,
            value = opt.labelOf(value),
            onClick = { picking = true },
        )

        GameOptions.Kind.COMPLEX -> SettingsRow(title = opt.label, subtitle = value)
    }

    if (picking) {
        val choices = when (opt.kind) {
            GameOptions.Kind.RESOLUTION -> presets
            else -> opt.choices
        }
        ChoiceDialog(
            title = opt.label,
            // 当前值不在候选里（比如游戏以后加了新档位），补一行，别把用户的选择弄丢
            choices = listOfNotNull(value.takeIf { it.isNotBlank() && !choices.contains(it) }) + choices,
            selected = value,
            labelOf = { opt.labelOf(it) },
            onPick = {
                picking = false
                onChange(it)
            },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun RawDialog(text: String, onDismiss: () -> Unit, onApply: (String) -> Unit) {
    var draft by remember { mutableStateOf(text) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("原始 JSON") },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
        },
        confirmButton = { TextButton(onClick = { onApply(draft) }) { Text("写回") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
