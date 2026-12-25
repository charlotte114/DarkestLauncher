package moe.ddlauncher.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import moe.ddlauncher.AntiAliasing
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.FrameRate
import moe.ddlauncher.GameFont
import moe.ddlauncher.GameOptions
import moe.ddlauncher.BattleSidebar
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
 * 常规游戏设置写入 persist.options.json。宽屏、贴图与画面增强、目标帧率和跳过片头由启动器单独处理。
 *
 * 控件原则：能用选择就不用打字 —— 语言/字幕/分辨率都是弹窗选，音量是滑块，
 * 开关是 Switch，只有档位型（如 gamma）用 −/+ 步进。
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

    // 普通档位仍写入游戏配置。宽屏只在启动时接管绘制层，关闭后沿用用户之前的档位。
    val size = remember(ctx, LocalConfiguration.current) { WideScreen.landscapeSize(ctx) }
    val unavailable = remember(ctx, size) { WideScreen.unavailableReason(ctx, size) }
    val frameSupport = remember(ctx, LocalConfiguration.current) { FrameRate.support(ctx) }
    var targetFps by remember(ctx) { mutableStateOf(FrameRate.selected(ctx)) }
    var wide by remember(ctx) { mutableStateOf(WideScreen.enabled(ctx)) }
    var sidebar by remember(ctx) { mutableStateOf(BattleSidebar.enabled(ctx)) }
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
    val presetLabels = remember { emptyMap<String, String>() }

    // 文件重新读了就清空编辑缓存，免得把上一次的脏值带过来
    LaunchedEffect(state.raw, state.modifiedAt) {
        edits.clear()
    }

    val dirty = edits.isNotEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                title = {
                    Column {
                        Text(
                            "游戏内设置",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "画面 · 字体 · 操作",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (dirty) {
                        TextButton(onClick = { onSave(edits.toMap()); edits.clear() }) { Text("保存") }
                    }
                },
            )
        },
        bottomBar = {
            if (dirty) {
                Surface(tonalElevation = 3.dp) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${edits.size} 项改动未保存",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { edits.clear() }) { Text("放弃") }
                        androidx.compose.foundation.layout.Spacer(Modifier.width(4.dp))
                        Button(onClick = { onSave(edits.toMap()); edits.clear() }) { Text("保存") }
                    }
                }
            }
        },
    ) { pad ->
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { InfoCard(state, onReload, onDump, onRestoreLatest, onShowRaw = { showRaw = true }) }
            item {
                WideScreenCard(useWide, unavailable) {
                    WideScreen.select(ctx, it)
                    wide = it
                }
            }
            item {
                Card(colors = glassCardColors(), border = glassCardBorder()) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("副本侧栏总开关（实验）", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (useWide) "请先关闭全屏适配，侧栏只使用普通画面的左右黑边。"
                                else "探索可选人、换位和交互。战斗按住怪物头像查看属性，松手施放，滑出取消。扎营可用餐、施放技能和休息。右栏显示决心、抗性和美德概率，探索和战斗可减光。下次启动生效；开启虚拟手柄、黑边不足或引擎不匹配时不显示。",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        CompactSwitch(checked = sidebar, enabled = !useWide || sidebar, onCheckedChange = {
                            BattleSidebar.select(ctx, it)
                            sidebar = it
                        })
                    }
                }
            }
            item { TextureLabCard(useWide) }
            item {
                val resolution = edits["resolution"] ?: state.options.find { it.key == "resolution" }?.text
                RenderCard(effects, size, useWide, resolution) {
                    effects = it
                    it.save(ctx)
                }
            }
            item {
                FrameRateCard(frameSupport, targetFps, state.options.find { it.key == "framerate" }?.text) {
                    FrameRate.select(ctx, it)
                    targetFps = it
                }
            }
            item {
                IntroSkipCard(
                    state = state,
                    onToggle = onSetIntroSkip,
                )
            }
            item {
                FontCard(
                    state = state,
                    onSetFont = onSetFont,
                )
            }

            state.error?.let { err ->
                item {
                    Card(colors = glassCardColors(), border = glassCardBorder()) {
                        Text(
                            err,
                            Modifier.fillMaxWidth().padding(14.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            state.message?.let { msg ->
                item {
                    Card(colors = glassCardColors(), border = glassCardBorder()) {
                        Text(
                            msg,
                            Modifier.fillMaxWidth().padding(14.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            if (state.options.isNotEmpty()) {
                // 有配套运行时时只保留一个帧率入口。旧运行时仍可照旧编辑游戏的原始档位。
                val visible = state.options.filterNot {
                    (useWide && it.kind == GameOptions.Kind.RESOLUTION) ||
                        (frameSupport.targets.isNotEmpty() && it.key == "framerate")
                }
                visible.groupBy { it.group }.forEach { (group, list) ->
                    item { SectionLabel(group) }
                    item {
                        Card(colors = glassCardColors(), border = glassCardBorder()) {
                            Column(Modifier.fillMaxWidth()) {
                                list.forEachIndexed { index, opt ->
                                    OptionRow(
                                        opt = opt,
                                        value = edits[opt.key] ?: opt.text,
                                        presets = presets,
                                        presetLabels = presetLabels,
                                        onChange = { edits[opt.key] = it },
                                    )
                                    if (index != list.lastIndex) {
                                        HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (!state.loading) {
                item {
                    Text(
                        "没有读到设置项",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(4.dp),
                    )
                }
            }

            item { Spacer(Modifier.height(90.dp)) }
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

@Composable
private fun FontCard(
    state: AppViewModel.Opts,
    onSetFont: (Int) -> Unit,
) {
    val enabled = state.font.available && !state.fontBusy
    var draft by remember(state.font.percent) {
        mutableFloatStateOf(state.font.percent.toFloat())
    }
    Card(colors = glassCardColors(), border = glassCardBorder()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("游戏字体大小", style = MaterialTheme.typography.titleSmall)
                    if (!state.font.available) {
                        Text(
                            "先导入数据包",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    "${draft.roundToInt()}%",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Slider(
                value = draft,
                onValueChange = { draft = it },
                onValueChangeFinished = {
                    val pct = GameFont.normalize(draft.roundToInt())
                    if (pct != state.font.percent) onSetFont(pct)
                },
                valueRange = GameFont.MIN.toFloat()..GameFont.MAX.toFloat(),
                steps = (GameFont.MAX - GameFont.MIN) / GameFont.STEP - 1,
                enabled = enabled,
            )
            Row(Modifier.fillMaxWidth()) {
                Text("小", style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.weight(1f))
                Text("标准 100%", style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.weight(1f))
                Text("大", style = MaterialTheme.typography.labelSmall)
            }

            if (state.fontBusy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
                Text(
                    "正在生成字形…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            state.fontMessage?.let { msg ->
                Text(
                    msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            if (state.font.percent != GameFont.NORMAL && enabled) {
                TextButton(
                    onClick = { onSetFont(GameFont.NORMAL) },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                ) {
                    Text("恢复原版字体")
                }
            }
        }
    }
}

@Composable
private fun TextureLabCard(wide: Boolean) {
    val ctx = LocalContext.current
    var mode by remember { mutableStateOf(TextureLab.mode(ctx)) }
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
    Card(colors = glassCardColors(), border = glassCardBorder()) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text("MOD 贴图增强", fontWeight = FontWeight.SemiBold)
            if (wide && mode != TextureLab.Mode.STOCK) {
                Text(
                    "兼容性警告：与全屏适配同时开启尚未充分验证，可能出现显示异常或闪退。建议先备份存档，遇到问题请关闭其中一项并重启游戏。",
                    modifier = Modifier.padding(vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                "下次启动生效。按需扩容可缓解大图读取不完整导致的白块。留空时每个缓冲按 6–20 MiB 自动调整；填写手动容量后保底不低于该值，遇到更大的贴图仍可继续向上加。",
                style = MaterialTheme.typography.bodySmall,
            )
            for (option in TextureLab.Mode.entries) {
                val enabled = option != TextureLab.Mode.ASTC || astc
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = enabled) {
                        TextureLab.select(ctx, option)
                        mode = option
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = mode == option, onClick = null, enabled = enabled, modifier = Modifier.height(44.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(option.label, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text(
                if (astc) "ASTC 有损压缩英雄、怪物的大图集，不缩放。首次较慢且占用存储；切回其他模式后启动一次可清除缓存。"
                else "设备或运行时未确认支持 ASTC，仅提供读取扩容。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = manualText,
                onValueChange = updateManual,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("手动保底容量（MiB，可选）") },
                placeholder = { Text("留空自动（6–20 MiB），最高 1024") },
                singleLine = true,
                isError = manualInvalid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(32, 64, 128, 256, 512, 1024).forEach { preset ->
                    OutlinedButton(onClick = { updateManual(preset.toString()) }) {
                        Text("$preset", style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (manualText.isNotEmpty()) {
                    TextButton(onClick = { updateManual("") }) { Text("清空") }
                }
            }

            when {
                manualInvalid -> Text(
                    "请输入 ${TextureReadLimit.STOCK}–${TextureReadLimit.MAX} 之间的整数 MiB，当前无效输入未生效（仍为上次保存值）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
                floor == 0 -> Text(
                    if (mode == TextureLab.Mode.STOCK) "当前为「关闭」，贴图读取保持原版 6 MiB；开启扩容或 ASTC 模式后手动容量才会生效。"
                    else "未填手动容量：按贴图大小在 6–20 MiB 自动调整（六个缓冲合计 36–120 MiB）。手动容量可与 ASTC 叠加。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                else -> {
                    val total = TextureReadLimit.totalMiB(floor)
                    val extra = TextureReadLimit.extraMiB(floor)
                    Text(
                        buildString {
                            append("保底 $floor MiB/缓冲：六个缓冲至少占用 ${formatBufferMemory(total)}（较原版多 ${formatBufferMemory(extra)}）。")
                            append("更大的贴图仍会自动向上加（最高 ${TextureReadLimit.MAX} MiB）。")
                            if (mode == TextureLab.Mode.STOCK) append("当前为「关闭」模式，切换为扩容或 ASTC 后生效。")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    if (floor >= 64) {
                        Text(
                            if (floor >= 256) {
                                "高危内存警告：六个读取缓冲将同时预占至少 ${formatBufferMemory(total)}，极易因内存不足（OOM）闪退或被系统杀掉，其他贴图缓存与显卡开销另算。请务必确认设备内存充足并先备份存档！"
                            } else {
                                "内存占用提醒：六个缓冲固定开销较高，中低端设备可能出现加载变慢、卡顿或内存不足闪退。出现异常请调低或清空此数值。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            if (last != null) Text(
                "上次：$last",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

private fun formatBufferMemory(miB: Long): String =
    if (miB >= 1024) String.format(Locale.ROOT, "%.1f GiB（%d MiB）", miB / 1024.0, miB) else "$miB MiB"

@Composable
private fun WideScreenCard(enabled: Boolean, unavailable: String?, onToggle: (Boolean) -> Unit) {
    Card(colors = glassCardColors(), border = glassCardBorder()) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("全屏适配（实验）", fontWeight = FontWeight.SemiBold)
                Text(
                    unavailable ?: if (enabled) {
                        "下次启动时按屏幕比例扩展视野，按钮和触控一起调整。关闭后再启动可恢复原画面。"
                    } else {
                        "适用于 2.2.1 原版数据包。扩展游戏视野并调整触控位置，下次启动生效。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            CompactSwitch(
                checked = enabled,
                enabled = unavailable == null,
                onCheckedChange = onToggle,
            )
        }
    }
}

@Composable
private fun RenderCard(
    effects: RenderOptions,
    size: Pair<Int, Int>?,
    wide: Boolean,
    resolution: String?,
    onChange: (RenderOptions) -> Unit,
) {
    val hint = remember(size, wide, resolution, effects.sr, effects.limit) {
        if (effects.sr == Upscaling.OFF) return@remember ""
        if (size == null) return@remember "仅在游戏分辨率低于显示区域时放大。"
        val plan = RenderOptions.preview(size.first, size.second, wide, resolution, effects.limit)
        when {
            plan != null -> {
                val ratio = String.format(Locale.ROOT, "%.2f", plan.outH.toDouble() / plan.h)
                val steps = plan.upscaleSteps().size
                val note = if (steps > 1) "分 $steps 次放大，开销较高。" else "最多放大到显示区域。"
                "${if (wide) "全屏" else ""}预计：${plan.w} × ${plan.h} → ${plan.outW} × ${plan.outH}（约 $ratio×）。$note"
            }
            wide -> "绘制层已达到屏幕尺寸，无需放大。"
            else -> "当前分辨率无需放大。可在下方选择较低的 16:9 分辨率并保存。"
        }
    }
    Card(colors = glassCardColors(), border = glassCardBorder()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text("画面增强", fontWeight = FontWeight.SemiBold)
            EffectPicker("抗锯齿", effects.aa, AntiAliasing.entries, { it.label }, {
                when (it) {
                    AntiAliasing.OFF -> "关闭"
                    AntiAliasing.FXAA_2 -> "${it.label} · 轻量"
                    AntiAliasing.FXAA -> "${it.label} · 均衡"
                    AntiAliasing.FXAA_8 -> "${it.label} · 更密的边缘采样"
                    AntiAliasing.SMAA -> "${it.label} · 保留细线"
                    AntiAliasing.SMAA_ULTRA -> "${it.label} · 更长的边缘搜索"
                }
            }) { onChange(effects.copy(aa = it)) }
            EffectPicker("超分辨率", effects.sr, Upscaling.entries, { it.label }, {
                when (it) {
                    Upscaling.OFF -> "关闭"
                    Upscaling.EASU -> "FSR 1 EASU · 边缘自适应放大"
                    Upscaling.SGSR -> "SGSR 1 · 移动端放大与锐化"
                }
            }) { onChange(effects.copy(sr = it)) }
            if (effects.sr != Upscaling.OFF) {
                EffectPicker("超分上限（每边）", effects.limit, UpscaleLimit.entries, { "${it.factor}×" }, {
                    when (it) {
                        UpscaleLimit.X2 -> "2× · 默认，单次放大"
                        UpscaleLimit.X4 -> "4× · 最多两次放大"
                        UpscaleLimit.X8 -> "8× · 最多三次，开销最高"
                    }
                }) { onChange(effects.copy(limit = it)) }
            }
            Text(
                buildString {
                    if (effects.aa.edgeTaps > 0) appendLine("点数指 FXAA 边缘滤波采样点，不是 MSAA 倍率。")
                    if (hint.isNotEmpty()) appendLine(hint)
                    append("下次启动生效，支持全屏。画面增强会增加 GPU 开销。")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun <T : Enum<T>> EffectPicker(
    title: String,
    selected: T,
    choices: List<T>,
    label: (T) -> String,
    detail: (T) -> String,
    onPick: (T) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        PickerButton(label(selected)) { picking = true }
    }
    if (picking) {
        val byName = choices.associateBy { it.name }
        ChoiceDialog(
            title = title, choices = byName.keys.toList(), selected = selected.name, extra = null,
            labelOf = { detail(byName.getValue(it)) },
            onPick = { picking = false; onPick(byName.getValue(it)) },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun FrameRateCard(
    support: FrameRate.Support,
    selected: Int,
    stockValue: String?,
    onChange: (Int) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    val stock = stockValue?.toIntOrNull()?.let { if (it == 0) 60 else 30 }
    val original = if (stock != null && support.targets.isNotEmpty()) "原版（$stock FPS）" else "原版"
    val active = selected in support.targets
    val hint = when {
        support.reason != null -> "${support.reason}，使用原版设置。"
        selected != 0 && !active -> "当前屏幕不支持 $selected FPS，下次启动使用原版设置。"
        else -> "下次启动生效。高帧率更耗电，实际帧率受系统刷新率和设备性能限制。"
    }
    Card(colors = glassCardColors(), border = glassCardBorder()) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("游戏帧率", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                if (support.targets.isEmpty()) {
                    Text("原版", style = MaterialTheme.typography.bodyMedium)
                } else {
                    PickerButton(if (active) "$selected FPS" else original) { picking = true }
                }
            }
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (picking) {
        ChoiceDialog(
            title = "目标帧率",
            choices = (listOf(0) + support.targets).map { it.toString() },
            selected = if (active) selected.toString() else "0",
            labelOf = { if (it == "0") original else "$it FPS" },
            extra = null,
            onPick = { picking = false; onChange(it.toInt()) },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun IntroSkipCard(
    state: AppViewModel.Opts,
    onToggle: (Boolean) -> Unit,
) {
    Card(colors = glassCardColors(), border = glassCardBorder()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("跳过开屏动画", style = MaterialTheme.typography.titleSmall)
                if (!state.introSkipAvailable) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "需要先导入数据包",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            CompactSwitch(
                checked = state.introSkipEnabled,
                enabled = state.introSkipAvailable && !state.saving,
                onCheckedChange = onToggle,
            )
        }
    }
}

@Composable
private fun InfoCard(
    state: AppViewModel.Opts,
    onReload: () -> Unit,
    onDump: () -> Unit,
    onRestoreLatest: () -> Unit,
    onShowRaw: () -> Unit,
) {
    Card(colors = glassCardColors(), border = glassCardBorder()) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text("设置文件", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                when {
                    state.loading -> "读取中…"
                    state.modifiedAt > 0 -> "最后修改 " +
                        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(state.modifiedAt)) +
                        " · ${state.raw.length} 字符"
                    else -> ""
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onReload) { Text("重新读取") }
                OutlinedButton(onClick = onRestoreLatest) {
                    Text(if (state.backups.isEmpty()) "还原备份" else "还原备份 ${state.backups.size}")
                }
                OutlinedButton(onClick = onDump) { Text("导出") }
            }
            TextButton(
                onClick = onShowRaw,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
            ) {
                Text("原始 JSON（高级）", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun OptionRow(
    opt: GameOptions.Option,
    value: String,
    presets: List<String>,
    presetLabels: Map<String, String>,
    onChange: (String) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(opt.label, style = MaterialTheme.typography.bodyMedium)
                if (opt.hint.isNotBlank()) {
                    Text(
                        opt.hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            when (opt.kind) {
                GameOptions.Kind.TOGGLE -> CompactSwitch(
                    checked = value.trim() == "1",
                    onCheckedChange = { onChange(if (it) "1" else "0") },
                )

                GameOptions.Kind.VOLUME -> Text(
                    "$value",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.width(38.dp),
                )

                GameOptions.Kind.INT -> Stepper(
                    value = value.toIntOrNull() ?: opt.min,
                    min = opt.min,
                    max = opt.max,
                    onChange = { onChange(it.toString()) },
                )

                GameOptions.Kind.TEXT -> PickerButton(
                    text = opt.labelOf(value),
                    onClick = { picking = true },
                )

                GameOptions.Kind.RESOLUTION -> PickerButton(
                    text = value,
                    onClick = { picking = true },
                )

                GameOptions.Kind.COMPLEX -> Text(
                    value,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (opt.kind == GameOptions.Kind.VOLUME) {
            Slider(
                value = (value.toIntOrNull() ?: 0).coerceIn(0, 100).toFloat(),
                onValueChange = { onChange(it.roundToInt().toString()) },
                valueRange = 0f..100f,
                steps = 19,
                modifier = Modifier.fillMaxWidth().padding(top = 0.dp),
            )
        }
    }

    if (picking) {
        val choices = when (opt.kind) {
            GameOptions.Kind.RESOLUTION -> presets
            else -> opt.choices
        }
        ChoiceDialog(
            title = opt.label,
            choices = choices,
            selected = value,
            labelOf = { presetLabels[it] ?: opt.labelOf(it) },
            // 当前值不在候选里（比如游戏以后加了新档位），补一行，别把用户的选择弄丢
            extra = value.takeIf { it.isNotBlank() && !choices.contains(it) },
            onPick = {
                picking = false
                onChange(it)
            },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun PickerButton(text: String, onClick: () -> Unit) {
    Row(
        Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
        Icon(
            Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Stepper(value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { if (value > min) onChange(value - 1) }, enabled = value > min) {
            Text("−", style = MaterialTheme.typography.titleMedium)
        }
        Text(
            "$value",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(20.dp),
        )
        TextButton(onClick = { if (value < max) onChange(value + 1) }, enabled = value < max) {
            Text("+", style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun ChoiceDialog(
    title: String,
    choices: List<String>,
    selected: String,
    labelOf: (String) -> String,
    extra: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                (listOfNotNull(extra) + choices).forEach { c ->
                    item(key = c) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onPick(c) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = c == selected, onClick = { onPick(c) })
                            Text(labelOf(c), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun RawDialog(text: String, onDismiss: () -> Unit, onApply: (String) -> Unit) {
    var draft by remember { mutableStateOf(text) }
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text("原始 JSON") },
        text = {
            Column {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                    textStyle = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onApply(draft) }) { Text("写回") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp),
    )
}
