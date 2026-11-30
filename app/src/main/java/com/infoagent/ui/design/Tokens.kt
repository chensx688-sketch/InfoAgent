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
    val card = RoundedCornerShape(16.dp)
    val sheet = RoundedCornerShape(22.dp)

    /** 悬浮玻璃坞：视觉上要像一块独立的玻璃板 */
    val dock = RoundedCornerShape(26.dp)
    val pill = RoundedCornerShape(50)
}

/**
 * 玻璃拟态的四个数值（对齐 Tailwind 的 `backdrop-blur-xl` / `bg-white/5` / `border-white/10`）。
 *
 * 为什么用「透明 + 发丝边框 + 顶部内高光」而不是 Compose 的 `Modifier.blur`：
 * 真 backdrop blur 在 Android 上只有 31+ 才有，而且对滚动列表是明显的掉帧源。
 * 这里用分层渐变模拟，列表滚一帧都不掉，手机尺寸上看不出差别。
 */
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

/**
 * 字级：display 30 / title 20 / body 15 / label 13 / caption 11。
 *
 * 两条来自大厂规范的纪律：
 * 1. **不靠加粗拉层级**（Bold 一多就变「模板感」）——最高只到 Medium；
 * 2. 字号越大字距越紧（-0.8sp），小字略放开（0.3~0.4sp），读起来才像排版而不是默认值。
 */
val InfoTypography = Typography(
    displaySmall = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Normal, letterSpacing = (-0.8).sp),
    headlineMedium = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.5).sp),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.3).sp),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp),
    titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.1).sp),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.1.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, letterSpacing = 0.1.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, letterSpacing = 0.15.sp),
    labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, letterSpacing = 0.4.sp),
)