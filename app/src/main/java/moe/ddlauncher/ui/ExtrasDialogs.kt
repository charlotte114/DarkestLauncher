package moe.ddlauncher.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ddlauncher.Game
import moe.ddlauncher.ModsBackup
import moe.ddlauncher.SaveRepo

/**
 * 存档备份面板。存档在 Android/data/<包名> 下，第三方文件管理器碰不到，
 * 所以备份/还原只能由 App 自己做（思路来自 Sts2MobileLauncher 的存档快照）。
 */
@Composable
fun SaveDialog(
    snapshots: List<SaveRepo.Snapshot>,
    busy: Boolean,
    onBackup: () -> Unit,
    onImportSave: () -> Unit,
    onRestore: (String) -> Unit,
    onDelete: (String) -> Unit,
    onWipe: () -> Unit,
    onExport: (String) -> Unit,
    onExportDefault: (String) -> Unit,
    exportNote: String?,
    onDismiss: () -> Unit,
) {
    var pendingRestore by remember { mutableStateOf<SaveRepo.Snapshot?>(null) }
    var pendingWipe by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("存档备份", fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                Text(
                    "备份存在 ${SaveRepo.snapDir().absolutePath.replace("/storage/emulated/0", "内部存储")}，" +
                        "卸载 App 也不会跟着删。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "游戏存档：…/files/nx/save",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = onBackup,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.height(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("立即备份当前存档")
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onImportSave,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("从 zip 导入存档")
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "选一个存档 zip（别人给的、电脑上拷的、网盘下的都行）。导入前会自动把现在的存档" +
                        "备份一份，导入的包也会留在下面的列表里。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { snapshots.firstOrNull()?.let { onExportDefault(it.id) } },
                        enabled = !busy && snapshots.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) { Text("最新备份导出到 Download", style = MaterialTheme.typography.labelMedium) }
                    OutlinedButton(
                        onClick = { snapshots.firstOrNull()?.let { onExport(it.id) } },
                        enabled = !busy && snapshots.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) { Text("选文件夹导出", style = MaterialTheme.typography.labelMedium) }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { pendingWipe = true },
                    enabled = !busy && snapshots.size >= 2,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "一键清空备份历史",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    "删掉旧的历史快照，只保留最新一份备份。" +
                        "游戏当前存档（…/files/nx/save）完全不受影响。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!exportNote.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        exportNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(12.dp))
                if (snapshots.isEmpty()) {
                    Text(
                        if (Game.saveDir().isDirectory) "还没有备份过"
                        else "还没开始过游戏（找不到存档目录），进一次游戏再来备份",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        items(snapshots, key = { it.id }) { s ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(s.timeText, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            "${s.reasonText} · ${SaveRepo.sizeText(s.sizeBytes)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    TextButton(
                                        onClick = { onExport(s.id) },
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 4.dp),
                                    ) { Text("导出", style = MaterialTheme.typography.labelSmall) }
                                    TextButton(
                                        onClick = { pendingRestore = s },
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 4.dp),
                                    ) { Text("还原", style = MaterialTheme.typography.labelSmall) }
                                    TextButton(
                                        onClick = { onDelete(s.id) },
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 4.dp),
                                    ) {
                                        Text("删除", style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error)
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )

    pendingRestore?.let { snap ->
        AlertDialog(
            onDismissRequest = { pendingRestore = null },
            title = { Text("还原存档？") },
            text = {
                Text(
                    "会用 ${snap.timeText} 的备份覆盖当前存档。\n" +
                        "覆盖前会自动把现在的存档另存一份，不怕点错。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRestore = null
                    onRestore(snap.id)
                }) { Text("还原") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestore = null }) { Text("取消") }
            },
        )
    }

    if (pendingWipe) {
        AlertDialog(
            onDismissRequest = { pendingWipe = false },
            title = { Text("清空备份历史？") },
            text = {
                Text(
                    "会删掉 ${snapshots.size - 1} 份历史快照，只保留最新一份（${snapshots.first().timeText}）。\n" +
                        "游戏当前存档不受影响，备份列表里随时可以还原。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingWipe = false
                    onWipe()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingWipe = false }) { Text("取消") }
            },
        )
    }
}

