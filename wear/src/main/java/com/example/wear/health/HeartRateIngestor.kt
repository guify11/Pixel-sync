package com.example.wear.health

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.HeartRateAccuracy
import com.example.shared.HeartRatePayloadCodec
import com.example.shared.HeartRateSamplePayload
import com.example.shared.HeartRateSyncContract
import com.example.shared.VitalMetricType
import com.example.shared.VitalReadingPayload
import com.example.shared.VitalsPayloadCodec
import com.example.wear.data.QueuedSampleEntity
import com.example.wear.data.QueuedVitalEntity
import com.example.wear.data.WatchHeartRateDatabase
import com.example.wear.data.WatchPreferencesRepository
import com.example.wear.sync.SyncHeartRateWorker
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.util.UUID

/**
 * Shared ingestion pipeline for both Health Services PassiveMonitoringClient
 * and active foreground MeasureClient callbacks. Buckets dense streams (15s Eco
 * or 5s Standard) to prevent excessive overnight sample accumulation.
 */
object HeartRateIngestor {

    private const val TAG = "HeartRateIngestor"

    suspend fun ingestDataPoints(
        context: Context,
        dataPoints: DataPointContainer,
        triggerImmediateSync: Boolean = true
    ): Double? {
        val bootInstant = Instant.ofEpochMilli(
            System.currentTimeMillis() - SystemClock.elapsedRealtime()
        )
        val db = WatchHeartRateDatabase.getInstance(context.applicationContext)
        val dao = db.dao()

        // 1. Ingest VO2 Max if Health Services delivered it
        val vo2Points = dataPoints.getData(DataType.VO2_MAX)
        for (point in vo2Points) {
            val epochMs = point.getTimeInstant(bootInstant).toEpochMilli()
            val reading = VitalReadingPayload(
                readingId = UUID.randomUUID().toString(),
                metricType = VitalMetricType.VO2_MAX,
                timestampEpochMs = epochMs,
                primaryValue = point.value,
                sourceLabel = "WATCH_SENSOR"
            )
            if (VitalsPayloadCodec.isPhysiologicallyValid(reading)) {
                dao.insertVital(
                    QueuedVitalEntity(
                        readingId = reading.readingId,
                        metricType = reading.metricType.name,
                        timestampEpochMs = reading.timestampEpochMs,
                        primaryValue = reading.primaryValue,
                        sourceLabel = reading.sourceLabel
                    )
                )
            }
        }

        // 2. Ingest Heart Rate BPM points
        val heartRatePoints = dataPoints.getData(DataType.HEART_RATE_BPM)
        if (heartRatePoints.isEmpty()) return null

        val rawValidSamples = heartRatePoints.mapNotNull { point ->
            val accuracyStatus = (point.accuracy as? HeartRateAccuracy)?.sensorStatus
            val accuracyCode = when (accuracyStatus) {
                HeartRateAccuracy.SensorStatus.ACCURACY_HIGH -> 3
                HeartRateAccuracy.SensorStatus.ACCURACY_MEDIUM -> 2
                HeartRateAccuracy.SensorStatus.ACCURACY_LOW -> 1
                HeartRateAccuracy.SensorStatus.NO_CONTACT,
                HeartRateAccuracy.SensorStatus.UNRELIABLE,
                HeartRateAccuracy.SensorStatus.UNKNOWN,
                null -> 0
                else -> 1
            }

            if (accuracyStatus == HeartRateAccuracy.SensorStatus.NO_CONTACT ||
                point.value !in HeartRateSyncContract.MIN_VALID_BPM..HeartRateSyncContract.MAX_VALID_BPM
            ) {
                return@mapNotNull null
            }

            HeartRateSamplePayload(
                timestampEpochMs = point.getTimeInstant(bootInstant).toEpochMilli(),
                bpm = point.value,
                accuracyStatus = accuracyCode
            )
        }

        if (rawValidSamples.isEmpty()) return null
        val latestLiveBpm = rawValidSamples.maxByOrNull { it.timestampEpochMs }?.bpm

        val prefsRepo = WatchPreferencesRepository(context.applicationContext)
        val prefs = prefsRepo.preferencesFlow.first()
        val bucketIntervalMs = if (prefs.batterySaverBatching) {
            HeartRateSyncContract.ECO_SAMPLE_BUCKET_MS
        } else {
            HeartRateSyncContract.STANDARD_SAMPLE_BUCKET_MS
        }

        val lastBucket = (dao.getLatestTimestampEpochMs() ?: -1L) / bucketIntervalMs
        val downsampled = HeartRatePayloadCodec
            .downsampleByInterval(rawValidSamples, bucketIntervalMs)
            .filter { (it.timestampEpochMs / bucketIntervalMs) > lastBucket }

        if (downsampled.isNotEmpty()) {
            val entities = downsampled.map { sample ->
                QueuedSampleEntity(
                    timestampEpochMs = sample.timestampEpochMs,
                    bpm = sample.bpm,
                    accuracyStatus = sample.accuracyStatus,
                    synced = false
                )
            }

            dao.insertSamples(entities)
            prefsRepo.incrementCapturedSamples(entities.size)

            val pendingCount = dao.getPendingCount()
            val threshold = if (prefs.batterySaverBatching) {
                HeartRateSyncContract.DEFAULT_WATCH_BATCH_THRESHOLD
            } else {
                4
            }

            Log.d(
                TAG,
                "Bucketed ${rawValidSamples.size} raw -> ${entities.size} stored (pending=$pendingCount)"
            )

            if (triggerImmediateSync && pendingCount >= threshold) {
                SyncHeartRateWorker.enqueueImmediateBatchSync(context.applicationContext, manualFlush = false)
            }
        }

        return latestLiveBpm
    }
}
