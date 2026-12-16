package com.infoagent.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class HistoryBySourceTest {
    @Test fun scopedHistoryFiltersBeforePaginationAndKeepsPasteSeparate() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, InfoAgentDatabase::class.java).allowMainThreadQueries().build()
        try {
            val d = db.messageDao()
            fun row(ts: Long, app: String, origin: String = "notification") = WechatMessageEntity(
                peerId = "同名群", peerName = "同名群", sender = "成员-$app",
                direction = "IN", msgType = "text", content = "$app-$ts",
                ts = ts, firstTs = ts, lastTs = ts, dedupKey = "$ts-$app-$origin",
                appSource = app, source = origin)
            d.insert(row(10, "wechat"))
            d.insert(row(11, "wechat"))
            (20L..23L).forEach { d.insert(row(it, "qq")) }
            val paste = d.insert(row(99, "wechat", "paste"))
            assertEquals(listOf(11L), d.observeScopedMessages("同名群", "wechat", "notification", 1).first().map { it.ts })
            assertEquals(listOf(10L, 11L), d.observeScopedMessages("同名群", "wechat", "notification", 2).first().map { it.ts })
            assertEquals(listOf(22L, 23L), d.observeScopedMessages("同名群", "qq", "notification", 2).first().map { it.ts })
            assertEquals(listOf("paste"), d.observeExactMessage(paste).first().map { it.source })
            assertEquals(mapOf(("wechat" to "notification") to 2, ("qq" to "notification") to 4,
                ("wechat" to "paste") to 1), d.observeHistoryPreviews().first().associate { (it.appSource to it.origin) to it.count })
        } finally {
            db.close()
        }
    }

    @Test fun explicitOwnDirectionIsRequiredAndGroupNameIsNotAnAuthor() {
        val m = WechatMessageEntity(peerId = "项目组", peerName = "项目组", sender = "项目组", direction = "IN",
            msgType = "text", ts = 1L, firstTs = 1L, lastTs = 1L, dedupKey = "a")
        val speaker = com.infoagent.ui.messages.MessageTranscript::speakerOf
        assertEquals("未知发言者", speaker(m))
        assertEquals("未知发言者", speaker(m.copy(sender = "")))
        assertEquals("未知发言者", speaker(m.copy(sender = "我")))
        assertEquals("组员昵称", speaker(m.copy(sender = "组员昵称")))
        assertEquals("我", speaker(m.copy(direction = "OUT")))
    }
}
