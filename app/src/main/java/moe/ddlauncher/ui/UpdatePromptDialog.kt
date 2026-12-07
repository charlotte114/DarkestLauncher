package moe.ddlauncher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import moe.ddlauncher.LauncherUpdate

/**
 * 启动时的「发现新版本」提示。
 *
 * 三个出口：
 *  - 立即更新：直接走下载 + 系统安装器；
 *  - 以后再说：这次不装，下次启动还会提示；
 *  - 忽略这个版本：记下版本号，这个版本再也不弹（出了更新的版本会重新弹）。
 *
 * 按钮**没有**放进 AlertDialog 的 confirmButton / dismissButton：那两槽会被排进同一个
 * FlowRow，三个按钮在窄屏上会挤成两三行、字被压得换行。这里把按钮整块放进正文，
 * 每个占满一行、竖着排。
 */
@Composable
fun UpdatePromptDialog(
    release: LauncherUpdate.Release,
    currentVersion: String,
    downloading: Boolean,
    progress: Int?,
    onUpdate: () -> Unit,
    onLater: () -> Unit,
    onSkipVersion: () -> Unit,
) {
    androidx.compose.ui.window.Dialog(
        // 下载中别让返回键把弹窗关掉，进度就看不见了
        onDismissRequest = { if (!downloading) onLater() },
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
                Text(
                    "发现新版本 ${release.version}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(10.dp))

                // 说明文字单独可滚，按钮区固定，永远看得见
                Column(
                    Modifier
                        .heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "当前 $currentVersion → 最新 ${release.version}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (release.apkSize > 0) {
                        val mb = String.format(Locale.ROOT, "%.1f", release.apkSize / 1048576.0)
                        Text(
                            "安装包 $mb MB · 覆盖安装，不动数据包、mod 和存档",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val notes = release.notes.trim()
                    if (notes.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(notes.take(1500), style = MaterialTheme.typography.bodySmall)
                    }
                }

                if (downloading) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "正在下载${progress?.let { " $it%" } ?: "…"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { (progress ?: 0) / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(14.dp))

                // 竖排、等宽：每个按钮独占一行，不会被挤到换行
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onUpdate,
                        enabled = !downloading,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (downloading) "正在下载…" else "立即更新",
                            maxLines = 1,
                        )
                    }
                    OutlinedButton(
                        onClick = onLater,
                        enabled = !downloading,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("以后再说", maxLines = 1)
                    }
                    TextButton(
                        onClick = onSkipVersion,
                        enabled = !downloading,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "忽略这个版本",
                            maxLines = 1,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
