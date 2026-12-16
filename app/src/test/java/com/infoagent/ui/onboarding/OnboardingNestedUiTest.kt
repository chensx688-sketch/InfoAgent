package com.infoagent.ui.onboarding

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.infoagent.ui.theme.InfoAgentTheme
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w320dp-h420dp-xhdpi")
class OnboardingNestedUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun narrowLargeFontStillAllowsFinishingWithoutPermissionsOrModel() {
        val finished = AtomicBoolean(false)
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.5f)) {
                InfoAgentTheme(darkTheme = false) { OnboardingScreen(onDone = { finished.set(true) }) }
            }
        }
        fun touch(label: String) = compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("长期记忆会发送", substring = true).assertExists()
        touch("开始配置")
        compose.onNodeWithText("去系统设置开启").performScrollTo().assertIsDisplayed()
        touch("暂不授权，继续")
        touch("高级选项（默认 DeepSeek，一般不用改）")
        compose.onNodeWithText("服务地址").performScrollTo().assertIsDisplayed()
        touch("先跳过，稍后再填")
        touch("开始使用")
        compose.waitUntil(10_000) { finished.get() }
    }
}
