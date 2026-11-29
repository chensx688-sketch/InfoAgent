package com.infoagent.remind

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.util.Log

/**
 * 通知渠道（§9）：简报 / 关键时间 / 自动备忘（岛装饰复用这几条，不再单开频道）。
 *
 * **重要级别怎么定**（这一条改错的代价是「早上提醒不弹横幅」）：
 * - [KEY_TIME]（备忘里的时间点提醒）必须 IMPORTANCE_HIGH + 精确闹钟：用户是**被叫醒/被提醒**的一方，
 *   错过等于功能失效；
 * - [BRIEFING]（简报）只要 IMPORTANCE_DEFAULT：简报是「有空时看」的内容，每隔几个小时弹一次横幅属于打扰。
 *
 * **1.6.3 的降级其实没生效**：当时只是把 `briefing_push` 的 importance 从 HIGH 改成 DEFAULT，
 * 但渠道的 importance 一旦创建就改不了——同 id 再 createNotificationChannel 只会更新名称/描述，
 * 老用户升级后仍是 HIGH，横幅照弹。连「删掉再建同 id」也没用（系统记得被删渠道的配置）。
 * 所以降级只能换 id：新 id [BRIEFING]（v2），老 id [BRIEFING_LEGACY] 主动删除，否则设置里会出现两条「简报推送」。
 */
object NotificationChannels {

    /** 简报：v2 渠道（DEFAULT）。1.6.1 及更早用的是 `briefing_push`（HIGH），已弃用并会被清理 */
    const val BRIEFING = "briefing_push_v2"
    const val BRIEFING_LEGACY = "briefing_push"

    const val KEY_TIME = "key_time_reminder"
    const val AUTO_MEMO = "auto_memo"
    const val CAPTURE = "capture_alive"
    const val CLOUD = "cloud_update"

    fun ensure(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        // 老渠道主动删掉：它在设置里已经没用了，留着只会让人以为简报还在弹横幅
        runCatching {
            if (nm.getNotificationChannel(BRIEFING_LEGACY) != null) {
                nm.deleteNotificationChannel(BRIEFING_LEGACY)
                Log.i("InfoAgentChannels", "removed legacy briefing channel")
            }
        }
        nm.createNotificationChannel(
            NotificationChannel(BRIEFING, "简报推送", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "上午 / 下午 / 晚间简报（不弹窗打断）"
                enableVibration(false)
                setShowBadge(true)
            },
        )
        // 提醒：不许降级。横幅 + 声音，用户明确要求「到点必须知道」
        nm.createNotificationChannel(
            NotificationChannel(KEY_TIME, "关键时间提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "备忘里的时间点提醒（会弹横幅）"
                enableVibration(true)
                setShowBadge(true)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(AUTO_MEMO, "AI 自动备忘", NotificationManager.IMPORTANCE_LOW).apply {
                description = "AI 从消息里整理出待办时提示"
            },
        )
        // 云端更新：每日检查一次，有新版本时提示
        nm.createNotificationChannel(
            NotificationChannel(CLOUD, "云端更新", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "发现新版本时提示下载安装"
                setShowBadge(true)
            },
        )
        // 采集保活：常驻但不打扰（无声、折叠、优先级最低），用户可一键关
        nm.createNotificationChannel(
            NotificationChannel(CAPTURE, "消息采集保活", NotificationManager.IMPORTANCE_MIN).apply {
                description = "保持通知监听不被系统冻结，可随时关闭"
                setShowBadge(false)
                enableVibration(false)
            },
        )
    }
}