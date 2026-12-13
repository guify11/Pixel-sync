package com.example.sync

import android.util.Log
import com.example.data.HealthConnectSyncStatus
import com.example.data.PhoneHeartRateDatabase
import com.example.data.StoredSampleEntity
import com.example.data.SyncedBatchEntity
import com.example.data.SyncedVitalEntity
import com.example.health.HealthConnectRepository
import com.example.health.HealthConnectWriteOutcome
import com.example.shared.BatchAckPayload
import com.example.shared.HeartRateBatchPayload
import com.example.shared.HeartRatePayloadCodec
import com.example.shared.HeartRateSyncContract
import com.example.shared.VitalsAckPayload
import com.example.shared.VitalsBatchPayload
import com.example.shared.VitalsPayloadCodec
import com.google.android.gms.wearable.Asset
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

private data class IncomingHrDataItem(
    val sourceNodeId: String,
    val jsonFallback: String?,
    val gzipAsset: Asset?
)

private data class IncomingVitalsDataItem(
    val sourceNodeId: String,
    val gzipAsset: Asset
)

/**
 * Receives GZIP-compressed Heart Rate and Extended Vitals batches from Pixel Watch 2,
 * persists them in Room, writes idempotent records to Health Connect, and ACKs back
 * to the Watch so it can purge its local queue and DataItem store.
 */
