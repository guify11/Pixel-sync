package com.example.wear.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.shared.HeartRateSyncContract
import java.util.concurrent.TimeUnit

class SyncHeartRateWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val manualFlush = inputData.getBoolean(KEY_MANUAL_FLUSH, false)
        val manager = WearDataLayerSyncManager(applicationContext)
        return when (manager.flushPendingSamples(manualFlush = manualFlush)) {
            is SyncDispatchResult.Dispatched,
            SyncDispatchResult.NoPendingSamples -> Result.success()
            SyncDispatchResult.NoReachableCompanion,
            is SyncDispatchResult.Error -> Result.retry()
            SyncDispatchResult.WearableApiUnavailable -> Result.failure()
        }
    }

    companion object {
        private const val KEY_MANUAL_FLUSH = "manual_flush"
        private const val UNIQUE_PERIODIC_WORK = "pulsebridge_wear_periodic_sync"
        private const val UNIQUE_IMMEDIATE_WORK = "pulsebridge_wear_batch_sync"

        fun schedulePeriodicSync(context: Context) {
            // 15-minute minimum interval with battery-not-low constraint preserves watch battery
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<SyncHeartRateWorker>(
                HeartRateSyncContract.MAX_BATCH_AGE_MINUTES,
                TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun cancelPeriodicSync(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(UNIQUE_PERIODIC_WORK)
        }

        fun enqueueImmediateBatchSync(context: Context, manualFlush: Boolean) {
            val constraints = if (manualFlush) {
                Constraints.NONE
            } else {
                Constraints.Builder().setRequiresBatteryNotLow(true).build()
            }

            val request = OneTimeWorkRequestBuilder<SyncHeartRateWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_MANUAL_FLUSH to manualFlush))
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_IMMEDIATE_WORK,
                if (manualFlush) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
