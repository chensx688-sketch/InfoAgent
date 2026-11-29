package com.infoagent.ui.design

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import kotlin.random.Random

/**
 * 磨砂背景：渐变 + 两个低饱和光斑 + 极轻噪点。
 *
 * 半透明卡片必须有「有明暗的背景」才透得出来，纯黑底上做磨砂等于没有。
 * 12+ 对光斑层做 60dp blur（模糊的是背景自身，不是背后内容；不做真 backdrop blur）。
 */
@Composable
fun FrostedBackground(content: @Composable () -> Unit) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val top = if (dark) Color(0xFF05060A) else Color.White
    val bottom = if (dark) Color(0xFF0B0D18) else Color(0xFFF3F4FA)
    val blueSpot = if (dark) Color(0x2E3C5AC8) else Color(0x143C5AC8)
    val purpleSpot = if (dark) Color(0x24783CA0) else Color(0x14783CA0)

    // P1-5：噪点预生成 128×128 位图，用 BitmapShader 平铺；不再每帧画 700 个圆
    val noiseBrush = remember(dark) {
        val side = 128
        val pixels = IntArray(side * side)
        val rnd = Random(if (dark) 17 else 31)
        for (i in pixels.indices) {
            val alpha = (2 + rnd.nextInt(4)) * 255 / 100
            pixels[i] = android.graphics.Color.argb(alpha, 255, 255, 255)
        }
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, side, 0, 0, side, side)
        ShaderBrush(BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT))
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(top, bottom, top))),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    drawRect(
                        Brush.radialGradient(
                            listOf(blueSpot, Color.Transparent),
                            center = Offset(size.width * 0.18f, size.height * 0.10f),
                            radius = size.maxDimension * 0.55f,
                        ),
                    )
                    drawRect(
                        Brush.radialGradient(
                            listOf(purpleSpot, Color.Transparent),
                            center = Offset(size.width * 0.85f, size.height * 0.88f),
                            radius = size.maxDimension * 0.50f,
                        ),
                    )
                }
                .then(if (Build.VERSION.SDK_INT >= 31) Modifier.blur(60.dp) else Modifier),
        )
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(brush = noiseBrush) },
        )
        content()
    }
}
