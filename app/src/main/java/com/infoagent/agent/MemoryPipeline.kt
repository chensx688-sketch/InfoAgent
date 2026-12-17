package com.infoagent.agent

import android.content.Context
import com.infoagent.agent.model.MemoryItem
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.AiConversationPrivacy
import com.infoagent.data.db.StoredContentEpoch
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.MemoryFactEntity
import com.infoagent.data.repo.MemoryForgetStore
import com.infoagent.data.util.DayBoundary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException

/**
 * 记忆提炼流水线：只读取当天逐条授权的手写临时备忘，提炼并幂等合并事实。
 * - 同 subject 合并证据（evidence+1，更新 last_seen）；
 * - 置信度按固定公式重算；DISMISSED 冻结，需新证据 ≥2 且 >40 才复活。
 */
internal class MemoryPipeline(
    private val context: Context,
    private val db: InfoAgentDatabase,
    private val client: AgentClient,
    private val configProvider: suspend () -> ApiConfig?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val dateProvider: () -> String = { DayBoundary.today() },
    private val extractionAllowed: () -> Boolean = { false },
    private val memoApproved: suspend (MemoItemEntity) -> Boolean = { false },
    private val scheduledClientFactory: ((suspend () -> Unit) -> AgentClient)? = null,
    private val commitWithConsent: suspend (suspend () -> Outcome) -> Outcome = { commit -> commit() },
    private val wireConsent: MemoryExtractionConsent? = null,
) {

    private val normalizer = MemoryNormalizer(context)
    private val forgotten = MemoryForgetStore(db)
    private val budget = BudgetGuard(db.agentDao())

    sealed interface Outcome {
        data class Created(val newFacts: Int, val updated: Int) : Outcome
        data object Nothing : Outcome
        data class Skipped(val reason: String) : Outcome
        data class Failed(val reason: String) : Outcome
    }

    suspend fun run(): Outcome = try {
        StoredContentEpoch.scoped(db) { runInGeneration() }
    } catch (_: StoredContentEpoch.Changed) {
        Outcome.Skipped("本机内容已清理")
    }

    private suspend fun runInGeneration(): Outcome = withContext(Dispatchers.Default) {
        if (!extractionAllowed()) return@withContext Outcome.Skipped("未开启夜间记忆提炼")
        val config = configProvider() ?: return@withContext Outcome.Skipped("未配置 API")
        val today = dateProvider()
        val contentGeneration = StoredContentEpoch.current(db)
        val consentGeneration = wireConsent?.current()
        if (wireConsent != null && consentGeneration == null) return@withContext Outcome.Skipped("未开启夜间记忆提炼")
        val privacy = AiConversationPrivacy(db)
        val policy = privacy.snapshot()
        val memos = db.memoDao().list(today, "TEMP").filter {
            memoryCandidate(it, today) && memoApproved(it) && db.memoDao().sourcesOfMemo(it.id).isEmpty() &&
                privacy.allowsMemo(policy, it)
        }
        // Never include archives, feedback or unapproved context.
        if (memos.isEmpty()) return@withContext Outcome.Nothing
        val admission = forgotten.admission(memos.map { "memo:${it.id}" })
        val selected = memos.filterNot { "memo:${it.id}" in admission.blocked }.take(120)
        if (selected.isEmpty()) return@withContext Outcome.Nothing
        if (!budget.canSpend(BudgetGuard.USE_MEMORY)) return@withContext Outcome.Skipped("今日本地记忆额度已用完")
        val sentRefs = selected.mapTo(linkedSetOf()) { "memo:${it.id}" }
        suspend fun approvalsStillCurrent(): Boolean = extractionAllowed() && dateProvider() == today &&
            privacy.snapshot().revision == policy.revision && selected.all { snapshot ->
            val current = db.memoDao().byId(snapshot.id)
            current != null && current.createdAt == snapshot.createdAt && current.text == snapshot.text &&
                memoryCandidate(current, today) && memoApproved(current) &&
                db.memoDao().sourcesOfMemo(current.id).isEmpty()
        } && dateProvider() == today && extractionAllowed()
        val memoLines = selected.map { "memo:${it.id} ${it.text}${if (it.done == 1L) " [已完成]" else ""}" }
        val prompt = listOf(
            ChatMessage("system", Prompts.MEMORY_SYSTEM),
            ChatMessage("user", Prompts.memoryUserPrompt(memoLines, emptyList())),
        )

        // The same canonical source admission applies before enqueue and at the actual wire.
        // The captured generation is necessary on OkHttp threads, which have no coroutine ticket.
        suspend fun admittedToSend(): Boolean = forgotten.withAllowedRefs(admission, sentRefs) {
            StoredContentEpoch.ensure(db, contentGeneration)
            approvalsStillCurrent()
        } == true
        suspend fun canSend(): Boolean {
            StoredContentEpoch.ensure(db)
            return admittedToSend()
        }
        if (!canSend()) return@withContext Outcome.Skipped("记忆素材授权已变化")
        // Recheck even for explicit endpoint compatibility fallbacks, before the request enqueues.
        val guardedClient = scheduledClientFactory?.invoke {
            if (!canSend()) throw ConsentChanged()
        } ?: client
        val guard = ModelWireGuard(
            check = { if (!canSend()) throw ConsentChanged() },
            checkAtWire = {
                // OkHttp executes on its own thread. Fail closed if the date crossed midnight
                // or authorization/forgotten source changed before connection or body write.
                if (dateProvider() != today || !extractionAllowed()) throw MemoryWireRevoked()
                val stillAllowed = runBlocking(Dispatchers.IO) {
                    try {
                        admittedToSend()
                    } catch (_: Exception) {
                        false
                    }
                }
                if (!stillAllowed) throw MemoryWireRevoked()
            },
        ) { permit, go ->
            if (wireConsent == null || consentGeneration == null) {
                privacy.enqueue(policy.revision, permit, go)
            } else {
                wireConsent.enroll(consentGeneration, selected, permit) { privacy.enqueue(policy.revision, permit, go) }
            }
        }
        val result = try {
            withContext(guard) { guardedClient.complete(config, prompt) }
        } catch (_: AiConversationPrivacy.Revoked) {
            return@withContext Outcome.Skipped("会话 AI 隐私设置已变化")
        } catch (_: ConsentChanged) {
            return@withContext Outcome.Skipped("记忆素材授权已变化")
        } catch (_: MemoryWireRevoked) {
            return@withContext Outcome.Skipped("记忆素材授权已变化")
        } catch (e: IOException) {
            return@withContext Outcome.Failed("网络异常：${e.message?.take(80)}")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext Outcome.Failed("调用失败：${e.message?.take(80)}")
        }

        budget.record(BudgetGuard.USE_MEMORY, result.tokensIn, result.tokensOut)

        if (!approvalsStillCurrent()) return@withContext Outcome.Skipped("记忆素材授权已变化")
        when (val parsed = SafeParser.parseMemory(result.content)) {
            is SafeParser.Result.Failed -> Outcome.Failed(parsed.reason)
            is SafeParser.Result.Ok -> {
                // A misleading citation cannot preserve a reply generated from forgotten text.
                // Serialize user consent updates with this single atomic batch write.
                commitWithConsent {
                    forgotten.withAllowedRefs(admission, sentRefs) {
                        // Same Room transaction as merging all facts.
                        StoredContentEpoch.ensure(db)
                        if (!approvalsStillCurrent()) return@withAllowedRefs Outcome.Skipped("记忆素材授权已变化")
                        var created = 0
                        var updated = 0
                        for (fact in parsed.value) {
                            val refs = fact.refs.distinct().filter { it in sentRefs }
                            if (refs.isEmpty()) continue
                            when (merge(fact.copy(refs = refs))) {
                                MergeResult.CREATED -> created++
                                MergeResult.UPDATED -> updated++
                                MergeResult.SKIPPED -> Unit
                            }
                        }
                        if (created == 0 && updated == 0) Outcome.Nothing else Outcome.Created(created, updated)
                    } ?: Outcome.Nothing
                }
            }
        }
    }

    private class ConsentChanged : IOException()

    private enum class MergeResult { CREATED, UPDATED, SKIPPED }

    private suspend fun merge(item: MemoryItem): MergeResult {
        val subject = normalizer.normalize(item.subject ?: item.factText)
        val now = clock()
        val key = subject.ifBlank { item.factText.take(20) }
        // User-authored preference subjects are reserved; model output cannot claim these keys.
        if (key.startsWith("user:", ignoreCase = true)) return MergeResult.SKIPPED
        val refs = item.refs.joinToString(",")
        val dao = db.memoryDao()

        // ① 同 subject 还有效的那条：要么是同一件事再被提到（累加证据），要么事情变了（旧行失效 + 新增）
        val active = if (subject.isNotBlank()) dao.activeBySubject(subject) else null
        if (active != null) {
            if (active.sourceRefs == "user") return MergeResult.SKIPPED
            if (sameFact(active.category, active.factText.orEmpty(), item.factText)) {
                return accumulate(active, refs, now)
            }
            dao.supersede(active.id, now)
            insertNew(item, subject, key, refs, now)
            return MergeResult.CREATED
        }

        // ② 没有有效行，但可能有一条被用户忽略过的：仍按「需要新证据才复活」处理
        val latest = if (subject.isNotBlank()) dao.latestBySubject(subject) else null
        if (latest != null && latest.status == "DISMISSED") {
            val days = ((now - (latest.lastSeen ?: now)).toDouble() / 86_400_000.0).coerceAtLeast(0.0)
            val newEvidence = countNewEvidence(latest.sourceRefs, refs)
            return if (MemoryMath.canRevive(newEvidence, latest.evidenceCount.toInt(), feedbackSum(latest), days)) {
                dao.updateEvidence(
                    latest.id,
                    MemoryMath.confidence(
                        latest.evidenceCount.toInt() + newEvidence,
                        latest.feedbackSum.toInt(),
                        days,
                    ).toLong(),
                    latest.evidenceCount + newEvidence,
                    latest.feedbackSum,
                    now,
                )
                MergeResult.UPDATED
            } else {
                MergeResult.SKIPPED
            }
        }
        if (latest != null && sameFact(latest.category, latest.factText.orEmpty(), item.factText) &&
            countNewEvidence(latest.sourceRefs, refs) <= 0
        ) {
            return MergeResult.SKIPPED
        }

        insertNew(item, subject, key, refs, now)
        return MergeResult.CREATED
    }

    /** 同一件事又出现一次：只累加证据，不新增行（这不是"新事实"） */
    private suspend fun accumulate(existing: MemoryFactEntity, refs: String, now: Long): MergeResult {
        val newEvidence = countNewEvidence(existing.sourceRefs, refs)
        if (newEvidence <= 0) return MergeResult.SKIPPED
        val days = ((now - (existing.lastSeen ?: now)).toDouble() / 86_400_000.0).coerceAtLeast(0.0)
        val evidence = existing.evidenceCount + newEvidence
        val mergedRefs = listOf(existing.sourceRefs.orEmpty(), refs)
            .filter { it.isNotBlank() }.joinToString(",")
        db.memoryDao().updateEvidence(
            existing.id,
            MemoryMath.confidence(evidence.toInt(), existing.feedbackSum.toInt(), days).toLong(),
            evidence,
            existing.feedbackSum,
            now,
        )
        db.memoryDao().addRefs(existing.id, mergedRefs, now)
        return MergeResult.UPDATED
    }

    private suspend fun insertNew(item: MemoryItem, subject: String, key: String, refs: String, now: Long) {
        db.memoryDao().insertFact(
            MemoryFactEntity(
                category = item.category,
                subject = key,
                factText = item.factText,
                confidence = MemoryMath.confidence(1, 0, 0.0).toLong(),
                evidenceCount = 1,
                lastSeen = now,
                sourceRefs = refs,
                periodHint = item.period?.let {
                    JSONObject().put("freq", it.freq).put("weekday", it.weekday).put("time", it.time).toString()
                },
                status = "ACTIVE",
                createdAt = now,
                updatedAt = now,
                validFrom = now,
                validTo = null,
            ),
        )
    }

    /**
     * 是不是「同一件事」。
     *
     * 分类型的理由：偏好/习惯变了就是变了（"不吃香菜" → "现在能吃了"），必须换新值；
     * 关系/规律常常只是同一件事被说得更细（"他喜欢咖啡" → "他喜欢手冲咖啡"），
     * 一律当新事实会让记忆表里塞满近义条目。
     */
    private fun sameFact(category: String, old: String, incoming: String): Boolean {
        val a = old.trim()
        val b = incoming.trim()
        if (a.isEmpty() || b.isEmpty()) return true
        if (a == b) return true
        return when (category) {
            "PREFERENCE", "HABIT" -> false
            else -> overlap(a, b) >= 0.6
        }
    }

    /** 二元组重合度：用作「说得更细」的近似判断，比编辑距离更能容忍中文改写 */
    private fun overlap(a: String, b: String): Double {
        fun grams(s: String) = if (s.length < 2) setOf(s) else s.windowed(2).toSet()
        val ga = grams(a)
        val gb = grams(b)
        if (ga.isEmpty() || gb.isEmpty()) return 0.0
        return ga.intersect(gb).size.toDouble() / minOf(ga.size, gb.size)
    }

    private fun countNewEvidence(oldRefs: String?, newRefs: String): Int {
        if (newRefs.isBlank()) return 0
        val old = oldRefs.orEmpty().split(',').filter { it.isNotBlank() }.toSet()
        val incoming = newRefs.split(',').filter { it.isNotBlank() }
        return incoming.count { it !in old }
    }

    /** A7：反馈累加值从库里读，合并时用真实值重算，用户 👍👎 不再被抹掉 */
    private fun feedbackSum(existing: MemoryFactEntity): Int = existing.feedbackSum.toInt()

    suspend fun applyFeedback(factId: Long, up: Boolean) {
        val fact = db.memoryDao().let { dao ->
            dao.topActiveFacts(50).firstOrNull { it.id == factId } ?: return
        }
        val nextFeedback = fact.feedbackSum + if (up) 2 else -5
        val days = fact.lastSeen?.let { ((clock() - it) / 86_400_000L).toDouble() } ?: 0.0
        val next = MemoryMath.confidence(fact.evidenceCount.toInt(), nextFeedback.toInt(), days)
            .coerceAtLeast(0)
            .toLong()
        db.memoryDao().updateConfidence(
            factId,
            next,
            nextFeedback,
            if (next <= 0) "DISMISSED" else "ACTIVE",
            clock(),
        )
    }
}
