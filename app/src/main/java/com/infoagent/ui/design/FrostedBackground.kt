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

/**
 * 深色石墨场景：**薄暮 + 两束冷光**。
 *
 * 三条设计判断：
 * 1. 底色 #05070B → #090D15 → #05070B：中间略亮，画面才有"呼吸"，也更像夜里的房间而不是一块死黑；
 * 2. 光斑只放左上和右下，Alpha ≤ 13%：玻璃面板正好压在这两束光上，半透明处透出一点蓝，
 *    这是"玻璃"能被看见的唯一理由（纯黑底上做玻璃等于没有）；
 * 3. 不做 `Modifier.blur(60.dp)`——它在滚动列表上是掉帧源，切页会卡一下。
 *    改用「大半径径向渐变 + 预生成噪点」，观感一样，代价几乎为零。
 */
@Composable
fun FrostedBackground(content: @Composable () -> Unit) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val top = if (dark) Color(0xFF04060A) else Color(0xFFF9FAFD)
    val middle = if (dark) Color(0xFF070A10) else Color(0xFFFFFFFF)
    val bottom = if (dark) Color(0xFF04060A) else Color(0xFFF4F6FB)
    // Alpha 压在 8% / 6%：一束光只要"能被玻璃透出来"就够，扫得满屏都是就变奶白塑料
    val coolSpot = if (dark) Color(0x0FA3B6FF) else Color(0x123D50C8)
    val deepSpot = if (dark) Color(0x0C5E7BFF) else Color(0x0E7C5BC8)

    // 噪点预生成 128×128 位图平铺；比每帧画粒子便宜几个数量级
    val noiseBrush = remember(dark) {
        val side = 128
        val pixels = IntArray(side * side)
        val rnd = Random(if (dark) 17 else 31)
        for (i in pixels.indices) {
            val alpha = (2 + rnd.nextInt(3)) * 255 / 100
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
                            listOf(coolSpot, Color.Transparent),
                            center = Offset(size.width * 0.06f, -size.height * 0.05f),
                            radius = size.maxDimension * 0.34f,
                        ),
                    )
                    drawRect(
                        Brush.radialGradient(
                            listOf(deepSpot, Color.Transparent),
                            center = Offset(size.width * 0.96f, size.height * 1.03f),
                            radius = size.maxDimension * 0.30f,
                        ),
                    )
                    // 压角暗角：屏幕边缘比中间更沉，画面才有纵深，不然像一张纯色壁纸
                    if (dark) {
                        drawRect(
                            Brush.radialGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.38f)),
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