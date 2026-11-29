package com.infoagent.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * 磨砂的背景层：极暗渐变，让半透明卡片有东西可“透”。
 * 不做真·backdrop blur（Compose 的 blur 只糊自己；截屏回贴会掉帧），
 * 只用渐变 + 半透明卡片 + 描边表达层次。
 */
@Composable
fun FrostedBackground(content: @Composable () -> Unit) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val top = if (dark) Color.Black else Color.White
    val mid = if (dark) Color(0xFF0A0A14) else Color(0xFFF3F4FA)
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(top, mid, top))),
    ) {
        content()
    }
}