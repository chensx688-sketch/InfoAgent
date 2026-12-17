package com.infoagent.ui.design

import android.animation.ValueAnimator

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * 全项目统一的动效：时长与曲线只在这里定义一次。
 *
 * 1.78 调快的理由：**画面切换要快**。220ms 在玻璃层级多的页面上会显得拖沓，
 * 手比眼睛快，切 Tab 时人希望"已经在那儿了"，所以压到 160ms 并把曲线换成前快后慢。
 */
object Motion {
    /** 页面切换：进出都 160ms（原来 220ms，玻璃层多时显得粘手） */
    const val PAGE_SWITCH_MS = 160

    /** 二级页推进/返回：比 Tab 略长，层级变化要看清方向 */
    const val PAGE_PUSH_MS = 200

    /** 元素进入 */
    const val ENTER_MS = 160

    /** 元素消失：必须比进入更短（退出快于进入） */
    const val EXIT_MS = 120

    /** 勾选 / 选中类微动效 */
    const val CHECK_MS = 120

    /** 玻璃坞选中项的背景移动 */
    const val DOCK_MS = 220

    /** 展开 / 收起：0.8 阻尼，有回弹但不抖 */
    const val EXPAND_DAMPING = 0.8f

    // 同一份时长要同时喂给 fade（Float）、slide（IntOffset）与 scale（Float），所以都备好
    val pageSwitch: TweenSpec<Float> = tween(PAGE_SWITCH_MS, easing = FastOutSlowInEasing)

    /** 二级页推进：页面级动画一律 tween，不用 spring */
    val pagePush: TweenSpec<Float> = tween(PAGE_PUSH_MS, easing = FastOutSlowInEasing)
    val pagePushOffset: TweenSpec<IntOffset> = tween(PAGE_PUSH_MS, easing = FastOutSlowInEasing)

    /** 元素进出：消失比出现短 */
    val enter: TweenSpec<Float> = tween(ENTER_MS, easing = FastOutSlowInEasing)
    val exit: TweenSpec<Float> = tween(EXIT_MS, easing = FastOutSlowInEasing)
    val enterOffset: TweenSpec<IntOffset> = tween(ENTER_MS, easing = FastOutSlowInEasing)
    val exitOffset: TweenSpec<IntOffset> = tween(EXIT_MS, easing = FastOutSlowInEasing)

    val check: TweenSpec<Float> = tween(CHECK_MS, easing = FastOutSlowInEasing)

    /** 颜色（坞选中、图标变色）走同一份时长，保证和布局同步 */
    val color: TweenSpec<Color> = tween(PAGE_SWITCH_MS, easing = FastOutSlowInEasing)

    /** 弹窗/抽屉/Tab 这类"该停就停"的地方：不弹、不拖 */
    fun <T> snap(): androidx.compose.animation.core.SpringSpec<T> =
        spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy)

    /** 展开/收起用这条 spring，避免各处写死的 stiffness 各不相同 */
    fun <T> expand(): androidx.compose.animation.core.SpringSpec<T> =
        spring(dampingRatio = EXPAND_DAMPING, stiffness = Spring.StiffnessMediumLow)

    /** 按压回弹：比 expand 更"实"，用在按钮和玻璃坞上 */
    fun <T> press(): androidx.compose.animation.core.SpringSpec<T> =
        spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMedium)
}

/**
 * 全项目统一的按压反馈：0.975 缩放 + spring 回弹（不叠加 ripple）。
 *
 * 玻璃面板上不做水波纹——半透明层上淌一圈灰色涟漪是最"安卓默认控件"的观感，
 * 缩放反而更像实体按键。
 */
@Composable
fun Modifier.pressScale(interaction: InteractionSource, pressedScale: Float = 0.975f): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = Motion.press(),
        label = "pressScale",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * 系统是否要求减少动画：开发者选项「关闭动画」、省电模式、「移除动画」无障碍开关
 * 都会让 [android.animation.ValueAnimator.areAnimatorsEnabled] 返回 false。
 * API 26+ 无条件可用（本项目 minSdk 26）。
 */
@Composable
fun rememberReduceMotion(): Boolean {
    val owner = LocalLifecycleOwner.current
    var reduced by remember(owner) { mutableStateOf(!ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(owner) {
        // System settings can change while the same Activity remains in the back stack.
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reduced = !ValueAnimator.areAnimatorsEnabled()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return reduced
}
