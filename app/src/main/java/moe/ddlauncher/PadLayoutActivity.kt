package moe.ddlauncher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import moe.ddlauncher.ui.DDLTheme
import kotlin.math.min

/**
 * 手柄布局编辑器：横屏、全屏，直接拖动方向键 / ABXY / 肩键到顺手的位置。
 *
 * 背景画一块 16:9 的画面框，和游戏实际画面比例一致，方便避开游戏 UI。
 * 保存后写进 [GamePadOverlay] 的偏好，游戏里的手柄立即按新布局重排。
 */
class PadLayoutActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        setContent {
            DDLTheme {
                val ctx = LocalContext.current
                val initial = remember { GamePadOverlay.config(ctx) }
                val padHolder = remember { arrayOfNulls<GamePadView>(1) }
                var scale by remember { mutableFloatStateOf(initial.scale) }
                var alpha by remember { mutableFloatStateOf(initial.alpha) }

                BackHandler { finish() }

                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color(0xFF060D0F)),
                ) {
                    // 16:9 游戏画面示意，和实际游戏画面比例一致
                    Canvas(Modifier.fillMaxSize()) {
                        val pictureW = min(size.width, size.height * 16f / 9f)
                        val left = (size.width - pictureW) / 2f
                        drawRect(
                            color = Color(0xFF0C1719),
                            topLeft = Offset(left, 0f),
                            size = Size(pictureW, size.height),
                        )
                        drawRect(
                            color = Color(0xFF2E6B66).copy(alpha = 0.45f),
                            topLeft = Offset(left, 0f),
                            size = Size(pictureW, size.height),
                            style = Stroke(1.dp.toPx()),
                        )
                    }

                    AndroidView(
                        factory = { c ->
                            GamePadView(c).also { view ->
                                view.editMode = true
                                view.applyConfig(initial.copy(stick = true, face = true, shoulder = true))
                                padHolder[0] = view
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )

                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(top = 8.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xE60B1A1C))
                            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(18.dp))
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("大小", fontSize = 13.sp, color = Color(0xFFB8D8D4))
                        Slider(
                            value = scale,
                            onValueChange = {
                                scale = it
                                padHolder[0]?.setScale(it)
                            },
                            valueRange = 0.7f..1.5f,
                            modifier = Modifier.width(110.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("可见度", fontSize = 13.sp, color = Color(0xFFB8D8D4))
                        Slider(
                            value = alpha,
                            onValueChange = {
                                alpha = it
                                padHolder[0]?.setPadAlpha(it)
                            },
                            valueRange = 0.35f..1f,
                            modifier = Modifier.width(100.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        TextButton(onClick = { finish() }) {
                            Text("取消")
                        }
                        TextButton(onClick = {
                            val cur = padHolder[0] ?: return@TextButton
                            cur.applyConfig(
                                PadConfig(
                                    stick = true,
                                    face = true,
                                    shoulder = true,
                                    haptics = initial.haptics,
                                ),
                            )
                            scale = 1f
                            alpha = 1f
                        }) {
                            Text("重置")
                        }
                        TextButton(onClick = {
                            val cur = padHolder[0] ?: return@TextButton
                            val c = cur.snapshot()
                            cur.applyConfig(
                                c.copy(
                                    stickX = 1f - c.faceX,
                                    stickY = c.faceY,
                                    faceX = 1f - c.stickX,
                                    faceY = c.stickY,
                                ),
                            )
                        }) {
                            Text("互换左右")
                        }
                        Button(onClick = {
                            val cur = padHolder[0] ?: return@Button
                            GamePadOverlay.saveConfig(
                                ctx,
                                cur.snapshot().copy(
                                    stick = initial.stick,
                                    face = initial.face,
                                    shoulder = initial.shoulder,
                                    haptics = initial.haptics,
                                ),
                            )
                            finish()
                        }) {
                            Text("保存")
                        }
                    }
                }
            }
        }
    }
}