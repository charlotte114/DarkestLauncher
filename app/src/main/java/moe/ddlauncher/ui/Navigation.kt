package moe.ddlauncher.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** 底部导航栏的三个平级主目的地。 */
enum class DdDestination { Saves, Library, Workshop }

/**
 * Material You 底部胶囊指示器导航栏：存档 / MOD 库 / 创意工坊。
 * 当前页面对应的胶囊用 primaryContainer，工坊有后台下载时图标右上角挂一颗小圆点。
 */
@Composable
fun DdBottomNavigationBar(
    current: DdDestination,
    onSelect: (DdDestination) -> Unit,
    workshopDownloading: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        HorizontalDivider(color = colors.outlineVariant)
        NavigationBar(
            containerColor = colors.surface,
            tonalElevation = 0.dp,
        ) {
            val itemColors = NavigationBarItemDefaults.colors(
                indicatorColor = colors.primaryContainer,
                selectedIconColor = colors.onPrimaryContainer,
                selectedTextColor = colors.primary,
                unselectedIconColor = colors.onSurfaceVariant,
                unselectedTextColor = colors.onSurfaceVariant,
            )
            DdNavItem(
                selected = current == DdDestination.Saves,
                onClick = { onSelect(DdDestination.Saves) },
                label = "存档",
                badgeDot = false,
                kind = DdDestination.Saves,
                colors = itemColors,
            )
            DdNavItem(
                selected = current == DdDestination.Library,
                onClick = { onSelect(DdDestination.Library) },
                label = "MOD 库",
                badgeDot = false,
                kind = DdDestination.Library,
                colors = itemColors,
            )
            DdNavItem(
                selected = current == DdDestination.Workshop,
                onClick = { onSelect(DdDestination.Workshop) },
                label = "创意工坊",
                badgeDot = workshopDownloading,
                kind = DdDestination.Workshop,
                colors = itemColors,
            )
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.DdNavItem(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    badgeDot: Boolean,
    kind: DdDestination,
    colors: androidx.compose.material3.NavigationBarItemColors,
) {
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = {
            if (badgeDot) {
                BadgedBox(badge = { Badge() }) {
                    DdNavGlyph(kind = kind, selected = selected, tint = LocalContentColor.current)
                }
            } else {
                DdNavGlyph(kind = kind, selected = selected, tint = LocalContentColor.current)
            }
        },
        label = {
            Text(
                label,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
            )
        },
        colors = colors,
        alwaysShowLabel = true,
    )
}

/** 与 Material Symbols 风格一致的圆角线性/填充图标（24dp 画布），选中态自动实心化。 */
@Composable
private fun DdNavGlyph(kind: DdDestination, selected: Boolean, tint: Color) {
    Canvas(Modifier.size(24.dp)) {
        val u = size.minDimension / 24f
        val sw = (if (selected) 2.05f else 1.8f) * u
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (kind) {
            DdDestination.Saves -> {
                // 圆角小房子（存档大本营）
                val p = Path().apply {
                    moveTo(12f * u, 3.2f * u)
                    lineTo(20.6f * u, 9.9f * u)
                    lineTo(18.6f * u, 9.9f * u)
                    lineTo(18.6f * u, 19.8f * u)
                    lineTo(5.4f * u, 19.8f * u)
                    lineTo(5.4f * u, 9.9f * u)
                    lineTo(3.4f * u, 9.9f * u)
                    close()
                    if (selected) {
                        // EvenOdd 挖出小门洞，保留背景通透感
                        moveTo(10.1f * u, 14.6f * u)
                        lineTo(13.9f * u, 14.6f * u)
                        lineTo(13.9f * u, 19.8f * u)
                        lineTo(10.1f * u, 19.8f * u)
                        close()
                    }
                }
                if (selected) {
                    p.fillType = PathFillType.EvenOdd
                    drawPath(p, tint)
                } else {
                    // 空心轮廓：屋顶 + 左右墙
                    val roof = Path().apply {
                        moveTo(3.6f * u, 10.1f * u)
                        lineTo(12f * u, 3.6f * u)
                        lineTo(20.4f * u, 10.1f * u)
                    }
                    val walls = Path().apply {
                        moveTo(5.5f * u, 8.8f * u)
                        lineTo(5.5f * u, 19.8f * u)
                        lineTo(10.1f * u, 19.8f * u)
                        lineTo(10.1f * u, 14.6f * u)
                        lineTo(13.9f * u, 14.6f * u)
                        lineTo(13.9f * u, 19.8f * u)
                        lineTo(18.5f * u, 19.8f * u)
                        lineTo(18.5f * u, 8.8f * u)
                    }
                    drawPath(roof, tint, style = stroke)
                    drawPath(walls, tint, style = stroke)
                }
            }

            DdDestination.Library -> {
                // 2×2 圆角方块：MOD 库
                val cells = listOf(
                    4f to 4f, 13f to 4f,
                    4f to 13f, 13f to 13f,
                )
                for ((x, y) in cells) {
                    if (selected) {
                        drawRoundRect(
                            color = tint,
                            topLeft = Offset(x * u, y * u),
                            size = Size(7f * u, 7f * u),
                            cornerRadius = CornerRadius(2.4f * u, 2.4f * u),
                        )
                    } else {
                        drawRoundRect(
                            color = tint,
                            topLeft = Offset(x * u, y * u),
                            size = Size(7f * u, 7f * u),
                            cornerRadius = CornerRadius(2.1f * u, 2.1f * u),
                            style = stroke,
                        )
                    }
                }
            }

            DdDestination.Workshop -> {
                // 圆角小店面：遮阳棚 + 店身 + 门
                val awning = Path().apply {
                    moveTo(4f * u, 9.4f * u)
                    lineTo(5.9f * u, 4.4f * u)
                    lineTo(18.1f * u, 4.4f * u)
                    lineTo(20f * u, 9.4f * u)
                    close()
                }
                val body = Path().apply {
                    moveTo(5.4f * u, 9.4f * u)
                    lineTo(5.4f * u, 19.6f * u)
                    lineTo(18.6f * u, 19.6f * u)
                    lineTo(18.6f * u, 9.4f * u)
                }
                val door = Path().apply {
                    moveTo(10f * u, 19.6f * u)
                    lineTo(10f * u, 14.4f * u)
                    lineTo(14f * u, 14.4f * u)
                    lineTo(14f * u, 19.6f * u)
                }
                if (selected) {
                    drawPath(awning, tint)
                    drawPath(body, tint, style = stroke)
                    drawPath(door, tint, style = stroke)
                } else {
                    drawPath(awning, tint, style = stroke)
                    drawPath(body, tint, style = stroke)
                    drawPath(door, tint, style = stroke)
                }
            }
        }
    }
}
