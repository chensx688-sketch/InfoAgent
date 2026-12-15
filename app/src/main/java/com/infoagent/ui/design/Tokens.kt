package com.infoagent.ui.design

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 间距只有 5 档：4 / 8 / 12 / 16 / 24（呼吸感靠它，不靠临时写死的 6/10/14） */
object Space {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

/** 圆角 4 档：chip / card / sheet / dock（玻璃越浮，圆角越大） */
object Radius {
    val chip = RoundedCornerShape(10.dp)
    val card = RoundedCornerShape(19.dp)
    val sheet = RoundedCornerShape(22.dp)

    /** 悬浮玻璃坞：视觉上要像一块独立的玻璃板 */
    val dock = RoundedCornerShape(50)
    val pill = RoundedCornerShape(50)
}

object Glass {
    /** 玻璃底色：白 5%~9%（深色底上足够透出后面的光斑） */
    const val FILL = 0.05f
    const val FILL_STRONG = 0.09f

    /** 描边：上亮下暗，模拟「光从上方来」 */
    const val BORDER_TOP = 0.16f
    const val BORDER_BOTTOM = 0.04f

    /** 顶部 1dp 内高光：`inset 0 1px 0 rgba(255,255,255,.1)` */
    const val INNER_HIGHLIGHT = 0.10f

    /** 悬浮层阴影：短距离、大扩散、黑 45% */
    const val SHADOW_ALPHA = 0.45f
}

val InfoTypography = Typography(
    displaySmall = TextStyle(fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp),
    headlineMedium = TextStyle(fontSize = 26.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    titleLarge = TextStyle(fontSize = 21.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp),
    titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.1).sp),
    bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 25.sp, letterSpacing = 0.1.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.1.sp),
    bodySmall = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, letterSpacing = 0.15.sp),
    labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
    labelMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
    labelSmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.05.sp),
)