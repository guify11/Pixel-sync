package com.example.wear.sync

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.util.Log
import com.example.shared.HeartRateBatchPayload
import com.example.shared.HeartRatePayloadCodec
import com.example.shared.HeartRateSamplePayload
import com.example.shared.HeartRateSyncContract
import com.example.shared.VitalMetricType
import com.example.shared.VitalReadingPayload
import com.example.shared.VitalsBatchPayload
import com.example.shared.VitalsPayloadCodec
import com.example.wear.data.WatchHeartRateDatabase
import com.example.wear.data.WatchPreferencesRepository
import com.example.wear.data.WearSyncLogEntity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import java.util.UUID

sealed class SyncDispatchResult {
    data class Dispatched(
        val batchCount: Int,
        val sampleCount: Int,
        val vitalsCount: Int = 0
    ) : SyncDispatchResult()

    data object NoPendingSamples : SyncDispatchResult()
    data object WearableApiUnavailable : SyncDispatchResult()
    data object NoReachableCompanion : SyncDispatchResult()
    data class Error(val message: String) : SyncDispatchResult()
}

/**
 * Transmits queued heart rate samples AND extended vitals from Pixel Watch 2
 * to the companion phone using GZIP-compressed Wearable Assets and drains
 * the entire pending queue in a single sync pass.
 */
class WearDataLayerSyncManager(private val context: Context) {

    private val db by lazy { WatchHeartRateDatabase.getInstance(context.applicationContext) }
    private val prefsRepo by lazy { WatchPreferencesRepository(context.applicationContext) }

