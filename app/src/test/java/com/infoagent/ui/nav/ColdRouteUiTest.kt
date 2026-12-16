package com.infoagent.ui.nav

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.infoagent.InfoAgentAppUi
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ColdRouteUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun memoNotificationColdRouteWaitsForGraphAndBackReturnsToToday() {
        compose.setContent { InfoAgentTheme(darkTheme = false) { InfoAgentAppUi(initialRoute = "memos") } }
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodes(hasText("新增备忘")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("待处理", substring = true).assertIsDisplayed()
        compose.onNodeWithText("新增备忘").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("返回").assertDoesNotExist()
    }

    @Test fun briefingNotificationColdRouteAlsoWaitsForTheGraph() {
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                InfoAgentAppUi(deepLink = DeepLink(sliceId = 76, date = DayBoundary.today(), token = 1))
            }
        }
        compose.onNodeWithContentDescription("返回").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithContentDescription("返回").assertDoesNotExist()
    }
}
