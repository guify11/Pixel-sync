package com.example.sync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.HealthConnectSyncStatus
import com.example.data.PhoneHeartRateDatabase
import com.example.health.HealthConnectRepository
import com.example.health.HealthConnectWriteOutcome
import com.example.shared.HeartRatePayloadCodec
import java.util.concurrent.TimeUnit

class HealthConnectWriteWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val dao = PhoneHeartRateDatabase.getInstance(applicationContext).dao()
        val hcRepo = HealthConnectRepository(applicationContext)
        val unwritten = dao.getUnwrittenBatches()
        if (unwritten.isEmpty()) return Result.success()

        var shouldRetry = false

        for (entity in unwritten) {
            val payload = HeartRatePayloadCodec.decodeBatch(entity.payloadJson)
            if (payload == null) {
                dao.updateBatchStatus(
                    entity.batchId,
                    HealthConnectSyncStatus.FAILED,
                    "Corrupt batch JSON"
                )
                continue
            }

            when (val outcome = hcRepo.writeHeartRateBatch(payload)) {
                is HealthConnectWriteOutcome.Success -> {
                    dao.updateBatchStatus(
                        entity.batchId,
                        HealthConnectSyncStatus.WRITTEN,
                        null
                    )
                }

                HealthConnectWriteOutcome.PermissionsMissing -> {
                    dao.updateBatchStatus(
                        entity.batchId,
                        HealthConnectSyncStatus.PERMISSION_REQUIRED,
                        "Grant Health Connect write permission"
                    )
                    shouldRetry = true
                }

                HealthConnectWriteOutcome.SdkUnavailable -> {
                    dao.updateBatchStatus(
                        entity.batchId,
                        HealthConnectSyncStatus.FAILED,
                        "Health Connect unavailable on device"
                    )
                }

                HealthConnectWriteOutcome.EmptyPayload -> {
                    dao.updateBatchStatus(
                        entity.batchId,
                        HealthConnectSyncStatus.FAILED,
                        "No valid BPM samples in batch"
                    )
                }

                is HealthConnectWriteOutcome.Failure -> {
                    dao.updateBatchStatus(
                        entity.batchId,
                        HealthConnectSyncStatus.FAILED,
                        outcome.reason
                    )
                    shouldRetry = true
                }
            }
        }

        Log.d(TAG, "Processed ${unwritten.size} pending batches (shouldRetry=$shouldRetry)")
        return if (shouldRetry) Result.retry() else Result.success()
    }

    companion object {
        private const val TAG = "HCWriteWorker"
        private const val UNIQUE_WORK_NAME = "pulsebridge_hc_write_retry"

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<HealthConnectWriteWorker>()
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
