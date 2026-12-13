package com.minillama.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.minillama.R

/**
 * [v13.2] 应用主题：Perplexity 极简风 —— 极深灰黑底 + Teal 青蓝渐变强调 + 浅色，跟随系统。
 *
 * 实现：AppColors 由双调色板驱动，选择结果在 Activity onCreate 时按系统
 * uiMode 写入 [AppColors.darkMode]；系统切换深浅色时（未声明 configChanges）
 * Activity 自动重建，onCreate 重选调色板 → 整棵组合树自然重绘。
 * 调用点无需任何改动（`AppColors.Bg` 等仍然是 val getter）。
 *
 * [v13.2] 配色 token（极简 / 大留白 / 呼吸感）：
 *   Bg #121212 / Surface #1e1e1e / SurfaceHigh #262828 / Divider #2c302f
 *   Primary Teal #20b2aa → 渐变终点蓝 #2e86de / OnPrimary #06201e（深字保证 Teal 底可读）
 *   Text #f2f5f4 / TextDim #8c9996
 *   圆角 8/16/24/28/pill，屏幕边距 16dp。
 */
object AppColors {

    /**
     * 当前是否深色。
     * [v12.17] 主题改由宿主 Activity 在 onConfigurationChanged 里显式推送
     * （[setDarkMode]），这样深浅色切换时即使 Activity 因 configChanges 不重建，
     * 调色板也能即时切换——模型无需重新加载。
     */
    var darkMode: Boolean = true
        private set

    /** 由 Activity 显式推送当前深浅色（跟随系统 uiMode），并驱动 Compose 重组 */
    fun setDarkMode(dark: Boolean) { darkMode = dark }

    private data class Palette(
        val Bg: Color, val Surface: Color, val SurfaceHigh: Color,
        val CodeBg: Color, val CodeGutter: Color,
        val Primary: Color, val PrimaryDim: Color, val OnPrimary: Color,
        val Text: Color, val TextDim: Color,
        val UserBubble: Color, val UserText: Color,
        val Green: Color, val Orange: Color, val Red: Color, val Divider: Color,
        val SynKeyword: Color, val SynString: Color, val SynNumber: Color,
        val SynComment: Color, val SynType: Color, val SynFunc: Color, val Synanno: Color
    )

    // [v13.2] 深色：极深灰黑底 + Teal 青蓝渐变强调（护眼、冷静、现代）
    private val dark = Palette(
        Bg = Color(0xFF121212), Surface = Color(0xFF1E1E1E), SurfaceHigh = Color(0xFF262828),
        CodeBg = Color(0xFF1A1C1C), CodeGutter = Color(0xFF141616),
        Primary = Color(0xFF20B2AA), PrimaryDim = Color(0xFF145F5C), OnPrimary = Color(0xFF06201E),
        Text = Color(0xFFF2F5F4), TextDim = Color(0xFF9AA8A4),
        UserBubble = Color(0xFF1C3331), UserText = Color(0xFFE8F3F1),
        Green = Color(0xFF4ADE9A), Orange = Color(0xFFFFB86B), Red = Color(0xFFFF6B6B),
        Divider = Color(0xFF2C302F),
        SynKeyword = Color(0xFFC792EA), SynString = Color(0xFFA5D6A7), SynNumber = Color(0xFFFFB86B),
        SynComment = Color(0xFF66716F), SynType = Color(0xFFFFD54F), SynFunc = Color(0xFF5FD4C8),
        Synanno = Color(0xFF7DD3FC)
    )

    // [v13.2] 浅色：同 Teal 色系加深保证对比度；语法高亮用暗化版本
    private val light = Palette(
        Bg = Color(0xFFF5F7F6), Surface = Color(0xFFFFFFFF), SurfaceHigh = Color(0xFFEDF1F0),
        CodeBg = Color(0xFFF0F3F2), CodeGutter = Color(0xFFE4E9E7),
        Primary = Color(0xFF0B7A73), PrimaryDim = Color(0xFFB2DFDB), OnPrimary = Color(0xFFFFFFFF),
        Text = Color(0xFF16201E), TextDim = Color(0xFF5C6B68),
        UserBubble = Color(0xFFD6EEEA), UserText = Color(0xFF16201E),
        Green = Color(0xFF2E8B5B), Orange = Color(0xFFB26A00), Red = Color(0xFFC4404F),
        Divider = Color(0xFFD8DEDC),
        SynKeyword = Color(0xFF8E24AA), SynString = Color(0xFF2E7D32), SynNumber = Color(0xFFB45309),
        SynComment = Color(0xFF8B919C), SynType = Color(0xFF9A6A00), SynFunc = Color(0xFF00796B),
        Synanno = Color(0xFF00838F)
    )

