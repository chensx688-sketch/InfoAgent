package com.infoagent.ui.agent

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.infoagent.InfoAgentAppUi
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.nav.DeepLink
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h740dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BriefDetailSpaceUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun realNotificationDestinationOpensCitedOriginalAtLargeFont() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val day = DayBoundary.today()
        val now = System.currentTimeMillis()
        val text = "合成原话：实训手簿请在下一节课提交"
        val evidenceId = runBlocking {
            db.messageDao().insert(WechatMessageEntity(
                peerId = "brief-fixture", peerName = "长标题的合成实训消息来源", sender = "合成发送者",
                direction = "IN", msgType = "text", content = text, ts = now, firstTs = now, lastTs = now,
                dedupKey = "brief-detail-space",
            ))
        }
        val sliceId = runBlocking {
            db.briefSliceDao().insert(BriefSliceEntity(
                bizDate = day, trigger = "MORNING", seq = 1, fromTs = now - 1000, toTs = now,
                state = "OK", createdAt = now, newCount = 1,
                payloadJson = """
                  {"advice":[{"who":"较长事项称谓用于验证换行","ask":"交实训手簿","say":"好的，我会提交",
                   "why":"老师通知了提交时间","kind":"reply","basis":"原文","due":"下一节课",
                   "refs":[$evidenceId]}],"wechat_points":[],"memo_status":{"done":0},"plan":{"timeline":[]}}
                """.trimIndent(),
            ))
        }
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.35f)) {
                InfoAgentTheme(darkTheme = true) { InfoAgentAppUi(deepLink = DeepLink(sliceId, day, 42)) }
            }
        }
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("怎么办")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("brief-timeline-list").performScrollToNode(hasText("看原文"))
        compose.onNodeWithText("看原文").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
        compose.onNodeWithText("简报依据").assertIsDisplayed()
    }
}
