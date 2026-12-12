package com.example.sync

import android.util.Log
import com.example.data.HealthConnectSyncStatus
import com.example.data.PhoneHeartRateDatabase
import com.example.data.StoredSampleEntity
import com.example.data.SyncedBatchEntity
import com.example.health.HealthConnectRepository
import com.example.health.HealthConnectWriteOutcome
import com.example.shared.BatchAckPayload
import com.example.shared.HeartRatePayloadCodec
import com.example.shared.HeartRateSyncContract
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Receives batched heart rate DataItems from the Pixel Watch 2, persists them in
 * Room, writes them into Android Health Connect, and sends an ACK back to the Watch
 * so the Watch can purge its local queue.
 */
class PhoneDataLayerService : WearableListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        val payloads = mutableListOf<Pair<String, String>>()
        dataEvents.forEach { event ->
            if (event.type == DataEvent.TYPE_CHANGED) {
                val path = event.dataItem.uri.path.orEmpty()
                if (path.startsWith(HeartRateSyncContract.PATH_HEART_RATE_BATCH)) {
                    val dataMap = DataMapItem.fromDataItem(event.dataItem).dataMap
                    val json = dataMap.getString(HeartRateSyncContract.KEY_BATCH_PAYLOAD_JSON)
                    val sourceNodeId = event.dataItem.uri.host ?: ""
                    if (!json.isNullOrBlank()) {
                        payloads += sourceNodeId to json
                    }
                }
            }
        }

        if (payloads.isEmpty()) return

        scope.launch {
            val db = PhoneHeartRateDatabase.getInstance(applicationContext)
            val dao = db.dao()
            val hcRepo = HealthConnectRepository(applicationContext)

            for ((uriHostNodeId, json) in payloads) {
                val batch = HeartRatePayloadCodec.decodeBatch(json) ?: continue
                val sanitized = HeartRatePayloadCodec.sanitizeSamples(batch.samples)
                val summary = HeartRatePayloadCodec.summarize(batch) ?: continue

                dao.upsertBatch(
                    SyncedBatchEntity(
                        batchId = batch.batchId,
                        deviceModel = batch.deviceModel,
                        sourceNodeId = batch.sourceNodeId.ifBlank { uriHostNodeId },
                        receivedEpochMs = System.currentTimeMillis(),
                        startEpochMs = summary.startEpochMs,
                        endEpochMs = summary.endEpochMs,
                        sampleCount = summary.sampleCount,
                        minBpm = summary.minBpm,
                        maxBpm = summary.maxBpm,
                        avgBpm = summary.avgBpm,
                        powerMode = batch.powerMode,
                        healthConnectStatus = HealthConnectSyncStatus.PENDING,
                        payloadJson = json
                    )
                )

                dao.insertSamples(
                    sanitized.map { sample ->
                        StoredSampleEntity(
                            timestampEpochMs = sample.timestampEpochMs,
                            batchId = batch.batchId,
                            bpm = sample.bpm,
                            accuracyStatus = sample.accuracyStatus
                        )
                    }
                )

                val outcome = hcRepo.writeHeartRateBatch(batch)
                val written = outcome is HealthConnectWriteOutcome.Success
                when (outcome) {
                    is HealthConnectWriteOutcome.Success -> {
                        dao.updateBatchStatus(batch.batchId, HealthConnectSyncStatus.WRITTEN, null)
                    }

                    HealthConnectWriteOutcome.PermissionsMissing -> {
                        dao.updateBatchStatus(
                            batch.batchId,
                            HealthConnectSyncStatus.PERMISSION_REQUIRED,
                            "Grant Health Connect write permission"
                        )
                        HealthConnectWriteWorker.enqueue(applicationContext)
                    }

                    is HealthConnectWriteOutcome.Failure -> {
                        dao.updateBatchStatus(
                            batch.batchId,
                            HealthConnectSyncStatus.FAILED,
                            outcome.reason
                        )
                        HealthConnectWriteWorker.enqueue(applicationContext)
                    }

                    HealthConnectWriteOutcome.SdkUnavailable,
                    HealthConnectWriteOutcome.EmptyPayload -> {
                        dao.updateBatchStatus(
                            batch.batchId,
                            HealthConnectSyncStatus.FAILED,
                            "Health Connect unavailable or empty batch"
                        )
                    }
                }

                val targetNode = uriHostNodeId.ifBlank { batch.sourceNodeId }
                if (targetNode.isNotBlank()) {
                    sendAckToWatch(
                        nodeId = targetNode,
                        ack = BatchAckPayload(
                            batchId = batch.batchId,
                            receivedEpochMs = System.currentTimeMillis(),
                            writtenToHealthConnect = written,
                            sampleCount = summary.sampleCount
                        )
                    )
                }
            }
        }
    }

    private suspend fun sendAckToWatch(nodeId: String, ack: BatchAckPayload) {
        try {
            val bytes = HeartRatePayloadCodec.encodeAck(ack).toByteArray(Charsets.UTF_8)
            Wearable.getMessageClient(applicationContext)
                .sendMessage(nodeId, HeartRateSyncContract.PATH_HEART_RATE_ACK, bytes)
                .await()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to send ACK back to watch node $nodeId", e)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "PhoneDataLayerService"
    }
}
