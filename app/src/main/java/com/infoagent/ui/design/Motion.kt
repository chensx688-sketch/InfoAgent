package com.infoagent.ui.design

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset

/**
 * 全项目统一的动效：时长与曲线只在这里定义一次。
 *
 * 之前时长散落在各页面（切页 220/260/140/200ms 四套并存），同一个动作在不同页面手感不一样。
 */
object Motion {
    /** 页面切换：进出都 220ms */
    const val PAGE_SWITCH_MS = 220

    /** 勾选 / 选中类微动效 */
    const val CHECK_MS = 150

    /** 展开 / 收起：0.78 阻尼，有回弹但不抖 */
    const val EXPAND_DAMPING = 0.78f

    // 同一份时长要同时喂给 fade（Float）和 slide（IntOffset），所以两种都备好
    val pageSwitch: TweenSpec<Float> = tween(PAGE_SWITCH_MS, easing = FastOutSlowInEasing)
    val pageSwitchOffset: TweenSpec<IntOffset> = tween(PAGE_SWITCH_MS, easing = FastOutSlowInEasing)
    val check: TweenSpec<Float> = tween(CHECK_MS, easing = FastOutSlowInEasing)

    /** 展开/收起用这条 spring，避免各处写死的 stiffness 各不相同 */
    fun <T> expand(): androidx.compose.animation.core.SpringSpec<T> =
        spring(dampingRatio = EXPAND_DAMPING, stiffness = Spring.StiffnessMediumLow)
}

/** 全项目统一的按压反馈：0.98 缩放 + spring 回弹（不叠加 ripple） */
@Composable
fun Modifier.pressScale(interaction: InteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.98f else 1f,
        animationSpec = Motion.expand(),
        label = "pressScale",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}