package com.example.wear.health

import android.content.Context
import android.util.Log
import androidx.health.services.client.HealthServices
import androidx.health.services.client.MeasureCallback
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.DeltaDataType
import androidx.health.services.client.data.PassiveListenerConfig
import kotlinx.coroutines.guava.await
import java.util.concurrent.atomic.AtomicReference

/**
 * Manages Health Services PassiveMonitoringClient (background MCU batching)
 * and MeasureClient (strictly foreground-only live preview while Watch UI is visible)
 * on Pixel Watch 2.
 */
class PassiveMonitoringManager(private val context: Context) {

    private val healthClient by lazy { HealthServices.getClient(context.applicationContext) }
    private val passiveClient by lazy { healthClient.passiveMonitoringClient }
    private val measureClient by lazy { healthClient.measureClient }

    private val activeMeasureCallback = AtomicReference<MeasureCallback?>(null)

    suspend fun supportsPassiveHeartRate(): Boolean {
        return try {
            val capabilities = passiveClient.getCapabilitiesAsync().await()
            DataType.HEART_RATE_BPM in capabilities.supportedDataTypesPassiveMonitoring
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query Health Services passive capabilities", e)
            false
        }
    }

    suspend fun supportsMeasureHeartRate(): Boolean {
        return try {
            val capabilities = measureClient.getCapabilitiesAsync().await()
            DataType.HEART_RATE_BPM in capabilities.supportedDataTypesMeasure
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query Health Services measure capabilities", e)
            false
        }
    }

    suspend fun registerPassiveHeartRate(): Result<Unit> = runCatching {
        val capabilities = runCatching { passiveClient.getCapabilitiesAsync().await() }.getOrNull()
        val dataTypes = buildSet {
            add(DataType.HEART_RATE_BPM)
            if (capabilities != null && DataType.VO2_MAX in capabilities.supportedDataTypesPassiveMonitoring) {
                add(DataType.VO2_MAX)
            }
        }
        val config = PassiveListenerConfig.builder()
            .setDataTypes(dataTypes)
            .build()

        passiveClient.setPassiveListenerServiceAsync(
            PassiveHeartRateService::class.java,
            config
        ).await()
        Log.i(TAG, "Registered PassiveHeartRateService for MCU-batched types: $dataTypes")
    }

    suspend fun unregisterPassiveHeartRate(): Result<Unit> = runCatching {
        stopForegroundLiveHeartRate()
        passiveClient.clearPassiveListenerServiceAsync().await()
        Log.i(TAG, "Unregistered PassiveHeartRateService")
    }

    /**
     * Registers a foreground-only MeasureClient stream while WearMainActivity is
     * visible so the user gets immediate BPM telemetry and fresh samples instead of
     * waiting 15-45 minutes for the MCU passive buffer to flush.
     */
    fun startForegroundLiveHeartRate(
        onDataPoints: (DataPointContainer) -> Unit,
        onRegistrationError: (Throwable) -> Unit = {}
    ) {
        if (activeMeasureCallback.get() != null) return

        val callback = object : MeasureCallback {
            override fun onRegistered() {
                Log.d(TAG, "Foreground MeasureClient HR registered")
            }

            override fun onRegistrationFailed(throwable: Throwable) {
                Log.w(TAG, "Foreground MeasureClient HR registration failed", throwable)
                activeMeasureCallback.compareAndSet(this, null)
                onRegistrationError(throwable)
            }

            override fun onAvailabilityChanged(dataType: DeltaDataType<*, *>, availability: Availability) {
                Log.d(TAG, "HR availability changed: $availability")
            }

            override fun onDataReceived(data: DataPointContainer) {
                onDataPoints(data)
            }
        }

        if (activeMeasureCallback.compareAndSet(null, callback)) {
            runCatching {
                measureClient.registerMeasureCallback(DataType.HEART_RATE_BPM, callback)
            }.onFailure { err ->
                activeMeasureCallback.compareAndSet(callback, null)
                onRegistrationError(err)
            }
        }
    }

    suspend fun stopForegroundLiveHeartRate() {
        val callback = activeMeasureCallback.getAndSet(null) ?: return
        runCatching {
            measureClient.unregisterMeasureCallbackAsync(DataType.HEART_RATE_BPM, callback).await()
            Log.d(TAG, "Foreground MeasureClient HR unregistered")
        }.onFailure { err ->
            Log.w(TAG, "Error unregistering MeasureClient HR", err)
        }
    }

    companion object {
        private const val TAG = "PassiveMonitoringMgr"
    }
}
