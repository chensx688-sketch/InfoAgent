package com.infoagent

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.infoagent.cloud.ManifestSources
import com.infoagent.remind.NotificationChannels
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ProductBrandTest {
    @Test fun launcherAndUpdateUseNewDisplayNameWithoutChangingCompatibilityKeys() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val named = context.getString(R.string.app_name)
        assertEquals("for you", named)
        assertEquals(named, context.applicationInfo.loadLabel(context.packageManager).toString())
        assertEquals(R.string.app_name, context.applicationInfo.labelRes)
        assertEquals("for you 有新版本 1.10.10", context.getString(R.string.app_update_title, named, "1.10.10"))
        assertEquals("关于 for you", context.getString(R.string.app_about, named))
        assertEquals("com.infoagent", context.packageName)
        assertEquals("key_time_reminder", NotificationChannels.KEY_TIME)
        assertEquals("cloud_update", NotificationChannels.CLOUD)
        assertEquals("https://raw.githubusercontent.com/chensx688-sketch/InfoAgent/main/cloud/update.json", ManifestSources.default)
    }
}