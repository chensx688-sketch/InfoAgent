package com.infoagent

import android.app.Application
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.VectorDrawable
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LauncherArtResourceTest {
    @Test fun manifestSelectsAdaptiveLauncherArtWithoutChangingNameOrNotificationResource() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        assertEquals("com.infoagent", context.packageName)
        val info = context.packageManager.getApplicationInfo(context.packageName, 0)
        assertTrue(info.icon in setOf(R.mipmap.infoagent_launcher, R.mipmap.infoagent_launcher_round))
        assertEquals(context.getString(R.string.app_name), info.loadLabel(context.packageManager).toString())
        assertTrue(context.getDrawable(R.mipmap.infoagent_launcher) is AdaptiveIconDrawable)
        assertTrue(context.getDrawable(R.mipmap.infoagent_launcher_round) is AdaptiveIconDrawable)
        assertTrue(context.getDrawable(R.drawable.ic_launcher) is VectorDrawable)
    }
}
