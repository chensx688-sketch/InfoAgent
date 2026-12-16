package com.infoagent.ui.agent

import com.infoagent.agent.model.Advice
import com.infoagent.agent.model.Brief
import com.infoagent.agent.model.BriefPlan
import com.infoagent.agent.model.MemoStatus
import com.infoagent.agent.model.PendingMemo
import com.infoagent.agent.model.Recommendation
import com.infoagent.agent.model.TimelineItem
import com.infoagent.agent.model.TomorrowPlan
import com.infoagent.agent.model.TopicCluster
import com.infoagent.agent.model.WechatPoint
import com.infoagent.data.db.BriefSliceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 时间轴折叠行「一句话」的取值规则。
 *
 * 这段逻辑决定用户第一眼看到什么，但没有 UI 也不连数据库，是整套简报 UI 里
 * 最值得先钉死的一块：优先级一旦被改乱（比如把时间线提到建议前面），
 * 页面不会报错，只会变成「每天都有一条没用的概括」，很难被测试之外的手段发现。
 */
class TimelineSummaryTest {

    private fun brief(
        advice: List<Advice> = emptyList(),
        topics: List<TopicCluster> = emptyList(),
        wechat: List<WechatPoint> = emptyList(),
        recs: List<Recommendation> = emptyList(),
        timeline: List<TimelineItem> = emptyList(),
        tomorrow: TomorrowPlan? = null,
    ) = Brief(
        window = "MORNING",
        generatedAt = "2026-12-02T10:00:00",
        wechatPoints = wechat,
        memoStatus = MemoStatus(done = 0),
        plan = BriefPlan(timeline = timeline),
        recommendations = recs,
        advice = advice,
        topics = topics,
        tomorrow = tomorrow,
    )

    private fun slice(state: String, newCount: Int = 0) = BriefSliceEntity(
        bizDate = "2026-12-02",
        seq = 1,
        trigger = "MANUAL",
        fromTs = 0L,
        toTs = 1L,
        newCount = newCount,
        state = state,
        createdAt = 0L,
    )

    @Test
    fun `建议优先_并带上是谁在等`() {
        val s = TimelineSummary.of(
            brief(
                advice = listOf(Advice(who = "王总", ask = "明天三点开会")),
                topics = listOf(TopicCluster(name = "合同", points = listOf("已发对方"))),
            ),
        )
        assertEquals("王总：明天三点开会", s)
    }

    @Test
    fun `建议内容为空白时不应占用首行`() {
        val s = TimelineSummary.of(
            brief(
                advice = listOf(Advice(who = "王总", ask = "   ")),
                topics = listOf(TopicCluster(name = "合同", points = listOf("已发对方"))),
            ),
        )
        assertEquals("合同：已发对方", s)
    }

    @Test
    fun `事项优先于按会话的要点`() {
        val s = TimelineSummary.of(
            brief(
                topics = listOf(TopicCluster(name = "报价", points = listOf("等对方回"))),
                wechat = listOf(WechatPoint(conv = "张三", point = "在吗")),
            ),
        )
        assertEquals("报价：等对方回", s)
    }

    @Test
    fun `会话要点带会话名_没有名字时只给内容`() {
        val named = TimelineSummary.of(brief(wechat = listOf(WechatPoint(conv = "张三", point = "合同已发"))))
        assertEquals("张三：合同已发", named)

        val anonymous = TimelineSummary.of(brief(wechat = listOf(WechatPoint(conv = "", point = "合同已发"))))
        assertEquals("合同已发", anonymous)
    }

    @Test
    fun `推荐与时间线依次兜底`() {
        val byRec = TimelineSummary.of(brief(recs = listOf(Recommendation(text = "记得回李姐"))))
        assertEquals("记得回李姐", byRec)

        val byTimeline = TimelineSummary.of(
            brief(timeline = listOf(TimelineItem(time = "15:00", title = "交周报"))),
        )
        assertEquals("交周报", byTimeline)
    }

    @Test
    fun `明天的待办放在最后兜底_并带前缀`() {
        val s = TimelineSummary.of(
            brief(tomorrow = TomorrowPlan(todos = listOf(PendingMemo("交周报")))),
        )
        assertEquals("明天：交周报", s)
    }

    @Test
    fun `完全没有内容时返回空串_交给调用方显示空态`() {
        assertEquals("", TimelineSummary.of(brief()))
        assertEquals("", TimelineSummary.of(null))
    }

    @Test
    fun `超长内容压成单行并截断`() {
        val long = buildString {
            repeat(30) { append("开会 ") }
            append("带合同\n和报价单")
        }
        val s = TimelineSummary.trim(long)
        assertTrue("不应超过 ${TimelineSummary.MAX_CHARS} 字，实际 ${s.length}", s.length <= TimelineSummary.MAX_CHARS)
        assertTrue("截断后要有省略号", s.endsWith("…"))
        assertFalse("不能把换行带进折叠行", s.contains("\n"))
    }

    @Test
    fun `没有内容时按状态说明原因_不留空白`() {
        assertEquals("这次没生成出来", TimelineSummary.fallback(slice("FAILED")))
        assertEquals("没有新消息，已跳过", TimelineSummary.fallback(slice("SKIPPED")))
        assertEquals("正在生成…", TimelineSummary.fallback(slice("RUNNING")))
        assertEquals("新增 7 条消息", TimelineSummary.fallback(slice("OK", newCount = 7)))
        assertEquals("这次没有新的内容", TimelineSummary.fallback(slice("OK", newCount = 0)))
    }
    @Test
    fun leadKeepsActionWhenEarlierAdviceIsBlank() {
        val action = "请在今天确认实训集合地点与时间，并给负责人回复。".repeat(3)
        val input = brief(advice = listOf(Advice(who = "空行", ask = " "), Advice(who = "老师", ask = action)))
        assertTrue(TimelineSummary.leadOf(input).startsWith("老师：请在今天确认"))
        assertTrue(TimelineSummary.leadOf(input).length > TimelineSummary.of(input).length)
    }

    @Test
    fun latestFailureDoesNotReplaceLastGoodLead() {
        val good = slice("OK").copy(id = 2)
        assertEquals(good, TimelineSummary.latestSuccessful(listOf(
            slice("OK").copy(id = 1), good, slice("FAILED").copy(id = 3), slice("SKIPPED").copy(id = 4),
        )))
        assertEquals(null, TimelineSummary.latestSuccessful(listOf(slice("FAILED"))))
    }

    @Test
    fun configMessagesAreDifferentFromSocketOrPermissionErrors() {
        assertTrue(isModelSetupIssue("还没有配置 API（设置里填写接口地址与 Key）"))
        assertTrue(isModelSetupIssue("API Key 无效，请到设置检查"))
        assertFalse(isModelSetupIssue("连接超时"))
        assertFalse(isModelSetupIssue("通知使用权未开启"))
    }
}
