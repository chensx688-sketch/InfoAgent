package com.infoagent.agent

/**
 * 领域层对外的“结果展示”出口。
 *
 * 为什么需要它：自动整理在 agent 里，但“怎么弹通知/灵动岛”属于外层实现。
 * 之前 AutoMemoWorker 直接 new NotificationFactory、调 IslandRouter，形成
 * agent → island 的方向倒置，也让 agent ⇄ remind 互相依赖。
 * 现在 agent 只认这个接口，具体实现由 app 启动时注入（见 InfoAgentApp）。
 */
interface MemoNotifier {
    /** 确保通知渠道已创建（渠道属于系统展示细节，不放在领域层） */
    fun ensureChannels()

    /** 整理出新备忘后，由外层决定是否/如何展示 */
    suspend fun onMemoCreated(memoId: Long, count: Int, conversation: String)

    /** 带明确时间的新备忘，由外层调度闹钟提醒 */
    suspend fun scheduleReminder(memoId: Long, title: String, fireAt: Long) {}
}

/** 进程内注入点：只在 Application 初始化一次，避免领域层持有 Context/实现类 */
object MemoNotifierHolder {
    @Volatile
    var current: MemoNotifier? = null
}
