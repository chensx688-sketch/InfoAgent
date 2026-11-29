package com.infoagent.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.infoagent.ui.design.InfoTypography

// 1.7.0 色板：纯黑/纯白底，靠描边和底色差分层
val PrimaryDark = Color(0xFF5AC8FA)
val PrimaryLight = Color(0xFF0A84FF)
val SurfaceDark = Color(0xFF000000)
val CardDark = Color(0xFF0B0B0E)
val CardHighDark = Color(0xFF141419)
val OnDark = Color(0xFFEDEDF0)
val OnVariantDark = Color(0xFF8A8A90)
val OutlineDark = Color(0x1FFFFFFF)
val DividerDark = Color(0x0FFFFFFF)

val SurfaceLight = Color(0xFFFFFFFF)
val CardLight = Color(0xFFFFFFFF)
val CardHighLight = Color(0xFFF7F8FC)
val OnLight = Color(0xFF0B0B0F)
val OnVariantLight = Color(0xFF6B6B72)
val OutlineLight = Color(0x14000000)
val DividerLight = Color(0x0F000000)

val WeChatGreen = Color(0xFF07C160)
val AiGradientStart = Color(0xFF4C5BFF)
val AiGradientEnd = Color(0xFF8A5CFF)
val ErrorRed = Color(0xFFE5484D)
val SuccessGreen = Color(0xFF2FBE6B)
val WarnAmber = Color(0xFFF5A623)

private val LightColors = lightColorScheme(
    primary = PrimaryLight,
    onPrimary = Color.White,
    secondary = PrimaryLight,
    background = SurfaceLight,
    onBackground = OnLight,
    surface = SurfaceLight,
    onSurface = OnLight,
    onSurfaceVariant = OnVariantLight,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = CardLight,
    surfaceContainer = CardHighLight,
    surfaceContainerHigh = Color(0xFFF0F2F8),
    outline = OutlineLight,
    outlineVariant = DividerLight,
    error = ErrorRed,
)

private val DarkColors = darkColorScheme(
    primary = PrimaryDark,
    onPrimary = Color(0xFF00131C),
    secondary = PrimaryDark,
    background = SurfaceDark,
    onBackground = OnDark,
    surface = SurfaceDark,
    onSurface = OnDark,
    onSurfaceVariant = OnVariantDark,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = CardDark,
    surfaceContainer = Color(0xFF0F0F13),
    surfaceContainerHigh = CardHighDark,
    outline = OutlineDark,
    outlineVariant = DividerDark,
    error = ErrorRed,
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