package moe.ddlauncher.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

// ---------------- 配色：初音未来 ----------------
// 整体是蓝绿系：主色初音绿 #39C5BB 压深一档保证白字可读，强调色是同族的青蓝，
// 连「错误 / 警告」也走蓝绿，全界面不出现红色。
// 不用系统动态取色：动态色会让每台机器长得都不一样，也会把这个主题的味道冲淡。
val Miku = Color(0xFF39C5BB)
val MikuBlue = Color(0xFF00A0B8)

// 表面层级按 Material You 的色调阶梯排：页面背景最浅，卡片（surfaceContainer）带一层薄荷色，
// 弹窗、输入框再深一档。原来「玻璃卡」的底色就是现在的 surfaceContainer，
// 只是不再画白边 —— Material You 的卡片靠色调分层，不靠描边。
private val LightColors = lightColorScheme(
    primary = Color(0xFF0E8C82),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCCF2ED),
    onPrimaryContainer = Color(0xFF00312D),
    secondary = Color(0xFF00869B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCBEEF5),
    onSecondaryContainer = Color(0xFF00323C),
    tertiary = Color(0xFF2F6B7A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD2E9EF),
    onTertiaryContainer = Color(0xFF0A2A31),
    background = Color(0xFFF3FAF9),
    onBackground = Color(0xFF12201F),
    surface = Color(0xFFF3FAF9),
    onSurface = Color(0xFF12201F),
    surfaceVariant = Color(0xFFE0F0EE),
    onSurfaceVariant = Color(0xFF40605D),
    surfaceTint = Color(0xFF0E8C82),
    surfaceBright = Color(0xFFFDFFFE),
    surfaceDim = Color(0xFFDDE7E5),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEAF6F4),
    surfaceContainer = Color(0xFFE2F7F3),
    surfaceContainerHigh = Color(0xFFD8F0EC),
    surfaceContainerHighest = Color(0xFFCDE9E5),
    outline = Color(0xFF7B9B98),
    outlineVariant = Color(0xFFCBE3E0),
    error = Color(0xFF116E8C),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFD3ECF7),
    onErrorContainer = Color(0xFF00293A),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF5FE0D4),
    onPrimary = Color(0xFF00322E),
    primaryContainer = Color(0xFF0F4C47),
    onPrimaryContainer = Color(0xFFB4F4EC),
    secondary = Color(0xFF6FD9E8),
    onSecondary = Color(0xFF00363D),
    secondaryContainer = Color(0xFF0B4A55),
    onSecondaryContainer = Color(0xFFC3F0F7),
    tertiary = Color(0xFF9FCFD9),
    onTertiary = Color(0xFF00363F),
    tertiaryContainer = Color(0xFF17414A),
    onTertiaryContainer = Color(0xFFCDE9F0),
    background = Color(0xFF0A1416),
    onBackground = Color(0xFFDDEFEC),
    surface = Color(0xFF0A1416),
    onSurface = Color(0xFFDDEFEC),
    surfaceVariant = Color(0xFF1B2B2D),
    onSurfaceVariant = Color(0xFFB2CECB),
    surfaceTint = Color(0xFF5FE0D4),
    surfaceBright = Color(0xFF2A3A3C),
    surfaceDim = Color(0xFF0A1416),
    surfaceContainerLowest = Color(0xFF060D0E),
    surfaceContainerLow = Color(0xFF0E1C1D),
    surfaceContainer = Color(0xFF10302E),
    surfaceContainerHigh = Color(0xFF153A37),
    surfaceContainerHighest = Color(0xFF1B4441),
    outline = Color(0xFF5E7C79),
    outlineVariant = Color(0xFF2C4042),
    error = Color(0xFF8ED4F2),
    onError = Color(0xFF00323F),
    errorContainer = Color(0xFF10404F),
    onErrorContainer = Color(0xFFD3EEF9),
)

// ---------------- 字体 ----------------
// 标题加粗、字距略收，正文照旧；不额外塞字体文件，装到哪台机器都不缺字。
// 字号、字重、行高全部走 Material 3 的字阶，系统字体放大时等比跟着放大。
private val Base = Typography()

private val DDTypography = Typography(
    headlineSmall = Base.headlineSmall.copy(fontWeight = FontWeight.Bold),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.2.sp),
    titleMedium = Base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    titleSmall = Base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = Base.labelLarge.copy(letterSpacing = 0.3.sp),
)

// ---------------- 形状 ----------------
// Material 3 的形状阶梯：4 / 8 / 12 / 16 / 28。
// 列表卡片用 large（16），弹窗、底部面板和首页主卡用 extraLarge（28），按钮、筛选胶囊是全圆角。
private val DDShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun DDLTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val view = LocalView.current
    if (!view.isInEditMode) {
        // 系统深色模式切换时活动不会重建（manifest 里声明了 uiMode），
        // 状态栏 / 导航栏图标的明暗也就停在启动那一刻。跟着主题每次对齐一次。
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        typography = DDTypography,
        shapes = DDShapes,
        content = content,
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * 危险操作（删除 / 退出登录 / 清空）专用强调色。
 * 低饱和品红，跟初音绿拉开距离，但仍留在冷色体系里；
 * 浅色背景上用深一档，保证文字可读。
 */
@Composable
fun dangerColor(): Color =
    if (isSystemInDarkTheme()) Color(0xFFFF8FA8) else Color(0xFFD9456B)
