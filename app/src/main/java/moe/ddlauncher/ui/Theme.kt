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
    primaryContainer = Color(0xFFC9F3ED),
    onPrimaryContainer = Color(0xFF00312D),
    secondary = Color(0xFF00869B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFC5EEF7),
    onSecondaryContainer = Color(0xFF00323C),
    tertiary = Color(0xFF2F6B7A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD2E9EF),
    onTertiaryContainer = Color(0xFF0A2A31),
    // 浅色：薄荷色画布 + 纯白卡片（surfaceContainerLow），按钮/导航用略深的 tonal surface，
    // 靠明度阶梯拉开层次，不依赖描边。
    background = Color(0xFFF0F8F6),
    onBackground = Color(0xFF12201F),
    surface = Color(0xFFF0F8F6),
    onSurface = Color(0xFF12201F),
    surfaceVariant = Color(0xFFDCEEEA),
    onSurfaceVariant = Color(0xFF3E5F5B),
    surfaceTint = Color(0xFF0E8C82),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFCFE3DF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFE4F2EF),
    surfaceContainerHigh = Color(0xFFDAECE8),
    surfaceContainerHighest = Color(0xFFCFE5E1),
    outline = Color(0xFF749692),
    outlineVariant = Color(0xFFCDE3DF),
    error = Color(0xFF116E8C),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFD3ECF7),
    onErrorContainer = Color(0xFF00293A),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF5FE0D4),
    onPrimary = Color(0xFF00322E),
    primaryContainer = Color(0xFF11524C),
    onPrimaryContainer = Color(0xFFB8F5EE),
    secondary = Color(0xFF6FD9E8),
    onSecondary = Color(0xFF00363D),
    secondaryContainer = Color(0xFF0D4B57),
    onSecondaryContainer = Color(0xFFC3F0F7),
    tertiary = Color(0xFF9FCFD9),
    onTertiary = Color(0xFF00363F),
    tertiaryContainer = Color(0xFF17414A),
    onTertiaryContainer = Color(0xFFCDE9F0),
    // 深色：低饱和炭青画布逐级提亮，卡片（surfaceContainerLow）比背景高一档，
    // 选中态/搜索框/弹窗再依次抬升，避免整块绿成一团。
    background = Color(0xFF0D1618),
    onBackground = Color(0xFFDDEFEC),
    surface = Color(0xFF0D1618),
    onSurface = Color(0xFFDDEFEC),
    surfaceVariant = Color(0xFF243438),
    onSurfaceVariant = Color(0xFFB2CECB),
    surfaceTint = Color(0xFF5FE0D4),
    surfaceBright = Color(0xFF33474B),
    surfaceDim = Color(0xFF0D1618),
    surfaceContainerLowest = Color(0xFF080F11),
    surfaceContainerLow = Color(0xFF162225),
    surfaceContainer = Color(0xFF1D2B2E),
    surfaceContainerHigh = Color(0xFF243438),
    surfaceContainerHighest = Color(0xFF2D4044),
    outline = Color(0xFF648481),
    outlineVariant = Color(0xFF2B4042),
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
    headlineMedium = Base.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
    headlineSmall = Base.headlineSmall.copy(fontWeight = FontWeight.Bold),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.2.sp),
    titleMedium = Base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    titleSmall = Base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = Base.labelLarge.copy(letterSpacing = 0.3.sp),
)

// ---------------- 形状 ----------------
// Material You 的形状阶梯：6 / 10 / 16 / 20 / 28。
// 列表卡片用 large（20），存档大卡、弹窗和底部面板用 extraLarge（28），按钮、筛选胶囊是全圆角。
private val DDShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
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

/** 删除、清空等操作使用主题的蓝色警示色，跟随浅色和深色模式。 */
@Composable
fun dangerColor(): Color = MaterialTheme.colorScheme.error
