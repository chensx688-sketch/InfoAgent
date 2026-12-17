package com.infoagent.ui.messages

import com.infoagent.capture.NotificationRelevance
import com.infoagent.data.db.WechatMessageEntity
import org.junit.Assert.*
import org.junit.Test

class LocalManualActionHintTest {
    private fun row(text: String) = WechatMessageEntity(
        id = 15, peerId = "合成会话", peerName = "合成会话", sender = "合成发言人",
        direction = "IN", msgType = "text", content = text, ts = 1, firstTs = 1, lastTs = 1, dedupKey = "sample",
    )

    @Test fun onlyActualLocalDecisionsReceiveTheManualHint() {
        val unknown = row("[有人@我] 明天17:00前回我确认")
        val invited = row("我邀请你参加明晚的线上会议")
        val pasted = row("明天17:00前回我确认").copy(source = "paste")
        for (message in listOf(unknown, invited, pasted)) {
            assertEquals(NotificationRelevance.Kind.LOCAL_ONLY, NotificationRelevance.evaluate(message, group = true))
            assertTrue(localManualActionHint(message, group = true).orEmpty().contains("手动转为待办"))
        }
        val direct = row("明天17:00前回我确认")
        assertEquals(NotificationRelevance.Kind.DIRECT_ASK, NotificationRelevance.evaluate(direct, group = false))
        assertNull(localManualActionHint(direct, group = false))
        val announcement = row("群公告：请于明天下午提交实训报告")
        assertEquals(NotificationRelevance.Kind.GROUP_NOTICE, NotificationRelevance.evaluate(announcement, group = true))
        assertNull(localManualActionHint(announcement, group = true))
        assertNull(localManualActionHint(invited.copy(msgType = "system"), group = true))
        assertNull(localManualActionHint(invited.copy(recalled = 1), group = true))
    }
}
