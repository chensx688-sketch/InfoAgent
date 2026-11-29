package com.infoagent.ui.agent

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 通知深链：点简报通知时带上 slice_id / biz_date。
 * 用 StateFlow 而不是普通变量：页面已经打开时通知才到达，也要能触发切页/滚动。
 */
object AgentDeepLink {
    val sliceId = MutableStateFlow<Long?>(null)
    val bizDate = MutableStateFlow<String?>(null)

    fun post(id: Long, date: String?) {
        bizDate.value = date
        sliceId.value = id
    }

    fun clear() {
        sliceId.value = null
        bizDate.value = null
    }
}