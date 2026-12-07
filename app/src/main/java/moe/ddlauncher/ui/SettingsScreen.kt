package moe.ddlauncher.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ddlauncher.About
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.ExitOverlay
import moe.ddlauncher.GamePadOverlay
import moe.ddlauncher.WattAccelerator
import moe.ddlauncher.DdLog

/**
 * 设置页：Steam 账号、下载、运行日志、关于，集中在一处。
 * 单独一屏而不是对话框，因为内容会越来越多（而且日志/账号都需要横向空间）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: AppViewModel.Ui,
    ws: AppViewModel.WorkshopState,
    onBack: () -> Unit,
    onKillGame: () -> Unit,
    onRemovePack: () -> Unit,
    onOverlayPermission: () -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onOpenWorkshop: () -> Unit,
    onSetChunks: (Int) -> Unit,
    onClearCache: () -> Unit,
    onLoadLauncherLog: () -> Unit,
    onLoadGameLog: () -> Unit,
    onLoadCrashLog: () -> Unit,
    onCloseLog: () -> Unit,
    onClearLogs: () -> Unit,
    onCheckLauncherUpdate: () -> Unit,
    onDownloadLauncherUpdate: () -> Unit,
    onClearSkippedUpdate: () -> Unit,
) {
    val ctx = LocalContext.current
    var showLog by remember { mutableStateOf(false) }
    var logBytes by remember { mutableStateOf(-1L) }
    // 从哪个按钮打开的日志面板，默认就选中那个标签
    var logTab by remember { mutableStateOf(0) }
    var confirmRemovePack by remember { mutableStateOf(false) }
    var overlayGranted by remember { mutableStateOf(ExitOverlay.canDraw(ctx)) }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayGranted = ExitOverlay.canDraw(ctx)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        logBytes = withContext(Dispatchers.IO) {
            runCatching { java.io.File(DdLog.path(ctx)).length() }.getOrDefault(-1L)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { SectionLabel("游戏") }
            item {
                Card {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        SettingActionRow(
                            title = "结束游戏",
                            subtitle = "直接结束游戏进程，回到启动器",
                            action = "结束",
                            enabled = state.packInstalled,
                            onClick = onKillGame,
                        )
                        HorizontalDivider(Modifier.padding(vertical = 10.dp))
                        SettingActionRow(
                            title = "删除数据包",
                            subtitle = if (state.packInstalled) {
                                "删除约 3.5 GB 游戏数据，mod 和存档保留"
                            } else {
                                "当前没有导入数据包"
                            },
                            action = "删除",
                            enabled = state.packInstalled,
                            danger = true,
                            onClick = { confirmRemovePack = true },
                        )
                        HorizontalDivider(Modifier.padding(vertical = 10.dp))
                        SettingActionRow(
                            title = "返回键退出确认",
                            subtitle = "游戏里按手机返回键，弹出「退出游戏？」确认框",
                            action = "已开启",
                            enabled = false,
                            onClick = {},
                        )
                        HorizontalDivider(Modifier.padding(vertical = 10.dp))
                        GamePadSettings(overlayGranted = overlayGranted)
                    }
                }
            }

            item { SectionLabel("STEAM 账号") }
            item {
                Card {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        if (ws.loggedIn) {
                            Text(
                                ws.accountName.ifBlank { "Steam 账号" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "已登录" + if (ws.steamId != 0L) " · SteamID ${ws.steamId}" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "搜索、读订阅、装「需拥有游戏」的 mod 都靠这个身份。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = onOpenWorkshop) { Text("去创意工坊") }
                                TextButton(onClick = onLogout) {
                                    Text("退出登录", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        } else {
                            Text(
                                "未登录",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "公开条目不登录也能搜、能下；登录后能读订阅、订阅 mod，「需拥有游戏」的条目也下得了。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = onLogin) { Text("登录 Steam") }
                        }
                    }
                }
            }

            item { SectionLabel("下载") }
            item {
                Card {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text("并发下载线程数", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "越大越快，但容易触发 Steam 限速；4 是稳态值。下次下载生效。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(2, 4, 6, 8).forEach { n ->
                                FilterChip(
                                    selected = ws.chunkConcurrency == n,
                                    onClick = { onSetChunks(n) },
                                    label = { Text("$n", style = MaterialTheme.typography.labelMedium) },
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "元数据语言：简体中文（工坊标题/简介优先给中文，作者没写就退回原文）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        val ctx = LocalContext.current
                        var wattOn by remember { mutableStateOf(WattAccelerator.isEnabled(ctx)) }
                        HorizontalDivider()
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Steam 加速通道（实验）", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "照搬 Watt Toolkit 的转发节点，给社区 / 商店接口 / 图片加速；" +
                                        "连不上会自动回退直连。工坊 mod 本体走 CDN，不走这条通道。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = wattOn,
                                onCheckedChange = {
                                    wattOn = it
                                    WattAccelerator.setEnabled(ctx, it)
                                },
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = {
                                onClearCache()
                            },
                            enabled = !state.cacheBusy,
                        ) {
                            Text(if (state.cacheBusy) "清理中…" else "清理下载缓存")
                        }
                        state.cacheNote?.let { msg ->
                            Spacer(Modifier.height(4.dp))
                            Text(
                                msg,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "只删临时解出来的文件（工坊下载缓存、更新包、导入临时包），已装进 mods 的不动。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item { SectionLabel("运行日志") }
            item {
                Card {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(
                            "进不去游戏、mod 没生效、下载报错，先看这里，不用连电脑。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                logTab = 0
                                showLog = true
                                onLoadLauncherLog()
                            }) { Text("启动器日志") }
                            OutlinedButton(onClick = {
                                logTab = 1
                                showLog = true
                                onLoadGameLog()
                            }) { Text("游戏日志") }
                            OutlinedButton(onClick = {
                                logTab = 2
                                showLog = true
                                onLoadCrashLog()
                            }) { Text("崩溃诊断") }
                        }
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (logBytes < 0) "日志文件还没生成"
                                else "当前大小 ${fmtBytes(logBytes)}，超过 512 KB 会自动转存一份 .old",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    onClearLogs()
                                    logBytes = 0
                                },
                            ) { Text("清空日志") }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "崩溃诊断会记录本次启用的 MOD、加载顺序、冲突，以及 FATAL/native 崩溃堆栈；" +
                                "游戏闪退后优先看这里。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item { SectionLabel("启动器更新") }
            item {
                Card {
                    val update = state.launcherUpdate
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text("检查启动器自身更新", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "从 GitHub Releases 获取最新版；下载完成后交给系统安装器覆盖安装。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                onClick = onCheckLauncherUpdate,
                                enabled = !update.busy,
                            ) {
                                Text(if (update.checking) "检查中…" else "检查更新")
                            }
                            if (update.release != null) {
                                Button(
                                    onClick = onDownloadLauncherUpdate,
                                    enabled = !update.busy,
                                ) {
                                    Text(
                                        when {
                                            update.readyPath != null -> "安装更新"
                                            update.downloading -> "下载中…"
                                            else -> "下载并安装"
                                        }
                                    )
                                }
                            }
                            TextButton(
                                onClick = {
                                    openLink(
                                        ctx,
                                        update.release?.pageUrl?.takeIf { it.isNotBlank() }
                                            ?: "${About.REPO}/releases",
                                    )
                                },
                            ) {
                                Text("发布页")
                            }
                        }
                        update.release?.let { release ->
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "最新版 ${release.version} · ${release.apkName}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        update.message?.let { message ->
                            Spacer(Modifier.height(6.dp))
                            Text(
                                message,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (update.isError) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        if (state.skipUpdateVersion.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "已忽略版本 ${state.skipUpdateVersion}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = onClearSkippedUpdate) {
                                    Text("恢复提示", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }

            item { SectionLabel("关于") }
            item {
                Card {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(
                            "Darkest 启动器",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            buildString {
                                append(state.versionName.ifBlank { "启动器" })
                                append(" · ")
                                append(
                                    when {
                                        !state.packInstalled -> "数据包未导入"
                                        state.gameVersion != null -> "游戏 ${state.gameVersion}"
                                        else -> "游戏版本未知"
                                    }
                                )
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "作者：${About.AUTHOR.ifBlank { "未填写" }}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (About.BILIBILI.isNotBlank()) {
                            Text(
                                "B 站：${About.BILIBILI}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (About.REPO.isNotBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "GitHub：",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                TextButton(
                                    onClick = { openLink(ctx, About.REPO) },
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                                ) {
                                    Text(
                                        About.REPO,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                        if (About.NOTE.isNotBlank()) {
                            Text(
                                About.NOTE,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (About.LINK.isNotBlank()) {
                            TextButton(
                                onClick = { openLink(ctx, About.LINK) },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                            ) {
                                Text(About.LINK, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(10.dp))
                        Text("致谢", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "· Apricityx / WorkshopAndroidDownloader —— 工坊协议与下载引擎",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "· ModinMobileSTS / Sts2MobileLauncher —— 存档快照与日志查看的思路（MIT）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "这个启动器不含游戏本体，数据包需要你自己导入。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showLog) {
        LogDialog(
            text = state.logText,
            busy = state.logBusy,
            onLoadLauncher = onLoadLauncherLog,
            onLoadGame = onLoadGameLog,
            onLoadCrash = onLoadCrashLog,
            initialTab = logTab,
            onDismiss = {
                showLog = false
                onCloseLog()
            },
        )
    }

    if (confirmRemovePack) {
        AlertDialog(
            onDismissRequest = { confirmRemovePack = false },
            title = { Text("删除数据包？") },
            text = { Text("会删掉 3.5 GB 的游戏本体数据，mod 和存档不动。之后可以再导入。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemovePack = false
                    onRemovePack()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemovePack = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SettingActionRow(
    title: String,
    subtitle: String,
    action: String,
    enabled: Boolean,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onClick, enabled = enabled) {
            Text(
                action,
                color = if (danger) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.4.sp,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 10.dp),
    )
}

private fun openLink(ctx: Context, url: String) {
    runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

/** 日志体积，给「运行日志」那张卡用 */
private fun fmtBytes(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1024 * 1024 -> "${n / 1024} KB"
    else -> String.format(java.util.Locale.US, "%.1f MB", n / 1048576.0)
}

