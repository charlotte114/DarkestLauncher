package moe.ddlauncher.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ddlauncher.About
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.DdLog
import moe.ddlauncher.ExitOverlay
import moe.ddlauncher.GamePadOverlay
import moe.ddlauncher.PadLayoutActivity
import moe.ddlauncher.R
import moe.ddlauncher.WattAccelerator

/**
 * 设置页：概览、游戏与手柄、Steam 账号、下载、日志、更新、关于。
 * 版式统一为「小节标题 + 卡片 + 分隔行」，靠结构与留白撑起密度，不堆说明文字。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: AppViewModel.Ui,
    ws: AppViewModel.WorkshopState,
    onBack: () -> Unit,
    onRemovePack: () -> Unit,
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
    onExportCrashLog: () -> Unit,
    onDisableSuspectMods: () -> Unit,
    onRestoreSuspectMods: () -> Unit,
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

    LaunchedEffect(Unit) {
        logBytes = withContext(Dispatchers.IO) {
            runCatching { java.io.File(DdLog.path(ctx)).length() }.getOrDefault(-1L)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                title = {
                    Text(
                        "设置",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                },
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
            contentPadding = PaddingValues(top = 2.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { SectionLabel("STEAM 账号") }
            item {
                SettingCard {
                    if (ws.loggedIn) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (ws.avatarUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = ws.avatarUrl,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    // 头像还没拉到（没网 / 加速通道不可用）时退回首字母
                                    Text(
                                        ws.persona.ifBlank { ws.accountName }.trim()
                                            .take(1).uppercase().ifBlank { "S" },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        ws.persona.ifBlank { ws.accountName }.ifBlank { "Steam 账号" },
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    StatusPill("已登录", positive = true)
                                }
                                Text(
                                    if (ws.steamId != 0L) "SteamID ${ws.steamId}" else "Steam",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                        RowDivider()
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(onClick = onOpenWorkshop) { Text("创意工坊") }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = onLogout) {
                                Text("退出登录", color = dangerColor())
                            }
                        }
                    } else {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("未登录", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "登录后可浏览与订阅创意工坊",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Button(onClick = onLogin) { Text("登录 Steam") }
                        }
                    }
                }
            }

            item { SectionLabel("游戏") }
            item {
                SettingCard {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "游戏数据",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Spacer(Modifier.width(8.dp))
                                StatusPill(
                                    if (state.packInstalled) "已导入" else "未导入",
                                    positive = state.packInstalled,
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                when {
                                    state.packInstalled && state.packSize > 0 ->
                                        "占用 ${fmtBytes(state.packSize)}"
                                    state.packInstalled -> "本体已就绪"
                                    else -> "尚未导入"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = { confirmRemovePack = true },
                            enabled = state.packInstalled,
                        ) {
                            Text(
                                "删除",
                                color = if (state.packInstalled) {
                                    dangerColor()
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                    RowDivider()
                    GamePadSettings()
                }
            }

            item { SectionLabel("下载") }
            item {
                SettingCard {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Text(
                            "并发下载线程",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(32.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                                .padding(3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            listOf(2, 4, 6, 8).forEachIndexed { i, n ->
                                val selected = ws.chunkConcurrency == n
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .padding(end = if (i != 3) 2.dp else 0.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                            else Color.Transparent
                                        )
                                        .clickable { onSetChunks(n) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "$n",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                                    )
                                }
                            }
                        }
                    }
                    RowDivider()
                    var wattOn by remember { mutableStateOf(WattAccelerator.isEnabled(ctx)) }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Steam 加速通道", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "实验性",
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
                    RowDivider()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("下载缓存", style = MaterialTheme.typography.titleSmall)
                            state.cacheNote?.let { msg ->
                                Text(
                                    msg,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        TextButton(onClick = onClearCache, enabled = !state.cacheBusy) {
                            Text(if (state.cacheBusy) "清理中…" else "清理")
                        }
                    }
                }
            }

            item { SectionLabel("运行日志") }
            item {
                SettingCard {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "日志文件",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                if (logBytes < 0) "尚未生成" else fmtBytes(logBytes),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(6.dp))
                            // 清空收进标题行，不再单独占一行
                            TextButton(
                                onClick = {
                                    onClearLogs()
                                    logBytes = 0
                                },
                                modifier = Modifier.height(30.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text(
                                    "清空",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LogButton("启动器", Modifier.weight(1f)) {
                                logTab = 0
                                showLog = true
                                onLoadLauncherLog()
                            }
                            LogButton("游戏", Modifier.weight(1f)) {
                                logTab = 1
                                showLog = true
                                onLoadGameLog()
                            }
                            LogButton("崩溃", Modifier.weight(1f)) {
                                logTab = 2
                                showLog = true
                                onLoadCrashLog()
                            }
                        }
                    }
                }
            }

            item { SectionLabel("启动器更新") }
            item {
                val update = state.launcherUpdate
                SettingCard {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("当前版本", style = MaterialTheme.typography.titleSmall)
                            Text(
                                state.versionName.ifBlank { "—" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            onClick = onCheckLauncherUpdate,
                            enabled = !update.busy,
                        ) {
                            Text(if (update.checking) "检查中…" else "检查更新")
                        }
                    }
                    update.release?.let { release ->
                        RowDivider()
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                StatusPill("新版本 ${release.version}", positive = true)
                                Spacer(Modifier.weight(1f))
                                TextButton(
                                    onClick = {
                                        openLink(
                                            ctx,
                                            release.pageUrl.takeIf { it.isNotBlank() }
                                                ?: "${About.REPO}/releases",
                                        )
                                    },
                                ) {
                                    Text(
                                        "发布页",
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                            Text(
                                release.apkName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(
                                onClick = onDownloadLauncherUpdate,
                                enabled = !update.busy,
                                modifier = Modifier.fillMaxWidth(),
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
                    }
                    update.message?.let { message ->
                        RowDivider()
                        Text(
                            message,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (update.isError) {
                                dangerColor()
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                    if (state.skipUpdateVersion.isNotBlank()) {
                        RowDivider()
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "已忽略 ${state.skipUpdateVersion}",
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

            item { SectionLabel("关于") }
            item {
                SettingCard {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 22.dp, bottom = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Image(
                            painter = painterResource(R.mipmap.ic_launcher),
                            contentDescription = null,
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(14.dp)),
                            contentScale = ContentScale.Crop,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Darkest 启动器",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatusPill(state.versionName.ifBlank { "启动器" }, positive = true)
                            StatusPill(
                                when {
                                    !state.packInstalled -> "未导入本体"
                                    state.gameVersion != null -> "游戏 ${state.gameVersion}"
                                    else -> "游戏版本未知"
                                },
                                positive = false,
                            )
                        }
                    }
                    RowDivider()
                    if (About.AUTHOR.isNotBlank()) {
                        AboutValueRow("作者", About.AUTHOR)
                    }
                    if (About.BILIBILI.isNotBlank()) {
                        AboutValueRow("B 站", About.BILIBILI)
                    }
                    if (About.REPO.isNotBlank()) {
                        AboutLinkRow("GitHub", About.REPO) { openLink(ctx, About.REPO) }
                    }
                    if (About.LINK.isNotBlank()) {
                        AboutLinkRow("链接", About.LINK) { openLink(ctx, About.LINK) }
                    }
                    RowDivider()
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text(
                            "致谢",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(6.dp))
                        CreditLine(
                            "Apricityx / WorkshopAndroidDownloader",
                            "工坊协议与下载引擎",
                        )
                        Spacer(Modifier.height(8.dp))
                        CreditLine(
                            "ModinMobileSTS / Sts2MobileLauncher",
                            "存档快照与日志查看思路（MIT）",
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
            onExport = onExportCrashLog,
            onDisableSuspects = onDisableSuspectMods,
            onRestoreSuspects = onRestoreSuspectMods,
            onDismiss = {
                showLog = false
                onCloseLog()
            },
        )
    }

    if (confirmRemovePack) {
        GlassDialog(
            onDismissRequest = { confirmRemovePack = false },
            title = { Text("删除数据包？") },
            text = { Text("会删掉 3.5 GB 的游戏本体数据，mod 和存档不动。之后可以再导入。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemovePack = false
                    onRemovePack()
                }) { Text("删除", color = dangerColor()) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemovePack = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SettingCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = glassCardColors(),
        border = glassCardBorder(),
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
    )
}

@Composable
private fun StatusPill(text: String, positive: Boolean) {
    val bg = if (positive) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val fg = if (positive) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = fg,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun LogButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun AboutValueRow(label: String, value: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            value,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AboutLinkRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            value,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
    }
}

@Composable
private fun CreditLine(name: String, role: String) {
    Text(name, style = MaterialTheme.typography.bodySmall)
    Text(
        role,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.4.sp,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 14.dp),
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
    n < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", n / 1048576.0)
    else -> String.format(java.util.Locale.US, "%.2f GB", n / 1073741824.0)
}

/**
 * 虚拟手柄开关：总开关 + 三个分组（方向键 / ABXY / 肩键）+ 震动。
 * 手柄直接画在游戏窗口里，不需要悬浮窗权限。
 */
