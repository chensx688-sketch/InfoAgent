package com.infoagent.ui.today

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.infoagent.ui.theme.InfoAgentTheme
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w320dp-h420dp-xhdpi")
class TodayFeedbackUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun largeTextUndoStaysOnItsOwnLineAboveTheDockAndStillWorks() {
        val undone = AtomicBoolean(false)
        val message = "这项备忘已处理，可以撤销本次更改"
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.5f)) {
                InfoAgentTheme(darkTheme = true) {
                    Box(Modifier.fillMaxWidth().height(300.dp)) {
                        val state = remember { SnackbarHostState() }
                        LaunchedEffect(Unit) {
                            undone.set(state.showSnackbar(message, "撤销", duration = SnackbarDuration.Indefinite)
                                == SnackbarResult.ActionPerformed)
                        }
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(72.dp).testTag("dock-limit"))
                        TodayFeedbackHost(state, Modifier.align(Alignment.BottomCenter).padding(bottom = 72.dp))
                    }
                }
            }
        }
        val text = compose.onNodeWithText(message).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val undo = compose.onNodeWithText("撤销").assertIsDisplayed()
        val undoBounds = undo.fetchSemanticsNode().boundsInRoot
        val dockTop = compose.onNodeWithTag("dock-limit").fetchSemanticsNode().boundsInRoot.top
        assertTrue(undoBounds.top >= text.bottom)
        assertTrue(undoBounds.bottom <= dockTop)
        undo.performClick()
        compose.waitUntil(5_000) { undone.get() }
    }
}
