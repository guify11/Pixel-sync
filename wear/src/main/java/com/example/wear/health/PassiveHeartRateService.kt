package com.example.wear.health

import android.os.SystemClock
import android.util.Log
import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.HeartRateAccuracy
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
 */
class PassiveHeartRateService : PassiveListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewDataPointsReceived(dataPoints: DataPointContainer) {
        val heartRatePoints = dataPoints.getData(DataType.HEART_RATE_BPM)
        if (heartRatePoints.isEmpty()) return

        val bootInstant = Instant.ofEpochMilli(
            System.currentTimeMillis() - SystemClock.elapsedRealtime()
        )

        val validSamples = heartRatePoints.mapNotNull { point ->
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

            // Skip off-body / invalid zero BPM samples to preserve battery and data quality
            if (accuracyStatus == HeartRateAccuracy.SensorStatus.NO_CONTACT ||
                point.value !in HeartRateSyncContract.MIN_VALID_BPM..HeartRateSyncContract.MAX_VALID_BPM
            ) {
                return@mapNotNull null
            }

            val sampleEpochMs = point.getTimeInstant(bootInstant).toEpochMilli()
            QueuedSampleEntity(
                timestampEpochMs = sampleEpochMs,
                bpm = point.value,
                accuracyStatus = accuracyCode,
                synced = false
            )
        }

        if (validSamples.isEmpty()) return

        serviceScope.launch {
            val db = WatchHeartRateDatabase.getInstance(applicationContext)
            val dao = db.dao()
            dao.insertSamples(validSamples)

            val prefsRepo = WatchPreferencesRepository(applicationContext)
            prefsRepo.incrementCapturedSamples(validSamples.size)
            val prefs = prefsRepo.preferencesFlow.first()

            val pendingCount = dao.getPendingCount()
            val threshold = if (prefs.batterySaverBatching) {
                HeartRateSyncContract.DEFAULT_WATCH_BATCH_THRESHOLD
            } else {
                4
            }

            Log.d(TAG, "Queued ${validSamples.size} HR samples (pending=$pendingCount, threshold=$threshold)")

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
