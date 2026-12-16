package com.infoagent.capture

import com.infoagent.data.db.WechatMessageEntity
import org.junit.Assert.*
import org.junit.Test

class NotificationRelevanceTest {
    private fun message(content: String) = WechatMessageEntity(
        peerId = "synthetic", peerName = "小明", sender = "小明", direction = "IN", msgType = "text",
        content = content, ts = 1L, firstTs = 1L, lastTs = 1L, dedupKey = "synthetic-case",
    )

    @Test fun localOnlyEvenWhenTextContainsFamiliarActionKeywordsOrWasStarred() {
        listOf("早安", "😂😂", "吃饭了吗？", "最近怎么样？", "下单立减，明早十点截止",
            "周末小程序接龙，明天提交名单", "王老师明天要提交实训表", "[转发]明天下午三点开会，带合同",
            "引用：[有人@我] 请今晚确认选课表", "[图片]", "小红说有人@我，叫小张提交表")
            .forEach { text ->
                listOf(false, true).forEach { group ->
                    assertEquals(text, NotificationRelevance.Kind.LOCAL_ONLY,
                        NotificationRelevance.evaluate(message(text).copy(flagged = 1), group))
                }
            }
    }

    @Test fun aConcreteDirectAskOrUpdateCanPassButGroupsAreNotAssumedToAddressMe() {
        val direct = message("刚才说的测量报告，能不能今晚发我一份？")
        assertEquals(NotificationRelevance.Kind.DIRECT_ASK, NotificationRelevance.evaluate(direct, false))
        assertEquals(NotificationRelevance.Kind.LOCAL_ONLY, NotificationRelevance.evaluate(direct, true))
        assertEquals(NotificationRelevance.Kind.DIRECT_UPDATE,
            NotificationRelevance.evaluate(message("明天下午三点开会，带合同"), false))
        assertEquals(NotificationRelevance.Kind.LOCAL_ONLY, NotificationRelevance.evaluate(direct.copy(recalled = 1), false))
        assertEquals(NotificationRelevance.Kind.LOCAL_ONLY, NotificationRelevance.evaluate(direct.copy(archived = 1), false))
        assertEquals(NotificationRelevance.Kind.LOCAL_ONLY, NotificationRelevance.evaluate(direct.copy(source = "paste"), false))
        assertEquals(NotificationRelevance.Kind.DIRECT_ASK, NotificationRelevance.evaluate(direct.copy(sender = "对方资料名"), false))
        assertEquals(NotificationRelevance.Kind.LOCAL_ONLY, NotificationRelevance.evaluate(direct.copy(sender = "群成员"), false))
        assertEquals(NotificationRelevance.Kind.LOCAL_ONLY, NotificationRelevance.evaluate(direct.copy(peerName = "宿舍聊天群"), false))
    }

    @Test fun exactBareReplyDeadlineAppliesOnlyToADirectCommandInAPrivateChat() {
        val text = "明天晚上八点前回我确认"
        assertEquals(NotificationRelevance.Kind.DIRECT_ASK, NotificationRelevance.evaluate(message(text), false))
        assertEquals(NotificationRelevance.Kind.LOCAL_ONLY, NotificationRelevance.evaluate(message(text), true))
        for (quoted in listOf("我让李同学$text", "「$text」", "转发：$text", "$text，是发给小王的")) {
            assertEquals(quoted, NotificationRelevance.Kind.LOCAL_ONLY,
                NotificationRelevance.evaluate(message(quoted), false))
        }
    }

    @Test fun evenALeadingGroupAddressHintCanBeTypedByASenderAndStaysLocal() {
        val addressed = message("[有人@我] 麻烦你今晚九点前确认实训表").copy(appSource = "qq")
        val kind = NotificationRelevance.evaluate(addressed, true)
        assertEquals(NotificationRelevance.Kind.LOCAL_ONLY, kind)
        assertFalse(kind.scheduledEligible)
        assertFalse(kind.autoMemoEligible)
        for (txt in listOf("@任意昵称 请确认报名表", "据说 [有人@我] 麻烦你确认实训表",
            "[有人@我] @阿杰 请确认实训表", "[有人@我] 好的", "[有人@我] 「请今晚确认表格」",
            "[有人@我] 请你问他明天是否提交，后面不用你管")) {
            assertEquals(txt, NotificationRelevance.Kind.LOCAL_ONLY,
                NotificationRelevance.evaluate(addressed.copy(content = txt), true))
        }
    }

    @Test fun substantiveWholeGroupUpdateIsReadableNotAnAutomaticPersonalMemo() {
        val notice = message("@所有人 全体同学请注意：明早八点的实训改到二号楼教室")
        val kind = NotificationRelevance.evaluate(notice, true)
        assertEquals(NotificationRelevance.Kind.GROUP_NOTICE, kind)
        assertTrue(kind.priorityEligible)
        assertFalse(kind.autoMemoEligible)
        for (txt in listOf("@所有人 周末开心", "【群公告】三组同学明早八点去实训教室，请确认",
            "【群公告】王同学负责明早提交实训报告", "今天改期，转发：有人说明天提交作业")) {
            assertEquals(txt, NotificationRelevance.Kind.LOCAL_ONLY,
                NotificationRelevance.evaluate(notice.copy(content = txt), true))
        }
    }
}
