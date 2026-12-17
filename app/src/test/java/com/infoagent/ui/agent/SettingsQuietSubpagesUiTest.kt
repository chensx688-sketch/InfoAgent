package com.infoagent.ui.agent

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h740dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SettingsQuietSubpagesUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before fun reset() {
        InfoAgentDatabase.resetSingletonForTest()
        compose.activity.applicationContext.deleteDatabase("info_agent.db")
    }

    @Test fun sevenOfflineSectionsKeepControlsAndImportantWarnings() {
        val section = mutableStateOf("capture")
        val vm = SettingsViewModel(compose.activity.application)
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                key(section.value) { SettingsScreen(section = section.value, vm = vm, onBack = {}) }
            }
        }
        fun page(name: String, anchor: String, protected: String?, removed: String?) {
            compose.runOnIdle { section.value = name }
            compose.waitUntil(15_000) { compose.onAllNodes(hasText(anchor)).fetchSemanticsNodes().isNotEmpty() }
            protected?.let { compose.onNodeWithText(it, substring = true).assertExists() }
            removed?.let { compose.onNodeWithText(it, substring = true).assertDoesNotExist() }
        }
        page("capture", "权限状态", "还没有会话记录", "决定哪些会话的通知可以采集")
        page("permissions", "通知与精确提醒", "影响备忘的提醒方式", null)
        page("brief", "保存并重排", "系统可能延迟", "按保存的时间安排生成")
        page("model", "保存设置", "可能产生少量费用", null)
        page("enrich", "保存配置", "搜索接口地址", "这里仅管理搜索接口")
        page("data", "导入恢复", "备份保存到你选的位置，含聊天正文，不含 API Key", "按 dedup_key 跳过")
        compose.onNodeWithText("导出到本机", substring = true).assertDoesNotExist()
        compose.onNodeWithText("打开回收站").assertExists()
        compose.onNodeWithText("30 天后自动清理", substring = true).assertExists()
        // The Cloud page reads AndroidKeyStore in LaunchedEffect, which Robolectric
        // does not provide here. Exercise that eighth real page on the Android 16 AVD.
        page("about", "隐私说明", "数据只存本机", null)
    }
}