@Composable
private fun GamePadSettings() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(GamePadOverlay.isEnabled(ctx)) }
    var stick by remember { mutableStateOf(GamePadOverlay.dpadOn(ctx)) }
    var face by remember { mutableStateOf(GamePadOverlay.faceOn(ctx)) }
    var shoulder by remember { mutableStateOf(GamePadOverlay.shoulderOn(ctx)) }
    var haptics by remember { mutableStateOf(GamePadOverlay.hapticsOn(ctx)) }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("虚拟手柄", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.weight(1f))
            Switch(
                checked = on,
                onCheckedChange = {
                    on = it
                    GamePadOverlay.setEnabled(ctx, it)
                },
            )
        }
        if (on) {
            GamePadGroupRow("方向键", stick) {
                stick = it
                GamePadOverlay.setDpad(ctx, it)
            }
            GamePadGroupRow("ABXY", face) {
                face = it
                GamePadOverlay.setFace(ctx, it)
            }
            GamePadGroupRow("肩键", shoulder) {
                shoulder = it
                GamePadOverlay.setShoulder(ctx, it)
            }
            GamePadGroupRow("震动反馈", haptics) {
                haptics = it
                GamePadOverlay.setHaptics(ctx, it)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("布局与大小", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = {
                    ctx.startActivity(Intent(ctx, PadLayoutActivity::class.java))
                }) { Text("调整") }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun GamePadGroupRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 30.dp, end = 16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
