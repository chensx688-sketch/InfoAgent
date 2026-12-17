package com.infoagent.ui.design

import android.animation.ValueAnimator
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Deliberately independent of which dock material or Activity calls the shared helper. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MotionResumePolicyUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun resumesWithLatestPlatformPolicyOnTheSameLifecycleOwner() {
        val activityOwner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val original = ValueAnimator.getDurationScale()
        try {
            compose.runOnUiThread {
                scale(1f)
                activityOwner.lifecycle.currentState = Lifecycle.State.RESUMED
            }
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides activityOwner) {
                    Text(if (rememberReduceMotion()) "reduce" else "animate")
                }
            }
            compose.onNodeWithText("animate").assertIsDisplayed()
            compose.runOnUiThread {
                activityOwner.lifecycle.currentState = Lifecycle.State.CREATED
                scale(0f)
                activityOwner.lifecycle.currentState = Lifecycle.State.RESUMED
            }
            compose.onNodeWithText("reduce").assertIsDisplayed()
            compose.runOnUiThread {
                activityOwner.lifecycle.currentState = Lifecycle.State.CREATED
                scale(1f)
                activityOwner.lifecycle.currentState = Lifecycle.State.RESUMED
            }
            compose.onNodeWithText("animate").assertIsDisplayed()
        } finally {
            compose.runOnUiThread {
                scale(original)
                activityOwner.lifecycle.currentState = Lifecycle.State.DESTROYED
            }
        }
    }

    private fun scale(value: Float) {
        ReflectionHelpers.callStaticMethod<Unit>(ValueAnimator::class.java, "setDurationScale",
            ReflectionHelpers.ClassParameter.from(Float::class.javaPrimitiveType!!, value))
    }
}
