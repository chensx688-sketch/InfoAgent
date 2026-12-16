package com.infoagent.ui.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp

/** 三条消息汇成一张清单，欢迎页和收件箱复用。 */
@Composable
fun InboxMark() {
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    Canvas(Modifier.size(width = 152.dp, height = 124.dp)) {
        val w = size.width
        val h = size.height
        val card = Size(w * .66f, h * .65f)
        val corner = CornerRadius(20.dp.toPx())
        rotate(-14f) {
            drawRoundRect(accent.copy(alpha = .22f), Offset(.09f*w, .12f*h), card, corner)
        }
        rotate(12f) {
            drawRoundRect(Brush.linearGradient(listOf(colors.secondaryContainer, colors.secondary)),
                Offset(.26f*w,.085f*h), card, corner)
        }
        drawRoundRect(Brush.linearGradient(listOf(accent, colors.onPrimaryContainer)),
            Offset(.17f*w,.27f*h), card, corner)
        for (i in 0..2) {
            val y = h * (.45f + i*.15f)
            drawCircle(colors.onPrimary, 3.dp.toPx(), Offset(.30f*w, y))
            drawLine(colors.onPrimary, Offset(.39f*w,y), Offset((if (i==2) .58f else .705f)*w, y),
                4.dp.toPx(), StrokeCap.Round)
        }
    }
}
