package moe.ddlauncher.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ddlauncher.About
import moe.ddlauncher.AppViewModel
import moe.ddlauncher.DdLog
import moe.ddlauncher.GamePadOverlay
import moe.ddlauncher.LogSource
import moe.ddlauncher.PadLayoutActivity
import moe.ddlauncher.R
import moe.ddlauncher.WattAccelerator

/**
 * 设置页：Steam 账号、游戏与手柄、下载、日志、更新、关于。
 * 版式是 Material You 的设置列表 —— 大标题顶栏 + 主色小节标题 + 色调卡片，
 * 每行「标题 / 状态 / 尾部控件」，不堆说明文字。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    onDisableSuspectMods: () -> Unit,
    onRestoreSuspectMods: () -> Unit,
    onCheckLauncherUpdate: () -> Unit,
    onDownloadLauncherUpdate: () -> Unit,
    onClearSkippedUpdate: () -> Unit,
) {
    val ctx = LocalContext.current
    var logTab by remember { mutableStateOf<LogSource?>(null) }
    var logBytes by remember { mutableStateOf(-1L) }
    var confirmRemovePack by remember { mutableStateOf(false) }

    LaunchedEffect(logTab) {
        if (logTab != null) return@LaunchedEffect
        logBytes = withContext(Dispatchers.IO) {
            runCatching { DdLog.bytes(ctx) }.getOrDefault(-1L)
        }
    }

    DdScaffold(title = "设置", onBack = onBack) { pad ->
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(pad),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { SectionHeader("Steam 账号") }
            item {
                SettingsGroup {
                    if (ws.loggedIn) {
                        SettingsRow(
                            title = ws.persona.ifBlank { ws.accountName }.ifBlank { "Steam 账号" },
                            subtitle = if (ws.steamId != 0L) "SteamID ${ws.steamId}" else "Steam",
                            leading = { SteamAvatar(ws) },
                            trailing = { StatusPill("已登录") },
                        )
                        SettingsDivider()
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = onOpenWorkshop) { Text("创意工坊") }
                            TextButton(onClick = onLogout) { Text("退出登录", color = dangerColor()) }
                        }
                    } else {
                        SettingsRow(
                            title = "未登录",
                            trailing = { Button(onClick = onLogin) { Text("登录 Steam") } },
                        )
                    }
                }
            }

            item { SectionHeader("游戏") }
            item {
                SettingsGroup {
                    SettingsRow(
                        title = "游戏数据",
                        subtitle = when {
                            state.packInstalled && state.packSize > 0 ->
                                "已导入 · 占用 ${fmtBytes(state.packSize)}"
                            state.packInstalled -> "已导入"
                            else -> "未导入"
                        },
                        trailing = {
                            TextButton(
                                onClick = { confirmRemovePack = true },
                                enabled = state.packInstalled,
                                colors = ButtonDefaults.textButtonColors(contentColor = dangerColor()),
                            ) { Text("删除") }
                        },
                    )
                    SettingsDivider()
                    GamePadSettings()
                }
            }

            item { SectionHeader("下载") }
            item {
                SettingsGroup {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text("并发下载线程", style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(10.dp))
                        val options = listOf(2, 4, 6, 8)
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            options.forEachIndexed { i, n ->
                                SegmentedButton(
                                    selected = ws.chunkConcurrency == n,
                                    onClick = { onSetChunks(n) },
                                    shape = SegmentedButtonDefaults.itemShape(index = i, count = options.size),
                                    label = { Text("$n") },
                                )
                            }
                        }
                    }
                    SettingsDivider()
                    var wattOn by remember { mutableStateOf(WattAccelerator.isEnabled(ctx)) }
                    SwitchRow(
                        title = "Steam 加速通道",
                        subtitle = "实验性",
                        checked = wattOn,
                        onCheckedChange = {
                            wattOn = it
                            WattAccelerator.setEnabled(ctx, it)
                        },
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = "下载缓存",
                        subtitle = state.cacheNote,
                        trailing = {
                            TextButton(onClick = onClearCache, enabled = !state.cacheBusy) {
                                Text(if (state.cacheBusy) "清理中…" else "清理")
                            }
                        },
                    )
                }
            }

            item { SectionHeader("运行日志") }
            item {
                SettingsGroup {
                    SettingsRow(
                        title = "启动器日志及历史",
                        subtitle = if (logBytes < 0) "容量未知" else fmtBytes(logBytes),
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LogButton("启动器", Modifier.weight(1f)) { logTab = LogSource.Launcher }
                        LogButton("游戏", Modifier.weight(1f)) { logTab = LogSource.Game }
                        LogButton("崩溃", Modifier.weight(1f)) { logTab = LogSource.Crash }
                    }
                }
            }

            item { SectionHeader("启动器更新") }
            item {
                val update = state.launcherUpdate
                SettingsGroup {
                    SettingsRow(
                        title = "当前版本",
                        subtitle = state.versionName.ifBlank { "—" },
                        trailing = {
                            OutlinedButton(
                                onClick = onCheckLauncherUpdate,
                                enabled = !update.busy,
                            ) { Text(if (update.checking) "检查中…" else "检查更新") }
                        },
                    )
                    update.release?.let { release ->
                        SettingsDivider()
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                StatusPill("新版本 ${release.version}")
                                Spacer(Modifier.weight(1f))
                                TextButton(
                                    onClick = {
                                        openLink(
                                            ctx,
                                            release.pageUrl.takeIf { it.isNotBlank() }
                                                ?: "${About.REPO}/releases",
                                        )
                                    },
                                ) { Text("发布页") }
                            }
                            Text(
                                release.apkName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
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
                        SettingsDivider()
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (update.isError) dangerColor()
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                    if (state.skipUpdateVersion.isNotBlank()) {
                        SettingsDivider()
                        SettingsRow(
                            title = "已忽略 ${state.skipUpdateVersion}",
                            trailing = {
                                TextButton(onClick = onClearSkippedUpdate) { Text("恢复提示") }
                            },
                        )
                    }
                }
            }

            item { SectionHeader("关于") }
            item {
                SettingsGroup {
                    AboutHeader(
                        versionName = state.versionName.ifBlank { "启动器" },
                        gameStatus = when {
                            !state.packInstalled -> "未导入本体"
                            state.gameVersion != null -> "游戏 ${state.gameVersion}"
                            else -> "游戏版本未知"
                        },
                        packInstalled = state.packInstalled,
                    )
                    SettingsDivider()
                    if (About.AUTHOR.isNotBlank()) SettingsRow("作者", subtitle = About.AUTHOR)
                    if (About.BILIBILI.isNotBlank()) SettingsRow("B 站", subtitle = About.BILIBILI)
                    if (About.REPO.isNotBlank()) {
                        LinkRow("GitHub", About.REPO) { openLink(ctx, About.REPO) }
                    }
                    if (About.LINK.isNotBlank()) {
                        LinkRow("链接", About.LINK) { openLink(ctx, About.LINK) }
                    }
                    SettingsDivider()
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text(
                            "致谢",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(8.dp))
                        CreditLine("Apricityx / WorkshopAndroidDownloader", "工坊协议与下载引擎")
                        Spacer(Modifier.height(10.dp))
                        CreditLine("ModinMobileSTS / Sts2MobileLauncher", "存档快照与日志查看思路（MIT）")
                    }
                }
            }
        }
    }

    logTab?.let { source ->
        LogDialog(
            state = state,
            initialTab = source,
            onDisableSuspects = onDisableSuspectMods,
            onRestoreSuspects = onRestoreSuspectMods,
            onDismiss = { logTab = null },
        )
    }

    if (confirmRemovePack) {
        AlertDialog(
            onDismissRequest = { confirmRemovePack = false },
            title = { Text("删除数据包？") },
            text = { Text("会删掉游戏本体数据，mod 和存档不动。之后可以再导入。") },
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
private fun SteamAvatar(ws: AppViewModel.WorkshopState) {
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
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun LogButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
    ) {
        Text(label, maxLines = 1)
    }
}

/** 关于页的抬头：图标 + 名称 + 版本胶囊。胶囊会换行，不会被挤出卡片 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AboutHeader(versionName: String, gameStatus: String, packInstalled: Boolean) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 24.dp, bottom = 18.dp, start = 16.dp, end = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painter = painterResource(R.mipmap.ic_launcher),
            contentDescription = null,
            modifier = Modifier
                .size(64.dp)
                .clip(MaterialTheme.shapes.large),
            contentScale = ContentScale.Crop,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "Darkest 启动器",
            style = MaterialTheme.typography.titleLarge,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StatusPill(versionName)
            StatusPill(gameStatus, positive = packInstalled)
        }
    }
}

/** 外链行：标题 + 地址（可换行）+ 跳转图标，整行可点 */
@Composable
private fun LinkRow(label: String, url: String, onClick: () -> Unit) {
    SettingsRow(
        title = label,
        subtitle = url,
        onClick = onClick,
        trailing = {
            Icon(
                Icons.AutoMirrored.Filled.ExitToApp,
                contentDescription = "打开链接",
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

@Composable
private fun CreditLine(name: String, role: String) {
    Text(name, style = MaterialTheme.typography.bodyMedium)
    Text(
        role,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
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

    SwitchRow(
        title = "虚拟手柄",
        checked = on,
        onCheckedChange = {
            on = it
            GamePadOverlay.setEnabled(ctx, it)
        },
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
