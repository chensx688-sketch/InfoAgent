package com.infoagent.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.infoagent.ui.design.InfoTypography

// 蓝色表示可操作内容，红色保留给错误和破坏性操作。
val Ink950 = Color(0xFF060606)
val Ink900 = Color(0xFF0F0F0F)
val Ink850 = Color(0xFF181818) // 卡片底
val Ink800 = Color(0xFF222222)
val Ink750 = Color(0xFF2C2C2C) // 悬浮层
val Ink700 = Color(0xFF363636) // 最高层（弹层/输入框）
val OnDark = Color(0xFFF3F3F3)          // 主文字：接近纯白，深色底上才叫"看得清"
val OnVariantDark = Color(0xFFB7B7B7)
val OutlineDark = Color(0xFF888888) // Controls and editable outlines.
val DividerDark = Color(0xFF343434) // Decorative/divider-only boundary.
internal val WorkspaceTopDark = Color(0xFF0C0C0C)

// ── 浅色（保留可用，同样走「磨砂纸」而不是刺眼纯白）──────────
val SurfaceLight = Color(0xFFF5F5F7)
val CardLight = Color(0xFFFFFFFF)
val CardHighLight = Color(0xFFEFF2F8)
val OnLight = Color(0xFF101010)
val OnVariantLight = Color(0xFF515C6C)
val OutlineLight = Color(0x14000000)
val DividerLight = Color(0x0F000000)

// ── 状态色（低饱和，只在需要被看见的地方用）──────────────────

val PrimaryDark = Color(0xFF52A4FF)
val PrimaryLight = Color(0xFF005BBF)
/** 警告：柔和橙红（coral），顶部采集告警只用它 */
val WarnAmber = Color(0xFFFF9E7A)
val WarnSoft = Color(0x24FF9E7A)
val ErrorRed = Color(0xFFFF6B6B)
/** 告警主色：偏橙的红，深色底上既不刺眼又一眼看见 */
val AlertRed = Color(0xFFD53733)
val AlertRedLight = Color(0xFFFF8A6B)
val SuccessGreen = Color(0xFF27B680)
val WeChatGreen = Color(0xFF249B67)
/** 图表/备忘的细高光渐变：同一色相内的微妙变化，不做跨色相彩虹 */
val AiGradientStart = Color(0xFF0079EC)
val AiGradientEnd = Color(0xFF0053B6)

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
    secondaryContainer = Color(0xFFE1EDFF),
    onSecondaryContainer = Color(0xFF004894),
    primaryContainer = Color(0xFFD9EBFF),
    onPrimaryContainer = Color(0xFF002B56),
    surfaceTint = Color.Transparent,
    error = Color(0xFFB11F28),
)

internal val DarkColors = darkColorScheme(
    primary = PrimaryDark,
    onPrimary = Ink900,
    primaryContainer = Color(0xFF163655),
    onPrimaryContainer = Color(0xFFD6E9FF),
    inversePrimary = PrimaryLight,
    secondary = Color(0xFFC7C7C7),
    onSecondary = Ink900,
    secondaryContainer = Ink800,
    onSecondaryContainer = OnDark,
    tertiary = Color(0xFFD0D0D0),
    onTertiary = Ink900,
    tertiaryContainer = Ink750,
    onTertiaryContainer = OnDark,
    background = Ink950,
    onBackground = OnDark,
    surface = Ink950,
    onSurface = OnDark,
    onSurfaceVariant = OnVariantDark,
    surfaceVariant = Ink800,
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFFE8E8E8),
    inverseOnSurface = Ink900,
    surfaceDim = Ink950,
    surfaceBright = Ink700,
    surfaceContainerLowest = Ink950,
    surfaceContainerLow = Ink850,
    surfaceContainer = Ink800,
    surfaceContainerHigh = Ink750,
    surfaceContainerHighest = Ink700,
    outline = OutlineDark,
    outlineVariant = DividerDark,
    scrim = Color.Black,
    error = ErrorRed,
    onError = Ink900,
    errorContainer = Color(0xFF51272A),
    onErrorContainer = Color(0xFFFFD0D0),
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