class PhoneDataLayerService : WearableListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        val incomingHrItems = mutableListOf<IncomingHrDataItem>()
        val incomingVitalsItems = mutableListOf<IncomingVitalsDataItem>()

        dataEvents.forEach { event ->
            if (event.type != DataEvent.TYPE_CHANGED) return@forEach
            val path = event.dataItem.uri.path.orEmpty()
            val sourceNodeId = event.dataItem.uri.host ?: ""
            val dataMap = DataMapItem.fromDataItem(event.dataItem).dataMap

            when {
                path.startsWith(HeartRateSyncContract.PATH_HEART_RATE_BATCH) -> {
                    val gzipAsset = dataMap.getAsset(HeartRateSyncContract.KEY_BATCH_PAYLOAD_GZIP_ASSET)
                    val json = dataMap.getString(HeartRateSyncContract.KEY_BATCH_PAYLOAD_JSON)
                    if (gzipAsset != null || !json.isNullOrBlank()) {
                        incomingHrItems += IncomingHrDataItem(
                            sourceNodeId = sourceNodeId,
                            jsonFallback = json,
                            gzipAsset = gzipAsset
                        )
                    }
                }

                path.startsWith(HeartRateSyncContract.PATH_VITALS_BATCH) -> {
                    val gzipAsset = dataMap.getAsset(HeartRateSyncContract.KEY_VITALS_PAYLOAD_GZIP_ASSET)
                    if (gzipAsset != null) {
                        incomingVitalsItems += IncomingVitalsDataItem(
                            sourceNodeId = sourceNodeId,
                            gzipAsset = gzipAsset
                        )
                    }
                }
            }
        }

        if (incomingHrItems.isEmpty() && incomingVitalsItems.isEmpty()) return

        scope.launch {
            val db = PhoneHeartRateDatabase.getInstance(applicationContext)
            val dao = db.dao()
            val hcRepo = HealthConnectRepository(applicationContext)
            val dataClient = Wearable.getDataClient(applicationContext)

            processHeartRateItems(incomingHrItems, dao, hcRepo, dataClient)
            processVitalsItems(incomingVitalsItems, dao, hcRepo, dataClient)
        }
    }

    private suspend fun processHeartRateItems(
        items: List<IncomingHrDataItem>,
        dao: com.example.data.PhoneHeartRateDao,
        hcRepo: HealthConnectRepository,
        dataClient: com.google.android.gms.wearable.DataClient
    ) {
        for (item in items) {
            val batch: HeartRateBatchPayload = when {
                item.gzipAsset != null -> {
                    val compressed = runCatching {
                        dataClient.getFdForAsset(item.gzipAsset).await().inputStream.use {
                            it.readBytes()
                        }
                    }.getOrNull() ?: continue
                    HeartRatePayloadCodec.decompressBatch(compressed) ?: continue
                }

                !item.jsonFallback.isNullOrBlank() -> {
                    HeartRatePayloadCodec.decodeBatch(item.jsonFallback) ?: continue
                }

                else -> continue
            }

            val sanitized = HeartRatePayloadCodec.sanitizeSamples(batch.samples)
            val summary = HeartRatePayloadCodec.summarize(batch) ?: continue
            val payloadJson = item.jsonFallback ?: HeartRatePayloadCodec.encodeBatch(batch)

            dao.upsertBatch(
                SyncedBatchEntity(
                    batchId = batch.batchId,
                    deviceModel = batch.deviceModel,
                    sourceNodeId = batch.sourceNodeId.ifBlank { item.sourceNodeId },
                    receivedEpochMs = System.currentTimeMillis(),
                    startEpochMs = summary.startEpochMs,
                    endEpochMs = summary.endEpochMs,
                    sampleCount = summary.sampleCount,
                    minBpm = summary.minBpm,
                    maxBpm = summary.maxBpm,
                    avgBpm = summary.avgBpm,
                    powerMode = batch.powerMode,
                    healthConnectStatus = HealthConnectSyncStatus.PENDING,
                    payloadJson = payloadJson
                )
            )

            dao.insertSamples(
                sanitized.takeLast(500).map { sample ->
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
                HealthConnectWriteOutcome.FeatureUnsupported,
                HealthConnectWriteOutcome.EmptyPayload -> {
                    dao.updateBatchStatus(
                        batch.batchId,
                        HealthConnectSyncStatus.FAILED,
                        "Health Connect unavailable or empty batch"
                    )
                }
            }

            val targetNode = item.sourceNodeId.ifBlank { batch.sourceNodeId }
            if (targetNode.isNotBlank()) {
                sendHrAckToWatch(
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

    private suspend fun processVitalsItems(
        items: List<IncomingVitalsDataItem>,
        dao: com.example.data.PhoneHeartRateDao,
        hcRepo: HealthConnectRepository,
        dataClient: com.google.android.gms.wearable.DataClient
    ) {
        for (item in items) {
            val compressed = runCatching {
                dataClient.getFdForAsset(item.gzipAsset).await().inputStream.use {
                    it.readBytes()
                }
            }.getOrNull() ?: continue

            val batch: VitalsBatchPayload = VitalsPayloadCodec.decompressBatch(compressed) ?: continue
            val validReadings = batch.readings.filter { VitalsPayloadCodec.isPhysiologicallyValid(it) }
            if (validReadings.isEmpty()) continue

            dao.upsertVitals(
                validReadings.map { reading ->
                    SyncedVitalEntity(
                        readingId = reading.readingId,
                        batchId = batch.batchId,
                        deviceModel = batch.deviceModel,
                        metricType = reading.metricType.name,
                        timestampEpochMs = reading.timestampEpochMs,
                        endTimestampEpochMs = reading.endTimestampEpochMs,
                        primaryValue = reading.primaryValue,
                        secondaryValue = reading.secondaryValue,
                        sourceLabel = reading.sourceLabel,
                        healthConnectStatus = HealthConnectSyncStatus.PENDING
                    )
                }
            )

            var writtenCount = 0
            var needsRetry = false
            for (reading in validReadings) {
                when (val outcome = hcRepo.writeVitalReading(reading, batch.deviceModel)) {
                    is HealthConnectWriteOutcome.Success -> {
                        writtenCount++
                        dao.updateVitalStatus(reading.readingId, HealthConnectSyncStatus.WRITTEN, null)
                    }

                    HealthConnectWriteOutcome.PermissionsMissing -> {
                        dao.updateVitalStatus(
                            reading.readingId,
                            HealthConnectSyncStatus.PERMISSION_REQUIRED,
                            "Grant ${reading.metricType.displayLabel} permission"
                        )
                        needsRetry = true
                    }

                    HealthConnectWriteOutcome.FeatureUnsupported -> {
                        dao.updateVitalStatus(
                            reading.readingId,
                            HealthConnectSyncStatus.FEATURE_UNSUPPORTED,
                            "Health Connect feature unsupported on this OS"
                        )
                    }

                    is HealthConnectWriteOutcome.Failure -> {
                        dao.updateVitalStatus(
                            reading.readingId,
                            HealthConnectSyncStatus.FAILED,
                            outcome.reason
                        )
                        needsRetry = true
                    }

                    HealthConnectWriteOutcome.SdkUnavailable,
                    HealthConnectWriteOutcome.EmptyPayload -> {
                        dao.updateVitalStatus(
                            reading.readingId,
                            HealthConnectSyncStatus.FAILED,
                            "Health Connect unavailable or invalid reading"
                        )
                    }
                }
            }

            if (needsRetry) {
                HealthConnectWriteWorker.enqueue(applicationContext)
            }

            val targetNode = item.sourceNodeId.ifBlank { batch.sourceNodeId }
            if (targetNode.isNotBlank()) {
                sendVitalsAckToWatch(
                    nodeId = targetNode,
                    ack = VitalsAckPayload(
                        batchId = batch.batchId,
                        receivedEpochMs = System.currentTimeMillis(),
                        writtenCount = writtenCount,
                        totalCount = validReadings.size
                    )
                )
            }
        }
    }

    private suspend fun sendHrAckToWatch(nodeId: String, ack: BatchAckPayload) {
        try {
            val bytes = HeartRatePayloadCodec.encodeAck(ack).toByteArray(Charsets.UTF_8)
            Wearable.getMessageClient(applicationContext)
                .sendMessage(nodeId, HeartRateSyncContract.PATH_HEART_RATE_ACK, bytes)
                .await()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to send HR ACK back to watch node $nodeId", e)
        }
    }

    private suspend fun sendVitalsAckToWatch(nodeId: String, ack: VitalsAckPayload) {
        try {
            val bytes = VitalsPayloadCodec.encodeAck(ack).toByteArray(Charsets.UTF_8)
            Wearable.getMessageClient(applicationContext)
                .sendMessage(nodeId, HeartRateSyncContract.PATH_VITALS_ACK, bytes)
                .await()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to send Vitals ACK back to watch node $nodeId", e)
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
