package com.infoagent.agent

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/** Only literal instants or a source-relative day with an exact clock time are accepted. */
internal object AutoMemoDueEvidence {
    private val iso = Regex("""(?<![\dT])\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2})?(?:Z|[+-]\d{2}:\d{2})(?![\d:])""")
    // Complete calendar date + exact clock only. Zoned text belongs to the ISO parser,
    // not a device-local guess. Reject date/time fragments and non-numeric/localized offsets.
    private val explicitLocal = Regex(
        """(?<![\d/-])(\d{4})(年|-)(\d{1,2})(月|-)(\d{1,2})(日\s*|\s+)([01]?\d|2[0-3])[:：]([0-5]\d)(?![\d:：]|\s*(?:[+-]\d|[zZ]\b|UTC\b|GMT\b|北京时间|东八区|美东|美西))""",
    )
    private val relative = Regex("""(今天|明天|后天)\s*(上午|下午|晚上|中午|凌晨)?\s*(?:([01]?\d|2[0-3])[:：]([0-5]\d)|([0-9]{1,2}|[一二两三四五六七八九十]{1,3})点(半|[0-5]?\d分)?)(?![\d分刻点:：半一二两三四五六七八九十])""")
    private val uncertain = Regex("""大概|左右|可能|暂定|改到|改为|改成|不是|不确定|或者|择一|待定|点多|推迟|提前|取消|预计""")

    private val dateOrTime = Regex("""\d{4}[-/年]\d|\d{1,2}(?:[/-]\d{1,2}|月\d)|\d{1,2}[:：]\d{2}|[\d一二两三四五六七八九十]+点(?:半|钟|[\d分]|\b)?|今天|今日|明天|后天|昨天|前天|周末|下周|上周|这周|本周|[周星期][一二三四五六日天]|月底|下月|本月|上月|今年|去年|明年|早上|傍晚|日期|截止|今晚|今早|上午|下午|中午|凌晨|晚上|一会儿|小时后|天后|有空|改天|稍后""")
    private val untrustedChronology = Regex("""聊天记录|转发|补发|转述|转录|截图|旧消息|历史消息|消息回放""")

    /** New AI titles keep timing in due, but legacy/manual titles can start with the same time. */
    fun withoutLeadingExactTime(text: String): String {
        val trimmed = text.trim()
        val match = (iso.find(trimmed) ?: explicitLocal.find(trimmed) ?: relative.find(trimmed))?.takeIf { it.range.first == 0 }
        return match?.let { trimmed.substring(it.range.last + 1) }.takeUnless { it.isNullOrBlank() } ?: trimmed
    }

    fun mentionsTime(text: String): Boolean = dateOrTime.containsMatchIn(text)

    fun isReplay(text: String): Boolean = untrustedChronology.containsMatchIn(text)

    fun isUncertain(text: String): Boolean = uncertain.containsMatchIn(text)

    fun instants(text: String, sentAt: Long, zone: ZoneId, allowRelative: Boolean = true): Set<Long> {
        if (uncertain.containsMatchIn(text)) return emptySet()
        val day = Instant.ofEpochMilli(sentAt).atZone(zone).toLocalDate()
        val result = iso.findAll(text).mapNotNull {
            runCatching { OffsetDateTime.parse(it.value).toInstant().toEpochMilli() }.getOrNull()
        }.toMutableSet()
        for (match in explicitLocal.findAll(text)) {
            val (year, sepOne, month, sepTwo, date, endOfDate, hour, minute) = match.destructured
            if (sepOne == "年" && (sepTwo != "月" || !endOfDate.startsWith("日"))) continue
            if (sepOne == "-" && (sepTwo != "-" || endOfDate.startsWith("日"))) continue
            val local = runCatching {
                LocalDate.of(year.toInt(), month.toInt(), date.toInt()).atTime(hour.toInt(), minute.toInt())
            }.getOrNull() ?: continue
            val validOffset = zone.rules.getValidOffsets(local).singleOrNull() ?: continue
            result.add(local.toInstant(validOffset).toEpochMilli())
        }
        if (!allowRelative) return result
        for (match in relative.findAll(text)) {
            val (date, period, hh, mm, hourText, minuteText) = match.destructured
            val hour = if (hh.isNotEmpty()) hh.toInt() else
                hourText.toIntOrNull() ?: chineseHour(hourText) ?: continue
            val adjusted = when (period) {
                "上午", "凌晨" -> if (hour in 0..11) hour else continue
                "下午", "晚上" -> if (hour in 1..11) hour + 12 else continue
                "中午" -> if (hour == 12) 12 else continue
                else -> if (hh.isNotEmpty()) hour else continue
            }
            val minute = when {
                mm.isNotEmpty() -> mm.toInt()
                minuteText == "半" -> 30
                else -> minuteText.removeSuffix("分").toIntOrNull() ?: 0
            }
            val offset = when (date) { "明天" -> 1L; "后天" -> 2L; else -> 0L }
            val local = day.plusDays(offset).atTime(adjusted, minute)
            val validOffset = zone.rules.getValidOffsets(local).singleOrNull() ?: continue
            result.add(local.toInstant(validOffset).toEpochMilli())
        }
        return result
    }

    private fun chineseHour(text: String): Int? {
        fun digit(c: Char): Int? = "一二三四五六七八九".indexOf(if (c == '两') '二' else c)
            .takeIf { it >= 0 }?.plus(1)
        if (text == "十") return 10
        if (text.length == 1) return digit(text[0])
        if (text.length == 2 && text[0] == '十') return digit(text[1])?.plus(10)
        return null
    }
}
