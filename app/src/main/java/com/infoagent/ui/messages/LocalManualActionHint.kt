package com.infoagent.ui.messages

import com.infoagent.capture.NotificationRelevance
import com.infoagent.data.db.WechatMessageEntity

/** Explains a known classifier result, not an inferred author, intention, or transport history. */
internal fun localManualActionHint(message: WechatMessageEntity, group: Boolean): String? {
    if (message.direction != "IN" || message.recalled != 0L || message.archived != 0L ||
        message.msgType in setOf("system", "folded") || message.content.isBlank()) return null
    if (NotificationRelevance.evaluate(message, group) != NotificationRelevance.Kind.LOCAL_ONLY) return null
    return "未满足自动选入条件，原消息仍在本机。你可以手动转为待办。"
}
