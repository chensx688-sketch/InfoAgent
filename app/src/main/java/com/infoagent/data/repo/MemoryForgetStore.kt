package com.infoagent.data.repo

import androidx.room.withTransaction
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoryForgetMarkerEntity

internal class MemoryForgetStore(private val db: InfoAgentDatabase) {
    internal data class Source(val kind: String, val id: Long)
    internal data class Admission(
        val sources: Map<String, Set<Source>>,
        val blocked: Set<String>,
    )

    suspend fun forget(factId: Long): Boolean = db.withTransaction {
        val fact = db.memoryDao().factById(factId) ?: return@withTransaction false
        val known = provenance(split(fact.sourceRefs)).values.flatten().toSet()
        db.memoryForgetDao().rememberBlocks(
            known.map { MemoryForgetMarkerEntity(it.kind, it.id) } + MemoryForgetMarkerEntity("fact", factId),
        )
        check(db.memoryDao().permanentlyDeleteFact(factId) == 1)
        true
    }

    suspend fun admission(refs: List<String>): Admission = db.withTransaction {
        val canonical = provenance(refs)
        Admission(canonical, blockedSources(canonical))
    }

    /** Recheck the original aliases, even if the archive link disappears while a model runs. */
    suspend fun <T : Any> withAllowedRefs(
        admission: Admission, sentRefs: Set<String>, write: suspend () -> T,
    ): T? = db.withTransaction {
        val sent = admission.sources.filterKeys { it in sentRefs }
        if (sent.size != sentRefs.size || blockedSources(sent).isNotEmpty()) null else write()
    }

    suspend fun blockedRefs(refs: List<String>): Set<String> = admission(refs).blocked

    /** Conservative for foreign backup numeric collisions: reject instead of dropping any row. */
    suspend fun conflictingRestore(factId: Long, refs: String?): Boolean = db.withTransaction {
        db.memoryForgetDao().blocksFactId(factId) ||
            (db.memoryDao().factById(factId) == null && blockedSources(provenance(split(refs))).isNotEmpty())
    }

    private suspend fun blockedSources(canonical: Map<String, Set<Source>>): Set<String> {
        val blocked = canonical.values.flatten().toSet().groupBy { it.kind }
            .flatMap { (kind, values) ->
                values.map { it.id }.chunked(400).flatMap { chunk ->
                    db.memoryForgetDao().blockedIds(kind, chunk).map { Source(kind, it) }
                }
            }.toSet()
        return canonical.filterValues { ids -> ids.any { it in blocked } }.keys
    }

    /**
     * Include the raw archive ID even if its original memo link is missing. If it has a memo_id,
     * share that source identity with the live memo and any eventual archive of the same memo.
     */
    private fun provenance(refs: List<String>): Map<String, Set<Source>> {
        val parsed = refs.distinct().mapNotNull { ref ->
            val kind = ref.substringBefore(':')
            val id = ref.substringAfter(':', "").toLongOrNull()
            if (kind !in setOf("memo", "archive") || id == null || id <= 0L) null
            else ref to Source(kind, id)
        }
        val archiveToMemo = mutableMapOf<Long, Long>()
        val sql = db.openHelper.writableDatabase
        parsed.map { it.second }.filter { it.kind == "archive" }.map { it.id }.distinct().chunked(400)
            .forEach { ids ->
                val placeholders = ids.joinToString(",") { "?" }
                sql.query(
                    "SELECT id,memo_id FROM memo_archive WHERE id IN ($placeholders) AND memo_id IS NOT NULL",
                    ids.toTypedArray(),
                ).use { c ->
                    while (c.moveToNext()) if (c.getLong(1) > 0) archiveToMemo[c.getLong(0)] = c.getLong(1)
                }
            }
        return parsed.associate { (ref, src) ->
            val linked = if (src.kind == "archive") archiveToMemo[src.id] else null
            ref to if (linked != null) setOf(src, Source("memo", linked)) else setOf(src)
        }
    }

    private fun split(refs: String?): List<String> = refs.orEmpty().split(',').map(String::trim)
}
