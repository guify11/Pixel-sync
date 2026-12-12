package com.example.wear.health

import android.content.Context
import android.util.Log
import androidx.health.services.client.HealthServices
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.PassiveListenerConfig
import kotlinx.coroutines.guava.await

/**
 * Manages Health Services PassiveMonitoringClient on Pixel Watch 2.
 *
 * Uses PassiveListenerService so the Watch MCU / sensor hub handles continuous
 * heart rate sampling and delivers hardware-batched updates without waking
 * the main application processor or holding foreground ExerciseClient wakelocks.
 */
class PassiveMonitoringManager(private val context: Context) {

    private val passiveClient by lazy {
        HealthServices.getClient(context.applicationContext).passiveMonitoringClient
    }

    suspend fun supportsPassiveHeartRate(): Boolean {
        return try {
            val capabilities = passiveClient.getCapabilitiesAsync().await()
            DataType.HEART_RATE_BPM in capabilities.supportedDataTypesPassiveMonitoring
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query Health Services passive capabilities", e)
            false
        }
    }

    suspend fun registerPassiveHeartRate(): Result<Unit> = runCatching {
        val config = PassiveListenerConfig.builder()
            .setDataTypes(setOf(DataType.HEART_RATE_BPM))
            .build()

        passiveClient.setPassiveListenerServiceAsync(
            PassiveHeartRateService::class.java,
            config
        ).await()
        Log.i(TAG, "Registered PassiveHeartRateService for MCU-batched HEART_RATE_BPM")
    }

    suspend fun unregisterPassiveHeartRate(): Result<Unit> = runCatching {
        passiveClient.clearPassiveListenerServiceAsync().await()
        Log.i(TAG, "Unregistered PassiveHeartRateService")
    }

    companion object {
        private const val TAG = "PassiveMonitoringMgr"
    }
}