/** Mods 备份面板：mods 在 media 目录，卸载会被连删（丢过一次 14 个 mod），备份到 Documents/DarkestMods */
@Composable
fun ModsBackupDialog(
    snapshots: List<ModsBackup.Snapshot>,
    busy: Boolean,
    onBackup: () -> Unit,
    onRestore: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var pendingRestore by remember { mutableStateOf<ModsBackup.Snapshot?>(null) }
    var pendingDelete by remember { mutableStateOf<ModsBackup.Snapshot?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mods 备份", fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                Text(
                    "备份存在 ${ModsBackup.snapDir().absolutePath.replace("/storage/emulated/0", "内部存储")}，" +
                        "卸载 App 不会跟着删，最多留 5 份。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "备份包含全部 mod 文件和转换指纹（.port-switch），还原后不用重新转换。" +
                        "还原前先关掉游戏，否则文件被占用会失败。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = onBackup, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.height(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("立即备份全部 mods")
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (snapshots.isEmpty()) {
                    Text(
                        "还没有备份过",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        items(snapshots, key = { it.id }) { s ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(s.timeText, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            SaveRepo.sizeText(s.sizeBytes),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    TextButton(
                                        onClick = { pendingRestore = s },
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 4.dp),
                                    ) { Text("还原", style = MaterialTheme.typography.labelSmall) }
                                    TextButton(
                                        onClick = { pendingDelete = s },
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 4.dp),
                                    ) {
                                        Text("删除", style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error)
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )

    pendingRestore?.let { snap ->
        AlertDialog(
            onDismissRequest = { pendingRestore = null },
            title = { Text("还原 mods？") },
            text = {
                Text(
                    "会用 ${snap.timeText} 的备份替换当前 mods 目录。\n" +
                        "还原前请先关掉游戏；还原完启动器会重新扫一遍 mod 列表。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRestore = null
                    onRestore(snap.id)
                }) { Text("还原") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestore = null }) { Text("取消") }
            },
        )
    }

    pendingDelete?.let { snap ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除备份？") },
            text = {
                Text("删掉 ${snap.timeText} 的 mods 备份（${SaveRepo.sizeText(snap.sizeBytes)}）。游戏里的 mods 不受影响。")
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    onDelete(snap.id)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }
}

/** 日志面板：启动器自己的落盘日志 / 本进程的 logcat（`nx:` 那批就在里面） */
@Composable
fun LogDialog(
    text: String?,
    busy: Boolean,
    onLoadLauncher: () -> Unit,
    onLoadGame: () -> Unit,
    onLoadCrash: () -> Unit,
    onDismiss: () -> Unit,
    /** 打开时默认选中哪一份：0 启动器 / 1 游戏 / 2 崩溃诊断 */
    initialTab: Int = 0,
) {
    // 记录当前在看哪一份，好高亮选中的按钮
    var tab by remember(initialTab) { mutableStateOf(initialTab) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("运行日志", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                // 三个按钮等宽平分整行。以前是按内容宽度排在一行，
                // 窄屏上「崩溃诊断」被挤得一个字一行，看着像个竖条。
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LogTabButton("启动器日志", selected = tab == 0, enabled = !busy, modifier = Modifier.weight(1f)) {
                        tab = 0
                        onLoadLauncher()
                    }
                    LogTabButton("游戏日志", selected = tab == 1, enabled = !busy, modifier = Modifier.weight(1f)) {
                        tab = 1
                        onLoadGame()
                    }
                    LogTabButton("崩溃诊断", selected = tab == 2, enabled = !busy, modifier = Modifier.weight(1f)) {
                        tab = 2
                        onLoadCrash()
                    }
                }
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    // 给一个足够高的阅读区：以前只有 max、没有 min，内容少时框会塌成一条
                    modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 460.dp),
                ) {
                    Box(Modifier.padding(8.dp).fillMaxWidth()) {
                        when {
                            busy -> Text("读取中…", style = MaterialTheme.typography.bodySmall)
                            text.isNullOrEmpty() -> Text(
                                "闪退时点「崩溃诊断」：会整理本次启用的 MOD、加载顺序、冲突、" +
                                    "FATAL/native 崩溃堆栈，并对比上次正常退出标出新增或版本变化的 MOD。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            else -> LogText(text)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

/** 日志面板顶部那个等宽小按钮，选中态用实心背景标出来 */@Composable
private fun LogTabButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val container = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    Surface(
        color = container,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.clickable(enabled = enabled, onClick = onClick),
    ) {
        Box(
            Modifier.padding(vertical = 8.dp, horizontal = 4.dp).fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                color = if (enabled) {
                    if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                },
            )
        }
    }
}

/**
 * 日志正文。等宽小字、可上下滚。
 *
 * 崩溃诊断里有很长的堆栈行和文件路径，这里让它横向也能滑（而不是硬换行把一行折成七八行），
 * 但默认仍按宽度换行——窄屏上大部分内容才看得见。
 */
@Composable
private fun LogText(text: String) {
    val hScroll = rememberScrollState()
    val vScroll = rememberScrollState()
    Text(
        text,
        style = MaterialTheme.typography.labelSmall.copy(
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            lineHeight = 14.sp,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(hScroll)
            .verticalScroll(vScroll),
    )
}
