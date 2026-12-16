package com.infoagent.ui.messages

import android.app.Application
import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DayBoundary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ScopedDayTranscriptTest {
    val day = "2026-12-16"
    val range = DayBoundary.dayRange(day)

    fun row(key: String, ts: Long, app: String = "wechat", origin: String = "notification", recalled: Long = 0) =
        WechatMessageEntity(
            peerId = "同名群", peerName = "同名群", sender = "测试",
            direction = "IN", msgType = "text", content = "记录 $key", ts = ts, firstTs = ts, lastTs = ts,
            source = origin, appSource = app, dedupKey = key, recalled = recalled,
        )

    @Test fun copiesWholeTrustedDayRatherThanVisiblePageAndExcludesOtherSources() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "scoped-day-copy.db"
        context.deleteDatabase(name)
        val db = InfoAgentDatabase.build(context, name)
        try {
            val dao = db.messageDao()
            db.withTransaction {
                for (i in 0 until 500) dao.insert(row("m$i", range[0] + i))
                dao.insert(row("not-qq", range[0] + 3, app = "qq"))
                dao.insert(row("not-paste", range[0] + 4, origin = "paste"))
                dao.insert(row("not-recalled", range[0] + 5, recalled = 1))
                dao.insert(row("not-tomorrow", range[1]))
            }
            val (count, messages) = db.withTransaction {
                dao.countTranscriptDay("同名群", "wechat", range[0], range[1]) to
                    dao.transcriptDay("同名群", "wechat", range[0], range[1], 1500)
            }
            assertEquals(500, count)
            assertEquals(500, messages.size)
            val text = MessageTranscript.dayText(messages, day, "同名群")
            assertTrue(text.contains("500 条"))
            assertTrue(text.contains("记录 m0\n"))
            assertTrue(text.endsWith("记录 m499"))
            assertFalse(text.contains("not-"))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun aClusterAcrossMidnightHasTwoExactCopyDates() {
        val a = row("prior", range[0] - 15_000).copy(id = 10)
        val b = row("today", range[0] + 10_000).copy(id = 11)
        val dates = ChatRows.build(listOf(a, b), isGroup = true)
            .filterIsInstance<ChatRow.Separator>().map { it.localDate }
        assertEquals(listOf("2026-12-15", day), dates)
        assertFalse(MessageTranscript.dayText(listOf(a, b.copy(recalled = 1)), day, "同名群").contains("today"))
    }
}
