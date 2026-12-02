package com.infoagent.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/**
 * 只在页面处于 RESUMED 时按 [intervalMs] 轮询 [tick]，退到后台立刻停。
 *
 * 原来的写法是 `LaunchedEffect(Unit) { while (true) { delay(5_000); refresh() } }`：
 * `LaunchedEffect` 跟 composition 同生命周期，而 App 进后台、锁屏时 composition 并没有销毁，
 * 于是启动的协程会一直每 5 秒查一次库。对「采集状态」这种要靠系统回调刷新的东西，
 * 后台轮询既拿不到新结果（回调不会来），又白耗电。
 *
 * [repeatOnLifecycle] 会在离开 RESUMED 时取消内部协程，回来重新起一轮并立刻执行一次
 * （[immediate]），所以「切走再切回来状态是新的」这件事仍然成立。
 */
@Composable
fun PollWhileResumed(
    intervalMs: Long = 5_000L,
    immediate: Boolean = true,
    tick: suspend () -> Unit,
) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (immediate) tick()
            while (true) {
                delay(intervalMs)
                tick()
            }
        }
    }
}
