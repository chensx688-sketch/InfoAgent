package com.infoagent.remind

import android.content.Context

/**
 * B4：三段简报时点可调（默认 10:00 / 13:30 / 22:00）。
 * 用 SharedPreferences 同步读取，调度器与 Worker 都能直接拿到，无需协程。
 */
object BriefingPrefs {

    private const val FILE = "brief_times"
    private const val KEY_PREFIX = "time_"
    private const val KEY_ENABLED = "scheduled_enabled"
    private const val KEY_REVISION = "revision"
    private const val LEGACY_REVISION = "00000000-0000-0000-0000-000000000000"
    private val lock = Any()

    internal data class Snapshot(val revision: String, val slots: List<BriefingScheduler.Slot>, val enabled: Boolean)

    data class Time(val hour: Int, val minute: Int) {
        fun text(): String = "%02d:%02d".format(hour, minute)
    }

    val defaults = mapOf(
        "MORNING" to Time(10, 0),
        "AFTERNOON" to Time(13, 30),
        "EVENING" to Time(22, 0),
    )

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun time(values: Map<String, *>, window: String): Time =
        (values[KEY_PREFIX + window] as? String)?.let(::parse) ?: defaults[window] ?: Time(10, 0)

    fun time(context: Context, window: String): Time =
        synchronized(lock) { time(prefs(context).all, window) }

    internal fun snapshot(context: Context): Snapshot = synchronized(lock) {
        val values = prefs(context).all
        Snapshot(
            values[KEY_REVISION] as? String ?: LEGACY_REVISION,
            java.util.Collections.unmodifiableList(defaults.keys.map { window ->
                val t = time(values, window)
                val label = when (window) {
                    "MORNING" -> "上午"
                    "AFTERNOON" -> "下午"
                    else -> "晚间"
                }
                BriefingScheduler.Slot(window, t.hour, t.minute, label)
            }),
            values[KEY_ENABLED] as? Boolean ?: true,
        )
    }

    fun scheduledEnabled(context: Context): Boolean = snapshot(context).enabled

    /** A durable generation change fences old queued, claimed and retrying work. */
    internal fun saveScheduledEnabled(context: Context, enabled: Boolean): Boolean = synchronized(lock) {
        val prefs = prefs(context)
        val before = prefs.all
        if ((before[KEY_ENABLED] as? Boolean ?: true) == enabled) return@synchronized true
        val saved = prefs.edit().putBoolean(KEY_ENABLED, enabled)
            .putString(KEY_REVISION, java.util.UUID.randomUUID().toString()).commit()
        if (saved) return@synchronized true
        val rollback = prefs.edit()
        (before[KEY_ENABLED] as? Boolean)?.let { rollback.putBoolean(KEY_ENABLED, it) } ?: rollback.remove(KEY_ENABLED)
        (before[KEY_REVISION] as? String)?.let { rollback.putString(KEY_REVISION, it) } ?: rollback.remove(KEY_REVISION)
        rollback.commit()
        false
    }

    /** null means saved (or unchanged). Do not advance the revision when the times are equal. */
    internal fun saveTimes(context: Context, morning: String, afternoon: String, evening: String): String? {
        val formatError = "时间格式应为 HH:mm"
        val proposed = Times(parse(morning) ?: return formatError, parse(afternoon) ?: return formatError,
            parse(evening) ?: return formatError)
        validate(proposed)?.let { return it }
        return synchronized(lock) {
            val prefs = prefs(context)
            val before = prefs.all
            if (times(before) == proposed) return@synchronized null
            val keys = defaults.keys.map { KEY_PREFIX + it } + KEY_REVISION
            val editor = prefs.edit()
                .putString(KEY_PREFIX + "MORNING", proposed.morning.text())
                .putString(KEY_PREFIX + "AFTERNOON", proposed.afternoon.text())
                .putString(KEY_PREFIX + "EVENING", proposed.evening.text())
                .putString(KEY_REVISION, java.util.UUID.randomUUID().toString())
            if (editor.commit()) return@synchronized null

            // commit() can fail after updating the in-process map. Restore the last snapshot
            // before releasing our lock; disk durability after an I/O failure is not guaranteed.
            val rollback = prefs.edit()
            for (key in keys) {
                val old = before[key] as? String
                if (old == null) rollback.remove(key) else rollback.putString(key, old)
            }
            rollback.commit()
            "保存失败，请重试"
        }
    }

    fun parse(text: String): Time? {
        val parts = text.trim().replace('：', ':').split(':')
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return Time(h, m)
    }

    /** 供调度器使用：把偏好展开成 Slot（window/label 与默认一致） */
    fun slots(context: Context): List<BriefingScheduler.Slot> = snapshot(context).slots

    /** A2：上午窗口长度（分钟）= 24h - 晚间点 + 上午点 */
    fun morningWindowMinutes(context: Context): Int = morningWindowMinutes(times(context))

    private fun morningWindowMinutes(times: Times): Int =
        24 * 60 - toMinutes(times.evening) + toMinutes(times.morning)

    data class Times(val morning: Time, val afternoon: Time, val evening: Time)

    fun times(context: Context): Times = synchronized(lock) { times(prefs(context).all) }

    private fun times(values: Map<String, *>): Times = Times(
        morning = time(values, "MORNING"),
        afternoon = time(values, "AFTERNOON"),
        evening = time(values, "EVENING"),
    )

    private fun toMinutes(t: Time) = t.hour * 60 + t.minute

    /** A2：时点先后 + 窗口长度校验；返回 null 表示合法 */
    fun validate(context: Context): String? = validate(times(context))

    private fun validate(t: Times): String? {
        val m = toMinutes(t.morning)
        val a = toMinutes(t.afternoon)
        val e = toMinutes(t.evening)
        if (!(m < a && a < e)) return "时间必须满足：上午 < 下午 < 晚间"
        val morningLen = 24 * 60 - e + m
        if (morningLen > 16 * 60) {
            return "上午简报窗口约 ${morningLen / 60} 小时，超过 16 小时上限，请调整时点"
        }
        return null
    }

    /** 给设置页显示：当前窗口覆盖范围与长度 */
    fun coverageText(context: Context): String {
        val t = times(context)
        val len = morningWindowMinutes(t)
        fun fmt(x: Time) = "%02d:%02d".format(x.hour, x.minute)
        return "上午简报覆盖：昨日 ${fmt(t.evening)} – 今日 ${fmt(t.morning)}（${len / 60} 小时 ${len % 60} 分）"
    }
}