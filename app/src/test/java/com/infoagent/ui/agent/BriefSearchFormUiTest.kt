package com.infoagent.ui.agent

import android.app.Application
import android.content.ComponentName
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import com.infoagent.enrich.SearchResult
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.robolectric.Shadows.shadowOf
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class BriefSearchFormUiTest {
    private val compose = createComposeRule()

    // The full Gradle test manifest declares this activity. A direct offline JVM has no
    // merged manifest, so register the same generic host before the test rule launches it.
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val context = ApplicationProvider.getApplicationContext<Context>()
            shadowOf(context.packageManager).addActivityIfNotPresent(ComponentName(context, ComponentActivity::class.java))
        }
    }).around(compose)

    @Test fun settingsAndRestorationNeverSubmitAndFailureCanBeRetried() {
        val ready = mutableStateOf<Boolean?>(false)
        val calls = mutableListOf<String>()
        var settings = 0
        val restore = StateRestorationTester(compose)
        restore.setContent {
            InfoAgentTheme(darkTheme = false) {
                BriefSearchForm(ready.value, onOpenConfiguration = { settings++ }) { query ->
                    calls += query
                    if (calls.size == 1) SearchResult(error = "模拟暂不可搜索")
                    else SearchResult(line = "模拟返回")
                }
            }
        }
        compose.onNodeWithTag("brief-search-query").performTextReplacement("  测量仪器  ")
        compose.onNodeWithText("联网搜索").assertDoesNotExist()
        compose.onNodeWithText("打开搜索设置").performClick()
        assertEquals(1, settings)
        assertEquals(emptyList<String>(), calls)
        restore.emulateSavedInstanceStateRestore()
        compose.runOnIdle { ready.value = true }
        compose.onNodeWithText("联网搜索").assertIsEnabled()
        assertEquals(emptyList<String>(), calls)
        compose.onNodeWithText("联网搜索").performClick()
        compose.onNodeWithText("模拟暂不可搜索").assertExists()
        compose.onNodeWithText("联网搜索").performClick()
        compose.onNodeWithText("模拟返回").assertExists()
        assertEquals(listOf("测量仪器", "测量仪器"), calls)
    }
}
