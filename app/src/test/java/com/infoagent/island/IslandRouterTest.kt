package com.infoagent.island

import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.util.MessageSanitizer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 岛装饰默认关闭：没开开关时不能往通知里塞焦点 extras（澎湃会显示成浮窗） */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IslandRouterTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val payload = IslandPayload(key = "k", title = "t", content = "c")

    @Before
    fun reset() {
        context.getSharedPreferences("ui_state", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun builder() = Notification.Builder(context, "test")

    @Test
    fun `未开启时不加任何焦点 extras`() {
        val b = builder()
        IslandRouter.decorate(context, b, payload, manufacturer = "Xiaomi")
        assertFalse(b.extras?.containsKey("miui.focus.notification") == true)
    }

    @Test
    fun `开启后小米设备才加焦点 extras`() {
        context.getSharedPreferences("ui_state", Context.MODE_PRIVATE)
            .edit().putBoolean("island_enabled", true).commit()
        val b = builder()
        IslandRouter.decorate(context, b, payload, manufacturer = "Xiaomi")
        assertTrue(b.extras?.containsKey("miui.focus.notification") == true)

        val other = builder()
        IslandRouter.decorate(context, other, payload, manufacturer = "Google")
        assertFalse(other.extras?.containsKey("miui.focus.notification") == true)
    }
}