    private val cur: Palette get() = if (darkMode) dark else light

    val Bg get() = cur.Bg
    val Surface get() = cur.Surface
    val SurfaceHigh get() = cur.SurfaceHigh
    val CodeBg get() = cur.CodeBg
    val CodeGutter get() = cur.CodeGutter
    val Primary get() = cur.Primary
    val PrimaryDim get() = cur.PrimaryDim
    val OnPrimary get() = cur.OnPrimary
    val Text get() = cur.Text
    val TextDim get() = cur.TextDim
    val UserBubble get() = cur.UserBubble
    val UserText get() = cur.UserText
    val Green get() = cur.Green
    val Orange get() = cur.Orange
    val Red get() = cur.Red
    val Divider get() = cur.Divider
    val SynKeyword get() = cur.SynKeyword
    val SynString get() = cur.SynString
    val SynNumber get() = cur.SynNumber
    val SynComment get() = cur.SynComment
    val SynType get() = cur.SynType
    val SynFunc get() = cur.SynFunc
    val Synanno get() = cur.Synanno

    /**
     * [v13.2] Teal 青蓝渐变体系：GradientStart（Teal #20B2AA）→ GradientEnd（蓝 #2E86DE）。
     * 输入框发送按钮、呼吸进度条、Logo 等统一用这条渐变建立品牌识别。
     * OnPrimary 在 Teal 底上用深墨绿字（#06201E），保证 WCAG 对比度。
     */
    val AccentTeal: Color get() = Color(0xFF20B2AA)
    val AccentBlue: Color get() = Color(0xFF2E86DE)
    val AccentOrange: Color get() = Color(0xFFFFB86B)
    val GradientStart: Color get() = if (darkMode) Color(0xFF20B2AA) else Color(0xFF00897B)
    val GradientEnd: Color get() = if (darkMode) Color(0xFF2E86DE) else Color(0xFF0288D1)

    /**
     * [v13.3] 统一卡片圆角（16dp）与微投影（Elevation 6dp）token：
     * Discover 卡 / Profile 卡 / 资料库行 / 快捷卡全部引用，保证层级一致。
     */
    val CardRadius = 16.dp
}

val JetBrainsMono = FontFamily(Font(R.font.jetbrains_mono_regular))

// [v12.17] 改为函数而非顶层 val：每次按当前 AppColors 构建，
// 保证深浅色切换（Activity 不重建、仅 AppColors 被显式更新）时颜色同步刷新。
private fun buildDarkScheme() = darkColorScheme(
    primary = AppColors.Primary,
    onPrimary = AppColors.OnPrimary,
    primaryContainer = AppColors.PrimaryDim,
    background = AppColors.Bg,
    onBackground = AppColors.Text,
    surface = AppColors.Surface,
    onSurface = AppColors.Text,
    surfaceVariant = AppColors.SurfaceHigh,
    onSurfaceVariant = AppColors.TextDim,
    outline = AppColors.Divider,
    error = AppColors.Red,
    onError = Color.White
)

private fun buildLightScheme() = lightColorScheme(
    primary = AppColors.Primary,
    onPrimary = AppColors.OnPrimary,
    primaryContainer = AppColors.PrimaryDim,
    background = AppColors.Bg,
    onBackground = AppColors.Text,
    surface = AppColors.Surface,
    onSurface = AppColors.Text,
    surfaceVariant = AppColors.SurfaceHigh,
    onSurfaceVariant = AppColors.TextDim,
    outline = AppColors.Divider,
    error = AppColors.Red,
    onError = Color.White
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(16.dp)
)

@Composable
fun AppTheme(
    /** [v12.17] 宿主 Activity 从系统 uiMode 显式推送；深色切换时 Activity 不重建，靠此参数重组 */
    dark: Boolean = AppColors.darkMode,
    content: @Composable () -> Unit
) {
    AppColors.setDarkMode(dark)
    MaterialTheme(
        colorScheme = if (dark) buildDarkScheme() else buildLightScheme(),
        typography = Typography(),
        shapes = AppShapes,
        content = content
    )
}
