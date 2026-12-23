package moe.ddlauncher.ui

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import moe.ddlauncher.About

/**
 * 首次安装后的醒目提醒：本软件免费开源，花钱买到的请尽快退款。
 *
 * 必须点按钮确认后才能关闭，确保第一次打开的人能看到；
 * 确认一次后不再打扰（覆盖升级不重复弹，卸载重装后会再弹）。
 */
@Composable
fun FirstRunNoticeDialog(onConfirm: () -> Unit) {
    val repo = About.REPO.trim()
        .removePrefix("https://")
        .removePrefix("http://")
        .trimEnd('/')
    val bilibili = About.BILIBILI.trim()

    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
                Text(
                    "重要提醒",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "本软件完全免费，请勿付费购买",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(12.dp))

                // 正文单独可滚，按钮固定在底部，矮屏和大字号下也能看全
                Column(
                    Modifier
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "Darkest 启动器是免费开源项目，官方发布渠道只有 GitHub 和作者 B 站，" +
                            "从未授权任何人在闲鱼等二手平台售卖，也没有付费版、激活码或「内部渠道」。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "如果你是花钱买到的：",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "· 请立即在购买平台申请退款；尚未确认收货的，先不要确认收货。\n" +
                            "· 倒卖者与作者无关，作者对其售卖行为及由此产生的一切后果概不负责，也不提供任何售后。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "官方渠道（谨防假冒）",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(2.dp))
                    if (repo.isNotEmpty()) {
                        Text(
                            "GitHub：$repo",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (bilibili.isNotEmpty()) {
                        Text(
                            "B 站：$bilibili",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onConfirm,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("我知道了，继续使用", maxLines = 1)
                }
            }
        }
    }
}
