package com.infoagent.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.infoagent.ui.design.InfoTypography

/**
 * 1.78 色板：石墨蓝灰 + 玻璃层。
 *
 * 三条规则（参考 Cohere 的克制与 Linear 的深色层次）：
 * 1. **底色是石墨蓝灰，不是纯黑**——纯黑上做半透明玻璃等于没有，透不出任何层次；
 * 2. **彩色只出现在「状态」上**：选中/强调用一个低饱和粉蓝，警告用柔和橙红，成功用薄荷绿；
 *    不用大面积亮蓝，也不做蓝紫渐变（那是模板化 AI 味的来源）；
 * 3. 层级靠 `surfaceContainer*` 四档明度 + 1dp 发丝边框，不靠大投影压人。
 */

// ── 深色（主场景）─────────────────────────────────────────────
val Ink950 = Color(0xFF05070B) // 页面底（slate-950 偏蓝）
val Ink900 = Color(0xFF080B11)
val Ink850 = Color(0xFF0B0F16) // 卡片底
val Ink800 = Color(0xFF0F141C)
val Ink750 = Color(0xFF141A24) // 悬浮层
val Ink700 = Color(0xFF1A212D) // 最高层（弹层/输入框）
val OnDark = Color(0xFFF7F9FC)          // 主文字：接近纯白，深色底上才叫"看得清"
val TextSecondary = Color(0xFFCBD5E1)     // slate-300：副标题
val TextMuted = Color(0xFF9CA9BD)         // slate-400：坞未选中、辅助说明
val OnVariantDark = Color(0xFF9CA9BD)
val OutlineDark = Color(0x1FFFFFFF)
val DividerDark = Color(0x12FFFFFF)

// ── 浅色（保留可用，同样走「磨砂纸」而不是刺眼纯白）──────────
val SurfaceLight = Color(0xFFF7F8FB)
val CardLight = Color(0xFFFFFFFF)
val CardHighLight = Color(0xFFEFF2F8)
val OnLight = Color(0xFF0C1017)
val OnVariantLight = Color(0xFF5C6675)
val OutlineLight = Color(0x14000000)
val DividerLight = Color(0x0F000000)

// ── 状态色（低饱和，只在需要被看见的地方用）──────────────────
/** 强调：粉蓝（powder blue），不用 iOS 亮蓝，也不用紫 */
val PrimaryDark = Color(0xFFA3B6FF)
val PrimaryLight = Color(0xFF4E5FC4)
/** 警告：柔和橙红（coral），顶部采集告警只用它 */
val WarnAmber = Color(0xFFFF9E7A)
val WarnSoft = Color(0x24FF9E7A)
val ErrorRed = Color(0xFFFF6B6B)
/** 告警主色：偏橙的红，深色底上既不刺眼又一眼看见 */
val AlertRed = Color(0xFFFF5A47)
val AlertRedLight = Color(0xFFFF8A6B)
val SuccessGreen = Color(0xFF5FD3A3)
val WeChatGreen = Color(0xFF4EC07A)
/** 图表/备忘的细高光渐变：同一色相内的微妙变化，不做跨色相彩虹 */
val AiGradientStart = Color(0xFFA9BAFF)
val AiGradientEnd = Color(0xFF7F93E0)

val SurfaceDark = Ink950
val CardDark = Ink850
val CardHighDark = Ink750

private val LightColors = lightColorScheme(
    primary = PrimaryLight,
    onPrimary = Color.White,
    secondary = PrimaryLight,
    background = SurfaceLight,
    onBackground = OnLight,
    surface = SurfaceLight,
    onSurface = OnLight,
    onSurfaceVariant = OnVariantLight,
    surfaceVariant = CardHighLight,
    surfaceContainerLowest = CardLight,
    surfaceContainerLow = CardLight,
    surfaceContainer = CardHighLight,
    surfaceContainerHigh = Color(0xFFE7EBF4),
    surfaceContainerHighest = Color(0xFFDFE5F0),
    outline = OutlineLight,
    outlineVariant = DividerLight,
    error = ErrorRed,
)

private val DarkColors = darkColorScheme(
    primary = PrimaryDark,
    onPrimary = Color(0xFF0A1020),
    secondary = PrimaryDark,
    onSecondary = Color(0xFF0A1020),
    background = Ink950,
    onBackground = OnDark,
    surface = Ink950,
    onSurface = OnDark,
    onSurfaceVariant = OnVariantDark,
    surfaceVariant = Ink800,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = Ink950,
    surfaceContainerLow = Ink850,
    surfaceContainer = Ink800,
    surfaceContainerHigh = Ink750,
    surfaceContainerHighest = Ink700,
    outline = OutlineDark,
    outlineVariant = DividerDark,
    error = ErrorRed,
    errorContainer = Color(0x33FF6B6B),
    onErrorContainer = Color(0xFFFFC9C9),
    secondaryContainer = Color(0x1FA3B6FF),
    onSecondaryContainer = PrimaryDark,
)

@Composable
fun InfoAgentTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = InfoTypography,
        content = content,
    )
}