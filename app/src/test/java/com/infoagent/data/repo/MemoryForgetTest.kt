package com.infoagent.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.agent.AgentClient
import com.infoagent.agent.ApiConfig
import com.infoagent.agent.ChatMessage
import com.infoagent.agent.ChatResult
import com.infoagent.agent.MemoryPipeline
import com.infoagent.agent.MemoryExtractionConsent
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoAiOrigin
import com.infoagent.data.db.MemoArchiveEntity
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.MemoryFactEntity
import com.infoagent.data.export.ExportService
import com.infoagent.data.export.ImportService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MemoryForgetTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val day = "2026-11-04"
    private fun db(name: String) = InfoAgentDatabase.build(context, "$name.db")
    private fun memo(text: String) = MemoItemEntity(
        kind = "TEMP", text = text, sortOrder = 0, cycleDate = day, origin = "MANUAL", createdAt = 1, updatedAt = 1,
    )
    private fun fact(text: String, refs: String) = MemoryFactEntity(
        category = "PREFERENCE", subject = text, factText = text, confidence = 100,
        evidenceCount = 1, sourceRefs = refs, createdAt = 1, updatedAt = 1, validFrom = 1, status = "ACTIVE",
    )
    private fun pipeline(db: InfoAgentDatabase, client: AgentClient, consent: MemoryExtractionConsent): MemoryPipeline {
        val generation = requireNotNull(consent.current())
        return MemoryPipeline(context, db, client, { ApiConfig("https://unused.invalid", apiKey = "fake", model = "fake") },
            { 1_791_000_000_000L }, { day }, extractionAllowed = { consent.current() == generation },
            memoApproved = { consent.permits(generation, it) },
            commitWithConsent = { write -> consent.withStableApproval(write) })
    }

    @Test fun physicalDeleteAndAllOriginalSourceAliasesSurviveReopenWithoutRemovingOtherFacts() = runBlocking<Unit> {
        val name = "memory-forget-reopen"
        val first = db(name)
        val deletedId: Long
        val savedId: Long
        val liveId: Long
        try {
            liveId = first.memoDao().insert(memo("Synthetic evidence that stays in Memos"))
            first.memoDao().insertArchive(MemoArchiveEntity(id = 71, memoId = liveId, archivedDate = day,
                text = "Synthetic archive copy", origin = "MANUAL"))
            first.memoDao().insertArchive(MemoArchiveEntity(id = 72, memoId = null, archivedDate = day,
                text = "Synthetic missing link", origin = "MANUAL"))
            deletedId = first.memoryDao().insertFact(fact("Fact that must not persist", "memo:$liveId,archive:72"))
            savedId = first.memoryDao().insertFact(fact("Other already-existing fact", "memo:$liveId"))
            assertTrue(MemoryForgetStore(first).forget(deletedId))
            assertFalse(MemoryForgetStore(first).forget(deletedId))
        } finally { first.close() }
        val reopened = db(name)
        try {
            assertNull(reopened.memoryDao().factById(deletedId))
            assertEquals(listOf(savedId), reopened.memoryDao().allFacts().map { it.id })
            assertEquals(listOf(savedId), reopened.memoryDao().topActiveFacts(10).map { it.id })
            assertNotNull(reopened.memoDao().byId(liveId))
            assertEquals(setOf("memo:$liveId", "archive:71", "archive:72"),
                MemoryForgetStore(reopened).blockedRefs(listOf("memo:$liveId", "archive:71", "archive:72", "memo:999")))
            val consent = MemoryExtractionConsent(context, reopened) { day }
            consent.setEnabled(true)
            consent.setApproved(requireNotNull(consent.current()), requireNotNull(reopened.memoDao().byId(liveId)), true)
            val attempted = pipeline(reopened, object : AgentClient {
                override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult =
                    error("Forgotten-only sources must not be sent")
                override fun cancel() = Unit
            }, consent).run()
            assertEquals(MemoryPipeline.Outcome.Nothing, attempted)
            consent.setEnabled(false)
            reopened.openHelper.writableDatabase.query("SELECT * FROM memory_forget_marker").use {
                assertEquals(setOf("kind", "local_id"), it.columnNames.toSet())
                assertEquals(3, it.count)
            }
            val export = ByteArrayOutputStream()
            ExportService(reopened).exportTo(export)
            val json = export.toString("UTF-8")
            assertFalse("memory_forget_marker" in json)
            assertFalse("Fact that must not persist" in json)
            assertTrue("Other already-existing fact" in json)
        } finally { reopened.close() }
    }

    @Test fun lateSyntheticResponseWithMisleadingCitationsIsDiscardedAndNextRunUsesIndependentSource() = runBlocking<Unit> {
        val d = db("memory-forget-in-flight")
        try {
            val oldMemo = d.memoDao().insert(memo("Synthetic old source"))
            val newMemo = d.memoDao().insert(memo("Independent source"))
            val forgetId = d.memoryDao().insertFact(fact("Old habit", "memo:$oldMemo"))
            val consent = MemoryExtractionConsent(context, d) { day }
            consent.setEnabled(true)
            val generation = requireNotNull(consent.current())
            for (id in listOf(oldMemo, newMemo)) {
                consent.setApproved(generation, requireNotNull(d.memoDao().byId(id)), true)
            }
            d.memoDao().insert(memo("Unapproved text never sent"))
            val entered = CompletableDeferred<List<ChatMessage>>()
            val release = CompletableDeferred<Unit>()
            val generated = async {
                val client = object : AgentClient {
                    override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
                        entered.complete(messages)
                        release.await()
                        return ChatResult(
                            """{"facts":[{"category":"HABIT","subject":"old paraphrase","fact_text":"Same source, rewritten","refs":["memo:$newMemo"]},{"category":"HABIT","subject":"fresh","fact_text":"Independent fact","refs":["memo:$newMemo"]}]}""",
                            10, 5,
                        )
                    }
                    override fun cancel() = Unit
                }
                pipeline(d, client, consent).run()
            }
            val sent = withTimeout(10_000) { entered.await() }.last().content
            assertTrue("memo:$oldMemo" in sent)
            assertTrue("memo:$newMemo" in sent)
            assertFalse("Unapproved text" in sent)
            assertTrue(MemoryForgetStore(d).forget(forgetId))
            release.complete(Unit)
            assertEquals(MemoryPipeline.Outcome.Nothing, generated.await())
            assertTrue(d.memoryDao().allFacts().isEmpty())
            val next = object : AgentClient {
                override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
                    assertFalse("Synthetic old source" in messages.last().content)
                    assertFalse("Unapproved text" in messages.last().content)
                    assertTrue("memo:$newMemo" in messages.last().content)
                    return ChatResult("""{"facts":[{"category":"HABIT","subject":"fresh","fact_text":"Independent fact","refs":["memo:$newMemo"]}]}""", 10, 5)
                }
                override fun cancel() = Unit
            }
            assertEquals(MemoryPipeline.Outcome.Created(1, 0), pipeline(d, next, consent).run())
            assertEquals(listOf("Independent fact"), d.memoryDao().allFacts().map { it.factText })
            consent.setEnabled(false)
        } finally { d.close() }
    }

    @Test fun realBackupRestoreCannotReviveAnApprovalAfterTheMemoIsDeleted() = runBlocking<Unit> {
        val d = db("memory-approval-restore")
        try {
            val id = d.memoDao().insert(memo("Synthetic only - exact restored row"))
            val identical = requireNotNull(d.memoDao().byId(id))
            val consent = MemoryExtractionConsent(context, d) { day }
            assertTrue(consent.setEnabled(true))
            val generation = requireNotNull(consent.current())
            consent.setApproved(generation, identical, true)
            assertTrue(consent.permits(generation, identical))
            val backup = ByteArrayOutputStream()
            ExportService(d).exportTo(backup)
            val json = backup.toString("UTF-8")
            assertFalse("memory_memo_approval" in json)
            assertFalse(generation in json)

            d.openHelper.writableDatabase.execSQL("DELETE FROM memo_item WHERE id=?", arrayOf(id))
            ImportService(d).restore(json)
            val restored = requireNotNull(d.memoDao().byId(id))
            // Restore must preserve all ordinary fields without granting app-local AI provenance.
            assertEquals(MemoAiOrigin.USER, identical.aiOriginProof)
            assertEquals(identical.copy(aiOriginProof = MemoAiOrigin.UNKNOWN), restored)
            assertEquals(MemoAiOrigin.UNKNOWN, restored.aiOriginProof)
            assertFalse(consent.permits(generation, restored))
            val output = pipeline(d, object : AgentClient {
                override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult =
                    error("Renewed approval was never given")
                override fun cancel() = Unit
            }, consent).run()
            assertEquals(MemoryPipeline.Outcome.Nothing, output)
            assertTrue(d.memoryDao().allFacts().isEmpty())
            consent.setEnabled(false)
        } finally { d.close() }
    }

    @Test fun exactIdFailsBeforeWritesAndSourceConflictRollsBackAnOtherwiseValidRestore() = runBlocking<Unit> {
        val d = db("memory-forget-restore")
        try {
            val originalMemo = d.memoDao().insert(memo("Old source stays"))
            val deleted = d.memoryDao().insertFact(fact("Deleted memory", "memo:$originalMemo"))
            assertTrue(MemoryForgetStore(d).forget(deleted))
            fun backup(factId: Long, refs: String): String = JSONObject().put("schema_version", ExportService.CURRENT_SCHEMA)
                .put("tables", JSONObject()
                    .put("memo_item", JSONArray().put(JSONObject().put("id", 900).put("text", "New backup memo")
                        .put("kind", "TEMP").put("cycle_date", day).put("origin", "MANUAL")))
                    .put("memory_fact", JSONArray().put(JSONObject().put("id", factId).put("fact_text", "Backup")
                        .put("category", "HABIT").put("status", "ACTIVE").put("source_refs", refs))))
                .toString()
            for ((id, refs) in listOf(deleted to "user", 901L to "memo:$originalMemo")) {
                val rejected = runCatching { ImportService(d).restore(backup(id, refs)) }.exceptionOrNull()
                assertTrue("Expected memory restore guard, got $rejected", rejected is ImportService.ForgottenMemoryConflict)
                assertNull(d.memoDao().byId(900))
                assertTrue(d.memoryDao().allFacts().isEmpty())
                assertEquals("Old source stays", d.memoDao().byId(originalMemo)?.text)
            }
            val explicit = d.memoryDao().insertFact(fact("Explicitly added again", "user"))
            assertEquals("Explicitly added again", d.memoryDao().topActiveFacts(10).single { it.id == explicit }.factText)
        } finally { d.close() }
    }
}
