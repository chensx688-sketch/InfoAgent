package com.infoagent.ui.theme

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 主题三档：跟随系统 / 始终浅色 / 始终深色；持久化在 ui_state，进程内用 StateFlow 通知重组 */
object ThemeMode {
    const val SYSTEM = 0
    const val LIGHT = 1
    const val DARK = 2

    private const val PREFS = "ui_state"
    private const val KEY = "theme_mode"

    private val _mode = MutableStateFlow(SYSTEM)
    val mode: StateFlow<Int> = _mode

    fun init(context: Context) {
        _mode.value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY, SYSTEM)
    }

    fun set(context: Context, mode: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY, mode).apply()
        _mode.value = mode
    }
}