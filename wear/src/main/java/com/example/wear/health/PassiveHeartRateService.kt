package com.example.wear.health

import android.util.Log
import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.DataPointContainer
import com.example.wear.data.WatchPreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Bound by Health Services only when a hardware-buffered batch of heart rate
 * (or passive VO2 Max) samples is ready, keeping CPU and Bluetooth radio asleep
 * in between batches.
 */
class PassiveHeartRateService : PassiveListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewDataPointsReceived(dataPoints: DataPointContainer) {
        serviceScope.launch {
            HeartRateIngestor.ingestDataPoints(
                context = applicationContext,
                dataPoints = dataPoints,
                triggerImmediateSync = true
            )
        }
    }

    override fun onPermissionLost() {
        Log.w(TAG, "Background sensor permission lost; disabling passive monitoring state")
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
