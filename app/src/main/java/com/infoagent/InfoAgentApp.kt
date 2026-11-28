package com.infoagent

import android.app.Application
import com.infoagent.remind.ArchiveWorker
import com.infoagent.remind.BriefingScheduler
import com.infoagent.remind.NotificationChannels
import com.infoagent.remind.RemindMemoNotifier
import com.infoagent.agent.MemoNotifierHolder

class InfoAgentApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // C9：冷启动只走一次异常兜底；每个子项各自 runCatching，避免一个失败拖垮其余
        runCatching { NotificationChannels.ensure(this) }
        // 领域层只产出结果；通知/岛的具体实现由外层注入
        runCatching { MemoNotifierHolder.current = RemindMemoNotifier(this) }
        runCatching { ArchiveWorker.schedule(this) }          // 每日 00:05 归档
        runCatching { BriefingScheduler.scheduleAll(this) }   // 10:00 / 13:30 / 22:00
        runCatching { BriefingScheduler.catchUp(this) }       // P1-3：补跑错过的时段
        runCatching { com.infoagent.capture.CaptureWatchdogWorker.schedulePeriodic(this) } // 监听自愈
        runCatching { com.infoagent.agent.MemoryWorker.schedule(this) } // 每晚 23:30 记忆提炼
        runCatching { com.infoagent.cloud.CloudWorker.schedule(this) } // 每日更新检查/状态上报（默认关闭）
        // 覆盖安装/强制停止后，系统可能保留授权但不重新绑定监听服务 → 启动时自愈一次
        runCatching {
            if (!com.infoagent.capture.NotifyCaptureService.isConnected) {
                com.infoagent.capture.NotifyCaptureService.requestRebind(this)
            }
        }
    }
}
