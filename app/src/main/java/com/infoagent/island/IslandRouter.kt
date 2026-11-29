package com.infoagent.island

import android.app.Notification
import android.content.Context
import android.os.Build

/**
 * Router：按「厂商匹配 + 是否可用」选一个适配器，只做装饰，不发通知。
 */
object IslandRouter {

    private val candidates = listOf(HyperOsAdapter, ColorOsAdapter, SystemIslandAdapter, NoopAdapter)

    /** manufacturer 参数只为测试注入，业务不传 */
    fun pick(ctx: Context, manufacturer: String = Build.MANUFACTURER): IslandAdapter {
        val m = manufacturer.lowercase()
        return candidates.firstOrNull { it.matches(m) && it.isAvailable(ctx) } ?: NoopAdapter
    }

    /** 装饰已有 builder；未开启岛装饰时原样返回（默认关闭，避免澎湃把焦点通知显示成浮窗） */
    fun decorate(
        ctx: Context,
        b: Notification.Builder,
        payload: IslandPayload,
        /** 仅测试注入；业务用默认厂商 */
        manufacturer: String = Build.MANUFACTURER,
    ): Notification.Builder {
        val enabled = runCatching {
            ctx.getSharedPreferences("ui_state", Context.MODE_PRIVATE).getBoolean("island_enabled", false)
        }.getOrDefault(false)
        if (!enabled) return b
        return runCatching {
            pick(ctx, manufacturer).decorate(ctx, b, payload.normalized())
            b
        }.getOrElse { b }
    }

    fun capabilities(ctx: Context): Set<IslandCapability> =
        runCatching { pick(ctx).capabilities() }.getOrDefault(emptySet())
}