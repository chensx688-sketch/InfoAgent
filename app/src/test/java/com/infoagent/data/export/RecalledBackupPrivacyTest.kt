package com.infoagent.data.export

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoSourceEntity
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MemoRepository
import com.infoagent.data.repo.MessageRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RecalledBackupPrivacyTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val dbs = mutableListOf<InfoAgentDatabase>()
    private fun db(name: String): InfoAgentDatabase {
        context.deleteDatabase(name)
        return InfoAgentDatabase.build(context, name).also(dbs::add)
    }
    @After fun close() { dbs.forEach { it.close() } }

    private val privateText = "SYNTH-RECALLED-BODY-5812"
    private val privateAttachment = "SYNTH-EXCLUSIVE-QUOTE-5813"
    private val stillShown = "SYNTH-NORMAL-BODY-5814"
    private val sharedPayload = "SYNTH-SHARED-PAYLOAD-5815"
    private val approvedCopy = "SYNTH-USER-EDITED-MEMO-5816"

    private suspend fun seed(db: InfoAgentDatabase): Pair<Long, Long> {
        val repo = MessageRepository(db)
        suspend fun msg(text: String, ts: Long) = (repo.ingest(
            IncomingMessage("wechat", "q-backup", "合成备份群", "合成甲", "IN", "text", text, ts),
        ) as IngestResult.Created).id
        val revoked = msg(privateText, 1000L)
        val normal = msg(stillShown, 2000L)
        val sql = db.openHelper.writableDatabase
        sql.execSQL("INSERT INTO attach_item(msg_id,type,content,ts) VALUES(?,?,?,?)", arrayOf(revoked, "QUOTE", privateAttachment, 1000L))
        sql.execSQL("INSERT INTO attach_item(msg_id,type,content,ts) VALUES(?,?,?,?)", arrayOf(revoked, "URL", sharedPayload, 1000L))
        sql.execSQL("INSERT INTO attach_item(msg_id,type,content,ts) VALUES(?,?,?,?)", arrayOf(normal, "URL", sharedPayload, 2000L))
        val memo = MemoRepository(db).add("TEMP", approvedCopy, reminderLeadMinutes = -1)
        db.memoDao().insertSource(MemoSourceEntity(memo, revoked))
        return revoked to normal
    }

    @Test fun newExportMasksRevokedExactBodyAndExclusiveAttachmentsButKeepsLiveCopy() = runBlocking {
        val source = db("export-recalled-privacy.db")
        val (revoked, normal) = seed(source)
        val identityBefore = requireNotNull(source.messageDao().findById(revoked)).dedupKey
        MessageRepository(source).markRecalled(revoked)
        val text = ExportService(source).export()
        val tables = JSONObject(text).getJSONObject("tables")
        val rows = tables.getJSONArray("wechat_message")
        val byId = (0 until rows.length()).map(rows::getJSONObject).associateBy { it.getLong("id") }
        assertEquals(setOf(revoked, normal), byId.keys)
        val tombstone = byId.getValue(revoked)
        assertEquals(1L, tombstone.getLong("recalled"))
        assertEquals(identityBefore, tombstone.getString("dedup_key"))
        assertEquals("", tombstone.getString("content"))
        assertFalse(text.contains(privateText))
        assertFalse(text.contains(privateAttachment))
        val attachments = tables.getJSONArray("attach_item")
        assertEquals(1, attachments.length())
        assertEquals(normal, attachments.getJSONObject(0).getLong("msg_id"))
        assertEquals(sharedPayload, attachments.getJSONObject(0).getString("content"))
        assertEquals(stillShown, byId.getValue(normal).getString("content"))
        assertTrue(text.contains(approvedCopy))
        assertEquals(revoked, tables.getJSONArray("memo_source").getJSONObject(0).getLong("msg_id"))
        // The sanitizer does not rewrite this device's existing store.
        assertEquals(privateText, source.messageDao().findById(revoked)?.content)
        assertEquals(2, source.messageDao().attachesOf(revoked).size)
    }

    @Test fun legacyImportSanitizesBeforeInsertAndRetainsExactReferences() = runBlocking {
        val source = db("import-recalled-legacy-source.db")
        val (revoked, normal) = seed(source)
        val rawBackup = JSONObject(ExportService(source).export()).put("schema_version", 6)
        val messages = rawBackup.getJSONObject("tables").getJSONArray("wechat_message")
        val original = (0 until messages.length()).map(messages::getJSONObject).single { it.getLong("id")==revoked }
        original.put("recalled", 1L)
        assertTrue(rawBackup.toString().contains(privateText))
        assertTrue(rawBackup.toString().contains(privateAttachment))
        val dst = db("import-recalled-legacy-destination.db")
        val outcome = ImportService(dst).restore(rawBackup.toString())
        assertEquals(2, outcome.messagesImported)
        val restored = requireNotNull(dst.messageDao().findByDedupKey(original.getString("dedup_key")))
        assertEquals(1L, restored.recalled)
        assertEquals("", restored.content)
        assertTrue(dst.messageDao().attachesOf(restored.id).isEmpty())
        val normalKey = requireNotNull(source.messageDao().findById(normal)).dedupKey
        val live = requireNotNull(dst.messageDao().findByDedupKey(normalKey))
        assertEquals(stillShown, live.content)
        assertEquals(sharedPayload, dst.messageDao().attachesOf(live.id).single().content)
        assertEquals(restored.id, dst.memoDao().sourcesOfMemo(1L).single().msgId)
        assertEquals(approvedCopy, dst.memoDao().byId(1L)?.text)
        val second=ImportService(dst).restore(rawBackup.toString())
        assertEquals(0,second.messagesImported)
        assertEquals(2,second.messagesSkipped)
        assertTrue(dst.messageDao().attachesOf(restored.id).isEmpty())
        assertEquals(1, dst.messageDao().attachesOf(live.id).size)
    }

    @Test fun importOlderActiveSnapshotCannotReattachPayloadToLocalRevokedIdentity() = runBlocking {
        val source = db("older-visible-backup-source.db")
        val (revoked, normal) = seed(source)
        val old = ExportService(source).export()
        val dst = db("older-visible-backup-destination.db")
        val localBody = requireNotNull(source.messageDao().findById(revoked))
        val localId = dst.messageDao().insert(localBody.copy(id = 0L, recalled = 1L, content = ""))
        val outcome = ImportService(dst).restore(old)
        assertEquals(1,outcome.messagesImported)
        assertEquals(1,outcome.messagesSkipped)
        assertTrue(dst.messageDao().attachesOf(localId).isEmpty())
        val normalKey = requireNotNull(source.messageDao().findById(normal)).dedupKey
        val live = requireNotNull(dst.messageDao().findByDedupKey(normalKey))
        assertEquals(sharedPayload,dst.messageDao().attachesOf(live.id).single().content)
    }

    @Test fun legacyTombstoneCannotAddPayloadToExistingActiveCopyOrOverwriteThatCopy() = runBlocking {
        val source = db("legacy-tombstone-over-local-source.db")
        val (revoked, normal) = seed(source)
        val old = JSONObject(ExportService(source).export()).put("schema_version", 6)
        val messages = old.getJSONObject("tables").getJSONArray("wechat_message")
        (0 until messages.length()).map(messages::getJSONObject).single { it.getLong("id") == revoked }
            .put("recalled", 1L)
        val dst = db("legacy-tombstone-over-local-destination.db")
        val sameIdentity = requireNotNull(source.messageDao().findById(revoked))
        val local = sameIdentity.copy(id = 0L, content = "SYNTHETIC LOCAL USER ORIGINAL")
        val localId = dst.messageDao().insert(local)
        val outcome = ImportService(dst).restore(old.toString())
        assertEquals(1, outcome.messagesImported)
        assertEquals(1, outcome.messagesSkipped)
        assertEquals(local.copy(id = localId), dst.messageDao().findById(localId))
        assertTrue(dst.messageDao().attachesOf(localId).isEmpty())
        val normalKey = requireNotNull(source.messageDao().findById(normal)).dedupKey
        val live = requireNotNull(dst.messageDao().findByDedupKey(normalKey))
        assertEquals(sharedPayload, dst.messageDao().attachesOf(live.id).single().content)
    }

}