    suspend fun flushPendingSamples(manualFlush: Boolean): SyncDispatchResult {
        val dao = db.dao()
        val initialHrPending = dao.getPendingCount()
        val pendingVitals = dao.getPendingVitals()
        if (initialHrPending == 0 && pendingVitals.isEmpty()) {
            return SyncDispatchResult.NoPendingSamples
        }

        val gmsAvailability = GoogleApiAvailability.getInstance()
            .isGooglePlayServicesAvailable(context)
        if (gmsAvailability != ConnectionResult.SUCCESS) {
            return SyncDispatchResult.WearableApiUnavailable
        }

        return try {
            val capabilityClient = Wearable.getCapabilityClient(context)
            val dataClient = Wearable.getDataClient(context)
            val nodeClient = Wearable.getNodeClient(context)

            val capabilityInfo = capabilityClient
                .getCapability(
                    HeartRateSyncContract.CAPABILITY_PHONE_RECEIVER,
                    CapabilityClient.FILTER_REACHABLE
                )
                .await()

            val reachableNodes = capabilityInfo.nodes
            if (reachableNodes.isEmpty() && !manualFlush) {
                Log.d(
                    TAG,
                    "Companion phone unreachable; deferring $initialHrPending HR + ${pendingVitals.size} vitals"
                )
                return SyncDispatchResult.NoReachableCompanion
            }

            val localNodeId = runCatching { nodeClient.localNode.await().id }.getOrDefault("watch")
            val powerMode = resolvePowerMode(manualFlush)

            var totalBatchesSent = 0
            var totalSamplesSent = 0
            var totalVitalsSent = 0

            // 1. Drain all pending Heart Rate samples in compressed 5,000-sample chunks
            while (true) {
                currentCoroutineContext().ensureActive()

                val chunk = dao.getPendingSamples(
                    limit = HeartRateSyncContract.MAX_SAMPLES_PER_TRANSFER_BATCH
                )
                if (chunk.isEmpty()) break

                val batchId = UUID.randomUUID().toString()
                val nowMs = System.currentTimeMillis()

                val payload = HeartRateBatchPayload(
                    batchId = batchId,
                    deviceModel = HeartRateSyncContract.DEVICE_MODEL_PIXEL_WATCH_2,
                    sourceNodeId = localNodeId,
                    createdEpochMs = nowMs,
                    powerMode = powerMode,
                    samples = chunk.map {
                        HeartRateSamplePayload(
                            timestampEpochMs = it.timestampEpochMs,
                            bpm = it.bpm,
                            accuracyStatus = it.accuracyStatus
                        )
                    }
                )

                val gzipBytes = HeartRatePayloadCodec.compressBatch(payload)
                val asset = Asset.createFromBytes(gzipBytes)

                val request = PutDataMapRequest
                    .create("${HeartRateSyncContract.PATH_HEART_RATE_BATCH}/$batchId")
                    .apply {
                        dataMap.putAsset(HeartRateSyncContract.KEY_BATCH_PAYLOAD_GZIP_ASSET, asset)
                        dataMap.putLong(HeartRateSyncContract.KEY_SENT_TIMESTAMP_MS, nowMs)
                    }
                    .asPutDataRequest()
                    .apply {
                        if (manualFlush && totalBatchesSent == 0) {
                            setUrgent()
                        }
                    }

                dataClient.putDataItem(request).await()

                chunk.map { it.id }.chunked(900).forEach { idSlice ->
                    dao.markSamplesBatched(idSlice, batchId)
                }

                dao.insertSyncLog(
                    WearSyncLogEntity(
                        batchId = batchId,
                        sampleCount = chunk.size,
                        sentEpochMs = nowMs,
                        acknowledged = false,
                        powerMode = powerMode
                    )
                )

                totalBatchesSent++
                totalSamplesSent += chunk.size
                prefsRepo.recordSyncTimestamp(nowMs)

                Log.i(
                    TAG,
                    "Dispatched compressed HR batch $batchId (${chunk.size} samples, ${gzipBytes.size}B gzip)"
                )
            }

            // 2. Flush queued extended vitals (VO2 max, Resp Rate, BP, SpO2, Skin Temp, HRV)
            val vitalsToSend = dao.getPendingVitals()
            if (vitalsToSend.isNotEmpty()) {
                val vitalsBatchId = UUID.randomUUID().toString()
                val nowMs = System.currentTimeMillis()
                val mappedReadings = vitalsToSend.mapNotNull { entity ->
                    val metricType = runCatching { VitalMetricType.valueOf(entity.metricType) }
                        .getOrNull() ?: return@mapNotNull null
                    VitalReadingPayload(
                        readingId = entity.readingId,
                        metricType = metricType,
                        timestampEpochMs = entity.timestampEpochMs,
                        endTimestampEpochMs = entity.endTimestampEpochMs,
                        primaryValue = entity.primaryValue,
                        secondaryValue = entity.secondaryValue,
                        sourceLabel = entity.sourceLabel
                    )
                }

                if (mappedReadings.isNotEmpty()) {
                    val vitalsPayload = VitalsBatchPayload(
                        batchId = vitalsBatchId,
                        deviceModel = HeartRateSyncContract.DEVICE_MODEL_PIXEL_WATCH_2,
                        sourceNodeId = localNodeId,
                        createdEpochMs = nowMs,
                        readings = mappedReadings
                    )
                    val gzipBytes = VitalsPayloadCodec.compressBatch(vitalsPayload)
                    val asset = Asset.createFromBytes(gzipBytes)

                    val request = PutDataMapRequest
                        .create("${HeartRateSyncContract.PATH_VITALS_BATCH}/$vitalsBatchId")
                        .apply {
                            dataMap.putAsset(HeartRateSyncContract.KEY_VITALS_PAYLOAD_GZIP_ASSET, asset)
                            dataMap.putLong(HeartRateSyncContract.KEY_SENT_TIMESTAMP_MS, nowMs)
                        }
                        .asPutDataRequest()
                        .apply {
                            if (manualFlush) setUrgent()
                        }

                    dataClient.putDataItem(request).await()
                    dao.markVitalsBatched(vitalsToSend.map { it.readingId }, vitalsBatchId)
                    totalBatchesSent++
                    totalVitalsSent = mappedReadings.size
                    prefsRepo.recordSyncTimestamp(nowMs)
                    Log.i(TAG, "Dispatched vitals batch $vitalsBatchId (${mappedReadings.size} readings)")
                }
            }

            dao.pruneOldSyncedSamples(System.currentTimeMillis() - 86_400_000L)

            if (totalSamplesSent == 0 && totalVitalsSent == 0) {
                SyncDispatchResult.NoPendingSamples
            } else {
                SyncDispatchResult.Dispatched(
                    batchCount = totalBatchesSent,
                    sampleCount = totalSamplesSent,
                    vitalsCount = totalVitalsSent
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to dispatch heart rate & vitals batches", e)
            SyncDispatchResult.Error(e.message ?: "Wear Data Layer sync error")
        }
    }

    private fun resolvePowerMode(manualFlush: Boolean): String {
        if (manualFlush) return HeartRateSyncContract.POWER_MODE_MANUAL_FLUSH
        val batteryIntent = context.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return when {
            isCharging -> HeartRateSyncContract.POWER_MODE_CHARGING_FLUSH
            powerManager?.isPowerSaveMode == true -> HeartRateSyncContract.POWER_MODE_PASSIVE_MCU_BATCH
            else -> HeartRateSyncContract.POWER_MODE_PASSIVE_MCU_BATCH
        }
    }

    companion object {
        private const val TAG = "WearDataLayerSync"
    }
}
