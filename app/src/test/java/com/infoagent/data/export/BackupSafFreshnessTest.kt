package com.infoagent.data.export

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BackupSafFreshnessTest {
    @get:Rule val cache = TemporaryFolder()
    private val source = mutableListOf<InfoAgentDatabase>()
    private val raw = "SYNTH_BACKUP_WAITING_RECALL_029"
    private val quote = "SYNTH_SOURCE_QUOTE_030"

    private fun db(name: String): InfoAgentDatabase {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.deleteDatabase(name)
        return InfoAgentDatabase.build(ctx, name).also(source::add)
    }
    @After fun close() { source.forEach { it.close() } }

    private suspend fun seed(db: InfoAgentDatabase): Long {
        val row = MessageRepository(db).ingest(
            IncomingMessage("wechat", "scope", "合成", "合成人", "IN", "text", raw, 1000L),
        ) as IngestResult.Created
        db.openHelper.writableDatabase.execSQL("INSERT INTO attach_item(msg_id,type,content,ts) VALUES(?,?,?,?)",
            arrayOf(row.id, "QUOTE", quote, 1000L))
        return row.id
    }

    @Test fun recallDuringChooserReturnsToFreshExportAndDoesNotPublishPreflightBytes() = runBlocking {
        val db = db("synthetic-saf-picker-recall.db")
        val id = seed(db)
        val exporter = ExportService(db)
        assertTrue(exporter.export().contains(raw))
        BackupExportStage.preflight { exporter.exportTo(it) }
        assertTrue(cache.root.listFiles().orEmpty().isEmpty())
        // The user is still in Android's destination selector here.
        MessageRepository(db).markRecalled(id)
        val provider = ByteArrayOutputStream()
        var writeOpens = 0
        BackupExportStage.publishFresh(cache.root, { BackupPrivacyStamp.capture(db) }, { exporter.exportTo(it) },
            { writeOpens++; provider }, { ByteArrayInputStream(provider.toByteArray()) })
        assertEquals(1, writeOpens)
        val result = provider.toString("UTF-8")
        assertFalse(result.contains(raw))
        assertFalse(result.contains(quote))
        val tables = JSONObject(result).getJSONObject("tables")
        val marker = tables.getJSONArray("wechat_message").getJSONObject(0)
        assertEquals(id, marker.getLong("id"))
        assertEquals(1L, marker.getLong("recalled"))
        assertEquals("", marker.getString("content"))
        assertEquals(0, tables.getJSONArray("attach_item").length())
        assertTrue(cache.root.listFiles().orEmpty().isEmpty())
    }

    @Test fun recallAfterFreshSerializationAbortsBeforeOpeningProvider() = runBlocking {
        val db = db("synthetic-saf-preflight-recheck.db")
        val id = seed(db)
        val exporter = ExportService(db)
        val provider = ByteArrayOutputStream()
        var providerCalls = 0
        val failure = runCatching {
            BackupExportStage.publishFresh(
                cache.root, { BackupPrivacyStamp.capture(db) },
                { output -> exporter.exportTo(output); MessageRepository(db).markRecalled(id) },
                { providerCalls++; provider },
                { providerCalls++; ByteArrayInputStream(provider.toByteArray()) },
            )
        }.exceptionOrNull()
        assertTrue(failure is BackupExportStage.PrivacyChanged)
        assertEquals(0, providerCalls)
        assertEquals(0, provider.size())
        assertTrue(cache.root.listFiles().orEmpty().isEmpty())
    }

    @Test fun recallThenPhysicalRemovalCannotHideChangeFromTheStagedExport() = runBlocking {
        val db = db("synthetic-saf-recall-aba.db")
        val id = seed(db)
        val repository = MessageRepository(db)
        val exporter = ExportService(db)
        val provider = ByteArrayOutputStream()
        var opens = 0
        val failure = runCatching {
            BackupExportStage.publishFresh(
                cache.root, { BackupPrivacyStamp.capture(db) }, { output ->
                    exporter.exportTo(output)
                    repository.markRecalled(id)
                    assertTrue(repository.deleteMessage(id))
                },
                { opens++; provider }, { ByteArrayInputStream(provider.toByteArray()) },
            )
        }.exceptionOrNull()
        assertTrue("provider saw $opens opens / ${provider.size()} bytes", failure is BackupExportStage.PrivacyChanged)
        assertEquals(0, opens)
        assertEquals(0, provider.size())
        assertTrue(cache.root.listFiles().orEmpty().isEmpty())
    }

    @Test fun recallInsideBlockingProviderOpenDeliversZeroBytesAndNeverReadsBack() = runBlocking {
        val db = db("synthetic-saf-provider-window.db")
        val id = seed(db)
        val exporter = ExportService(db)
        val bytes = ByteArrayOutputStream()
        var opens = 0
        var closes = 0
        var reads = 0
        val output = object : java.io.OutputStream() {
            override fun write(value: Int) = bytes.write(value)
            override fun write(block: ByteArray, offset: Int, length: Int) = bytes.write(block, offset, length)
            override fun close() { closes++ }
        }
        val failure = runCatching {
            BackupExportStage.publishFresh(
                cache.root, { BackupPrivacyStamp.capture(db) }, { exporter.exportTo(it) },
                {
                    opens++
                    // The real document provider can block here. Simulate a committed notification recall
                    // before it releases its write handle, on a different transaction.
                    runBlocking(kotlinx.coroutines.Dispatchers.IO) { MessageRepository(db).markRecalled(id) }
                    output
                },
                { reads++; ByteArrayInputStream(bytes.toByteArray()) },
            )
        }.exceptionOrNull()
        assertTrue("provider received ${bytes.size()} bytes", failure is BackupExportStage.PrivacyChanged)
        assertEquals(1, opens)
        assertEquals(1, closes)
        assertEquals(0, reads)
        assertEquals(0, bytes.size())
        assertTrue(cache.root.listFiles().orEmpty().isEmpty())
    }

    @Test fun revisionPersistsAndIsAtomicWithRollbackPruningRestoreAndClear() = runBlocking {
        val name = "synthetic-saf-revision.db"
        val db = db(name)
        val id = seed(db)
        val repo = MessageRepository(db)
        val before = BackupPrivacyStamp.capture(db)
        assertEquals(BackupPrivacyStamp(0L, 0L), before)
        val dbSql = db.openHelper.writableDatabase
        dbSql.beginTransaction()
        try {
            dbSql.execSQL("UPDATE wechat_message SET recalled=1 WHERE id=?", arrayOf(id))
            assertTrue(BackupPrivacyStamp.capture(db).revision > before.revision)
        } finally {
            dbSql.endTransaction() // No setTransactionSuccessful: both writes must be rolled back.
        }
        assertEquals(before, BackupPrivacyStamp.capture(db))
        assertEquals(0L, db.messageDao().findById(id)?.recalled)
        repo.markRecalled(id)
        val recalled = BackupPrivacyStamp.capture(db)
        assertTrue(recalled.revision > before.revision)
        assertEquals(before.clearEpoch, recalled.clearEpoch)
        assertTrue(repo.deleteMessage(id))
        val deleted = BackupPrivacyStamp.capture(db)
        assertTrue(deleted.revision > recalled.revision)
        // Real file backup and re-open: no process-local timestamps or caches.
        db.close()
        source.remove(db)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val reopened = InfoAgentDatabase.build(ctx, name).also(source::add)
        assertEquals(deleted, BackupPrivacyStamp.capture(reopened))
        val target = db("synthetic-saf-restore-revision.db")
        val original = db("synthetic-saf-original-revision.db")
        val originalId = seed(original)
        MessageRepository(original).markRecalled(originalId)
        ImportService(target).restore(ExportService(original).export())
        assertTrue(BackupPrivacyStamp.capture(target).revision > 0)
        com.infoagent.data.db.StoredContentClear.run(reopened)
        val cleared = BackupPrivacyStamp.capture(reopened)
        assertTrue(cleared.revision > deleted.revision)
        assertEquals(deleted.clearEpoch + 1, cleared.clearEpoch)
    }

    @Test fun clearEpochOrOversizedFreshDataDoesNotOpenProviderOrLeaveAStage() = runBlocking {
        val db = db("synthetic-saf-clear-and-size.db")
        val exporter = ExportService(db)
        BackupExportStage.preflight { exporter.exportTo(it) }
        val noOpen: () -> ByteArrayOutputStream = { fail("provider opened"); ByteArrayOutputStream() }
        val noRead: () -> ByteArrayInputStream = { fail("provider read"); ByteArrayInputStream(byteArrayOf()) }
        val clear = runCatching {
            BackupExportStage.publishFresh(cache.root, { BackupPrivacyStamp.capture(db) }, {
                exporter.exportTo(it)
                db.openHelper.writableDatabase.execSQL(
                    "INSERT OR REPLACE INTO stored_content_epoch(id,generation,capture_cutoff) VALUES (1,1,999)",
                )
            }, noOpen, noRead)
        }.exceptionOrNull()
        assertTrue(clear is BackupExportStage.PrivacyChanged)
        val over = runCatching {
            BackupExportStage.publishFresh(cache.root, { BackupPrivacyStamp.capture(db) }, {
                val block = ByteArray(131072)
                repeat(MAX_BACKUP_BYTES / block.size) { _ -> it.write(block) }
                it.write(1)
            }, noOpen, noRead)
        }.exceptionOrNull()
        assertTrue(over is ImportService.TooLarge)
        assertTrue(cache.root.listFiles().orEmpty().isEmpty())
    }
}
