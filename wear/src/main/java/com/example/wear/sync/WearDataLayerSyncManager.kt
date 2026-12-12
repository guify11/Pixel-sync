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
import com.example.wear.data.WatchHeartRateDatabase
import com.example.wear.data.WatchPreferencesRepository
import com.example.wear.data.WearSyncLogEntity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await
import java.util.UUID

sealed class SyncDispatchResult {
    data class Dispatched(val batchId: String, val sampleCount: Int) : SyncDispatchResult()
    data object NoPendingSamples : SyncDispatchResult()
    data object WearableApiUnavailable : SyncDispatchResult()
    data object NoReachableCompanion : SyncDispatchResult()
    data class Error(val message: String) : SyncDispatchResult()
}

/**
 * Transmits queued heart rate samples from Pixel Watch 2 to the companion phone
 * using the Wearable Data Layer API in power-aware batches.
 */
class WearDataLayerSyncManager(private val context: Context) {

    private val db by lazy { WatchHeartRateDatabase.getInstance(context.applicationContext) }
    private val prefsRepo by lazy { WatchPreferencesRepository(context.applicationContext) }

    suspend fun flushPendingSamples(manualFlush: Boolean): SyncDispatchResult {
        val pending = db.dao().getPendingSamples(limit = 250)
        if (pending.isEmpty()) return SyncDispatchResult.NoPendingSamples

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
                // Keep samples queued locally in Room until phone Bluetooth link is back
                // to avoid unnecessary Data Layer cloud wakeups while disconnected.
                Log.d(TAG, "Companion phone unreachable; deferring ${pending.size} samples")
                return SyncDispatchResult.NoReachableCompanion
            }

            val localNodeId = runCatching { nodeClient.localNode.await().id }.getOrDefault("watch")
            val batchId = UUID.randomUUID().toString()
            val nowMs = System.currentTimeMillis()
            val powerMode = resolvePowerMode(manualFlush)

            val payload = HeartRateBatchPayload(
                batchId = batchId,
                deviceModel = HeartRateSyncContract.DEVICE_MODEL_PIXEL_WATCH_2,
                sourceNodeId = localNodeId,
                createdEpochMs = nowMs,
                powerMode = powerMode,
                samples = pending.map {
                    HeartRateSamplePayload(
                        timestampEpochMs = it.timestampEpochMs,
                        bpm = it.bpm,
                        accuracyStatus = it.accuracyStatus
                    )
                }
            )

            val json = HeartRatePayloadCodec.encodeBatch(payload)
            val request = PutDataMapRequest
                .create("${HeartRateSyncContract.PATH_HEART_RATE_BATCH}/$batchId")
                .apply {
                    dataMap.putString(HeartRateSyncContract.KEY_BATCH_PAYLOAD_JSON, json)
                    dataMap.putLong(HeartRateSyncContract.KEY_SENT_TIMESTAMP_MS, nowMs)
                }
                .asPutDataRequest()
                .apply {
                    if (manualFlush) {
                        setUrgent()
                    }
                }

            dataClient.putDataItem(request).await()

            db.dao().markSamplesBatched(pending.map { it.id }, batchId)
            db.dao().insertSyncLog(
                WearSyncLogEntity(
                    batchId = batchId,
                    sampleCount = pending.size,
                    sentEpochMs = nowMs,
                    acknowledged = false,
                    powerMode = powerMode
                )
            )
            prefsRepo.recordSyncTimestamp(nowMs)

            Log.i(TAG, "Dispatched batch $batchId (${pending.size} samples, mode=$powerMode)")
            SyncDispatchResult.Dispatched(batchId = batchId, sampleCount = pending.size)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to dispatch heart rate batch", e)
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
