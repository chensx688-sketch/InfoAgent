package com.infoagent.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LegacyConversationPreferenceGuardTest {
    @Test fun simpleScopeCanPinButOldMenuCannotWriteAfterOtherAppArrives() = runBlocking<Unit> {
        val d = InfoAgentDatabase.build(ApplicationProvider.getApplicationContext<Context>(), "guard-menu-scope.db")
        try {
            val repo = MessageRepository(d)
            val peer = "合成同名"
            fun notice(app: String) = IncomingMessage(app, peer, peer, peer, "IN", "text", "合成内容", 100L)
            val guard = LegacyConversationPreferenceGuard(d)
            repo.ingest(notice("qq"))
            guard.update(peer, "qq", "notification") { it.setConversationPinned(peer, 1L) }
            assertEquals(1L, d.messageDao().conversation(peer)?.pinned)
            repo.ingest(notice("wechat"))
            assertNull(guard.update(peer, "qq", "notification") { error("stale QQ menu accessed shared preferences") })
            assertNull(guard.update(peer, "wechat", "notification") { error("shared name allowed a preference write") })
            assertEquals(1L, d.messageDao().conversation(peer)?.pinned)
            assertTrue(d.messageDao().focusPeers().isEmpty())
        } finally {
            d.close()
        }
    }
}
