package com.example.wear.health

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.wear.data.WatchPreferencesRepository
import com.example.wear.sync.SyncHeartRateWorker
import kotlinx.coroutines.flow.first

class RegisterPassiveMonitoringWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = WatchPreferencesRepository(applicationContext).preferencesFlow.first()
        if (!prefs.monitoringEnabled) {
            Log.d(TAG, "Monitoring disabled by user; skipping boot registration")
            return Result.success()
        }

        if (!WatchPermissions.hasAllRequiredPermissions(applicationContext)) {
            Log.w(TAG, "Required heart rate permissions missing; cannot restore monitoring")
            return Result.success()
        }

        val manager = PassiveMonitoringManager(applicationContext)
        return manager.registerPassiveHeartRate().fold(
            onSuccess = {
                SyncHeartRateWorker.schedulePeriodicSync(applicationContext)
                Result.success()
            },
            onFailure = { err ->
                Log.w(TAG, "Failed to restore passive monitoring on boot, retrying", err)
                Result.retry()
            }
        )
    }

    companion object {
        private const val TAG = "RegisterPassiveWorker"
        const val UNIQUE_WORK_NAME = "pulsebridge_restore_passive_monitoring"
    }
}
