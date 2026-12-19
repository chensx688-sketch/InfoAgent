package com.infoagent.capture

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/** Legacy persisted work of this class is inert; only the new tagged handoff/retry can rebind. */
class CaptureWatchdogWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val token = inputData.getString(CaptureRecovery.RETRY_TOKEN)
        if (CaptureRecovery.WAKE_WORK in tags || token != null) {
            CaptureRecovery.inspect(applicationContext, delayed = token)
        }
        return Result.success()
    }
}
