package moe.ddlauncher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
    AlertDialog(
        // 下载中别让返回键把弹窗关掉，进度就看不见了
        onDismissRequest = { if (!downloading) onLater() },
        title = { Text("发现新版本 ${release.version}") },
        text = {
            Column(
                Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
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
                    Text(
                        notes.take(1200),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (downloading) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "正在下载${progress?.let { " $it%" } ?: "…"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onUpdate, enabled = !downloading) {
                Text(if (downloading) "下载中…" else "立即更新")
            }
        },
        dismissButton = {
            Column {
                TextButton(onClick = onLater, enabled = !downloading) { Text("以后再说") }
                TextButton(onClick = onSkipVersion, enabled = !downloading) {
                    Text("忽略这个版本")
                }
            }
        },
    )
}
