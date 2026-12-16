package com.infoagent.agent

import android.content.Context

internal object AutoMemoPause {
    const val Reason = "自动整理已暂停"
    private const val Key = "paused"
    @Volatile private var writeFailed = false
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("auto_memo_policy", Context.MODE_PRIVATE)

    fun isPaused(context: Context): Boolean = writeFailed || prefs(context).getBoolean(Key, false)

    @Synchronized
    fun setPaused(context: Context, paused: Boolean): Boolean {
        // Close the gate during the write, including a failed attempt to resume.
        writeFailed = true
        val saved = prefs(context).edit().putBoolean(Key, paused).commit()
        writeFailed = !saved
        return saved
    }
}
