package com.infoagent.capture

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Visible success requires a real system connection, not merely requesting one. */
object CaptureBootstrap {
    sealed class Outcome {
        data object AlreadyConnected : Outcome()
        data object NeedPermission : Outcome()
        data object Connected : Outcome()
        data class StillDown(val hint: String) : Outcome()
    }

    suspend fun ensureConnected(context: Context): Outcome = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (!NotificationAccess.isGranted(app)) return@withContext Outcome.NeedPermission
        if (NotifyCaptureService.isConnected) return@withContext Outcome.AlreadyConnected
        CaptureRecovery.requestManually(app)
        val connected = withTimeoutOrNull(2_500L) { CaptureRecovery.connection.first { it.owner != null } }
        if (!NotificationAccess.isGranted(app)) return@withContext Outcome.NeedPermission
        if (connected != null && NotifyCaptureService.isConnected) Outcome.Connected
        else Outcome.StillDown("系统还没有连上监听。可在系统「通知使用权」里检查本应用；自动重连不会代你修改权限。")
    }
}
