package com.infoagent.testing

import android.content.Context
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.export.ExportService
import com.infoagent.data.export.ImportService
import com.infoagent.data.repo.MemoRepository
import com.infoagent.data.repo.WeeklyMemoRepository
import com.infoagent.ui.agent.BriefSuggestionMemo
import java.time.LocalDate

internal const val RESTORED_NIGHTLY_MEMO = "合成备份备忘，不显示"
internal const val DERIVED_NIGHTLY_MEMO = "合成简报建议，不显示"
internal const val WEEKLY_NIGHTLY_MEMO = "合成每周自动生成项，不显示"

/** Feed exact production import and recommendation conversion, not flags added by the test. */
internal suspend fun nightlyNonHandwritten(context: Context, db: InfoAgentDatabase, today: String): List<MemoItemEntity> {
    val src = InfoAgentDatabase.build(context, "nightly-source-synthetic.db")
    val beforeRestore = try {
        MemoRepository(src).add("TEMP", RESTORED_NIGHTLY_MEMO, cycleDate = today)
        ExportService(src).export()
    } finally {
        src.close()
    }
    ImportService(db).restore(beforeRestore)
    val restored = db.memoDao().list(today, "TEMP").single { it.text == RESTORED_NIGHTLY_MEMO }
    val payload = """{"window":"MANUAL","wechat_points":[],"memo_status":{"done":0},"plan":{"timeline":[]},
        "recommendations":[{"text":"$DERIVED_NIGHTLY_MEMO","reason":"合成测试"}]}"""
    val now = System.currentTimeMillis()
    val sliceId = db.briefSliceDao().insert(BriefSliceEntity(bizDate = today, seq = 1, trigger = "MANUAL",
        fromTs = now - 3000, toTs = now, payloadJson = payload, state = "OK", createdAt = now, aiPolicyRevision = 0L))
    val conversion = BriefSuggestionMemo(db)
    val draft = requireNotNull(conversion.prepare(sliceId, payload, 0, now))
    val derivedId = requireNotNull(conversion.save(draft, draft.text))
    val date = LocalDate.parse(today)
    val weekly = WeeklyMemoRepository(db)
    weekly.add(WEEKLY_NIGHTLY_MEMO, date.dayOfWeek.value, today = date.minusWeeks(1))
    check(weekly.emitToday(date) { today } == 1)
    val recurring = db.memoDao().list(today, "TEMP").single { it.text == WEEKLY_NIGHTLY_MEMO }
    return listOf(restored, requireNotNull(db.memoDao().byId(derivedId)), recurring)
}
