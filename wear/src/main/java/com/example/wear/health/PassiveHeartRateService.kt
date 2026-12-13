package com.example.wear.health

import android.os.SystemClock
import android.util.Log
import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.HeartRateAccuracy
import com.example.shared.HeartRatePayloadCodec
import com.example.shared.HeartRateSamplePayload
import com.example.shared.HeartRateSyncContract
import com.example.wear.data.QueuedSampleEntity
import com.example.wear.data.WatchHeartRateDatabase
import com.example.wear.data.WatchPreferencesRepository
import com.example.wear.sync.SyncHeartRateWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Bound by Health Services only when a hardware-buffered batch of heart rate
 * samples is ready, keeping CPU and Bluetooth radio asleep in between batches.
 * Downsamples dense sensor streams into fixed time buckets (15s Eco / 5s Standard)
 * so overnight logging stays compact (~1,920 samples/8h instead of 144,000+).
 */
class PassiveHeartRateService : PassiveListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewDataPointsReceived(dataPoints: DataPointContainer) {
        val heartRatePoints = dataPoints.getData(DataType.HEART_RATE_BPM)
        if (heartRatePoints.isEmpty()) return

        val bootInstant = Instant.ofEpochMilli(
            System.currentTimeMillis() - SystemClock.elapsedRealtime()
        )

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

            val sampleEpochMs = point.getTimeInstant(bootInstant).toEpochMilli()
            HeartRateSamplePayload(
                timestampEpochMs = sampleEpochMs,
                bpm = point.value,
                accuracyStatus = accuracyCode
            )
        }

        if (rawValidSamples.isEmpty()) return

        serviceScope.launch {
            val db = WatchHeartRateDatabase.getInstance(applicationContext)
            val dao = db.dao()

            val prefsRepo = WatchPreferencesRepository(applicationContext)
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

            if (downsampled.isEmpty()) return@launch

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
                "Bucketed ${rawValidSamples.size} raw -> ${entities.size} stored (pending=$pendingCount, bucketMs=$bucketIntervalMs)"
            )

            if (pendingCount >= threshold) {
                SyncHeartRateWorker.enqueueImmediateBatchSync(applicationContext, manualFlush = false)
            }
        }
    }

    override fun onPermissionLost() {
        Log.w(TAG, "Background body sensor permission lost; disabling passive monitoring state")
        serviceScope.launch {
            WatchPreferencesRepository(applicationContext).setMonitoringEnabled(false)
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "PassiveHeartRateService"
    }
}
