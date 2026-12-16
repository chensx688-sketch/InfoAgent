package com.infoagent.ui.agent

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.infoagent.remind.BriefDurablePlanStore.HealthPhase
import com.infoagent.ui.theme.InfoAgentTheme
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ScheduledBriefHealthUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun collapsedStatusDoesNotClaimDeliveryAndExpandedShowsIndependentFacts() {
        val state = BriefHealthUi(
            next = BriefHealthEntry("上午", "明天 10:00", BriefHealthPhase.Planned),
            recent = listOf(
                BriefHealthEntry("上午", "10:00", BriefHealthPhase.NoContent),
                BriefHealthEntry("下午", "13:30", BriefHealthPhase.Failed, "14:01"),
                BriefHealthEntry("晚间", "22:00", BriefHealthPhase.GeneratedLate, "22:19"),
            ),
            lastMissed = BriefHealthEntry("晚间", "12月15日 22:00", BriefHealthPhase.MissedWindow),
            alert = BriefAlertSetting.ChannelBlocked,
            capture = BriefCaptureSetting.NotConnected,
            backgroundRestricted = true,
            memoAlert = MemoAlertSetting.Permitted,
            memoExactAllowed = false,
        )
        val expanded = mutableStateOf(false)
        var refreshes = 0
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                BriefHealthCard(state, expanded.value, { expanded.value = !expanded.value }, { refreshes++ })
            }
        }
        compose.onNodeWithText("下次计划：明天 10:00 上午").assertIsDisplayed()
        compose.onNodeWithText("正常跳过", substring = true).assertDoesNotExist()
        compose.onNodeWithText("查看详情").performClick()
        compose.onNodeWithText("正常跳过：没有相关内容").assertExists()
        compose.onNodeWithText("此前错过的档期").assertExists()
        compose.onNodeWithText("12月15日 22:00 晚间").assertExists()
        compose.onNodeWithText("超过补跑时限，未补跑").assertExists()
        compose.onNodeWithText("本次生成失败", substring = true).assertExists()
        compose.onNodeWithText("已生成，完成时间晚于计划", substring = true).assertExists()
        compose.onNodeWithText("系统后台：当前限制此应用").assertExists()
        compose.onNodeWithText("消息采集：已有通知使用权，当前未连接").assertExists()
        compose.onNodeWithText("简报通知：此类别已关闭", substring = true).assertExists()
        compose.onNodeWithText("备忘通知：系统允许").assertExists()
        compose.onNodeWithText("备忘精确提醒：未授权，提醒可能延后").assertExists()
        compose.onNodeWithText("要检查采集连接", substring = true).assertExists()
        compose.onNodeWithText("刷新状态").performClick()
        assertEquals(1, refreshes)
    }

    @Test
    fun unmappedAbsenceAndDurableEvidenceStayDistinct() {
        assertEquals("未读取到已登记的下一档计划", BriefHealthUi().summary())
        assertEquals("暂时未能读取简报记录", BriefHealthUi(loadFailed = true).summary())
        fun summary(phase: HealthPhase) = BriefHealthUi(recent = listOf(
            BriefHealthEntry("下午", "13:30", briefHealthPhase(phase)),
        )).summary()
        assertEquals("有档期已到时，尚未记录领取", summary(HealthPhase.DUE_UNCLAIMED))
        assertEquals("有一份简报已启动，结果尚未确认", summary(HealthPhase.RUNNING_UNCONFIRMED))
        assertEquals(BriefHealthPhase.MissedWindow, briefHealthPhase(HealthPhase.MISSED_WINDOW))
        assertEquals(BriefHealthPhase.NoContent, briefHealthPhase(HealthPhase.NO_CONTENT))
        assertEquals(BriefHealthPhase.SetupNeeded, briefHealthPhase(HealthPhase.MODEL_CONFIG))
        assertEquals(BriefHealthPhase.Limited, briefHealthPhase(HealthPhase.BUDGET))
        assertEquals(BriefHealthPhase.Unknown, briefHealthPhase(HealthPhase.AMBIGUOUS))
        val now = Instant.parse("2026-12-16T14:15:00Z").toEpochMilli()
        val at = Instant.parse("2026-12-17T02:00:00Z").toEpochMilli()
        assertEquals("明天 10:00", briefHealthTime(at, now, ZoneId.of("Asia/Shanghai")))
    }
}
