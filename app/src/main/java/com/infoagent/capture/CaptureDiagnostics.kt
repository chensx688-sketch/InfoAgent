package com.infoagent.capture

import android.content.Context

internal data class CaptureDiagnostics(
    val permission: Boolean,
    val connected: Boolean,
    val lastIngestAt: Long?,
    val lastFailureAt: Long?,
) {
    val headline: String get() = when {
        !permission -> "通知使用权未开启"
        !connected -> "已授权，系统监听当前未连接"
        else -> "系统通知监听已连接"
    }

    companion object {
        internal const val LAST_FAILURE_AT = "last_failure_at"
        private val lock = Any()

        fun read(context: Context): CaptureDiagnostics {
            val values = NotifyCaptureService.state(context).all
            return CaptureDiagnostics(
                NotificationAccess.isGranted(context),
                NotifyCaptureService.isConnected,
                (values[NotifyCaptureService.KEY_LAST_INGEST_AT] as? Long)?.takeIf { it > 0L },
                (values[LAST_FAILURE_AT] as? Long)?.takeIf { it > 0L },
            )
        }

        /** No peer, raw notification, source package, exception message or credentials. */
        fun recordFailure(context: Context, now: Long = System.currentTimeMillis()) = synchronized(lock) {
            NotifyCaptureService.state(context).edit().putLong(LAST_FAILURE_AT, now).apply()
        }
    }
}
