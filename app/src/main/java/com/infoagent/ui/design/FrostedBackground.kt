package com.infoagent.ui.design

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.luminance
import kotlin.random.Random

/** 清晨和夜间的自然光只铺在底层，正文保持高对比。 */
@Composable
fun FrostedBackground(content: @Composable () -> Unit) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val top = if (dark) Color(0xFF101E30) else Color(0xFFDBEBFF)
    val middle = MaterialTheme.colorScheme.background
    val bottom = if (dark) Color(0xFF101925) else Color(0xFFE7EFFB)
    val coolSpot = if (dark) Color(0x383471BA) else Color(0x887DC8FF)
    val coolSpotEdge = coolSpot.copy(alpha = 0.05f)
    val warmSpot = if (dark) Color(0x2936C9C3) else Color(0x4F79DDD3)
    val warmSpotEdge = warmSpot.copy(alpha = 0.04f)
    val noiseBrush = remember(dark) {
        val side = 128
        val pixels = IntArray(side * side)
        val rnd = Random(if (dark) 17 else 31)
        for (i in pixels.indices) {
            val alpha = (1 + rnd.nextInt(2)) * 255 / 100
            pixels[i] = android.graphics.Color.argb(alpha, 255, 255, 255)
        }
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, side, 0, 0, side, side)
        ShaderBrush(BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT))
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(top, middle, bottom))),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    drawRect(
                        Brush.radialGradient(
                            colors = listOf(coolSpot, coolSpotEdge, Color.Transparent),
                            center = Offset(size.width * 0.95f, -size.height * 0.10f),
                            radius = size.maxDimension * 0.49f,
                        ),
                    )
                    drawRect(
                        Brush.radialGradient(
                            colors = listOf(warmSpot, warmSpotEdge, Color.Transparent),
                            center = Offset(size.width * 1.02f, size.height * 1.08f),
                            radius = size.maxDimension * 0.44f,
                        ),
                    )
                    // 压角暗角：屏幕边缘比中间更沉，画面才有纵深，不然像一张纯色壁纸
                    if (dark) {
                        drawRect(
                            Brush.radialGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.30f)),
                                center = Offset(size.width * 0.5f, size.height * 0.42f),
                                radius = size.maxDimension * 0.78f,
                            ),
                        )
                    }
                },
        )
        // 噪点：压住渐变的塑料感，1~3% alpha，肉眼看不出颗粒但就是不假
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(brush = noiseBrush) },
        )
        content()
    }
}