/**
 * 虚拟手柄开关：总开关 + 三个分组（十字键 / ABXY / 肩键摇杆）。
 *
 * 手柄键位全部放在游戏画面两侧的黑边里，不挡画面。
 */
@Composable
private fun GamePadSettings(overlayGranted: Boolean) {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(GamePadOverlay.isEnabled(ctx)) }
    var dpad by remember { mutableStateOf(GamePadOverlay.dpadOn(ctx)) }
    var face by remember { mutableStateOf(GamePadOverlay.faceOn(ctx)) }
    var shoulder by remember { mutableStateOf(GamePadOverlay.shoulderOn(ctx)) }

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("虚拟手柄", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (on && overlayGranted) {
                        "已开启 · 十字键在左黑边，ABXY 在右黑边"
                    } else if (!overlayGranted) {
                        "需要「显示在其他应用上层」权限"
                    } else {
                        "游戏内用虚拟手柄操作，键位放在两侧黑边"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = on,
                enabled = overlayGranted,
                onCheckedChange = {
                    on = it
                    GamePadOverlay.setEnabled(ctx, it)
                },
            )
        }
        if (on) {
            Spacer(Modifier.height(8.dp))
            GamePadGroupRow("左摇杆", "方向 / 移动（可连续走）", dpad) {
                dpad = it
                GamePadOverlay.setDpad(ctx, it)
            }
            GamePadGroupRow("ABXY", "确认 / 取消 / 切换面板", face) {
                face = it
                GamePadOverlay.setFace(ctx, it)
            }
            GamePadGroupRow("肩键与摇杆", "L / R / ZL / ZR / 摇杆按下", shoulder) {
                shoulder = it
                GamePadOverlay.setShoulder(ctx, it)
            }
        }
    }
}

@Composable
private fun GamePadGroupRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(start = 12.dp, top = 2.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
