package com.infoagent.ui.theme

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** New installs and upgrades use frost unless the owner explicitly selects the previous dock. */
internal object DockFrostPreference {
    private const val PREFS = "ui_state"
    private const val KEY = "dock_frost_enabled"

    private val state = MutableStateFlow(true)
    val enabled = state.asStateFlow()

    fun init(context: Context) {
        state.value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY, true)
    }

    fun set(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY, enabled).apply()
        state.value = enabled
    }
}
