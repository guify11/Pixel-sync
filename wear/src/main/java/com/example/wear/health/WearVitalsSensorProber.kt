package com.example.wear.health

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import com.example.shared.HrvRmssdCalculator
import com.example.shared.VitalMetricType
import com.example.shared.VitalReadingPayload
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.roundToLong

data class WatchVitalSensorCapabilities(
    val hasHeartBeatRriSensor: Boolean,
    val hasSkinTemperatureSensor: Boolean,
    val hasVendorSpO2Sensor: Boolean,
    val hasVendorRespiratorySensor: Boolean
)

/**
 * Probes real Wear OS hardware sensors via SensorManager and performs
 * strictly bounded one-shot spot captures (immediately unregistering listeners
 * on completion) to preserve Pixel Watch 2 battery life.
 */
class WearVitalsSensorProber(private val context: Context) {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    fun probeCapabilities(): WatchVitalSensorCapabilities {
        val allSensors = sensorManager.getSensorList(Sensor.TYPE_ALL)
        val hasHeartBeat = sensorManager.getDefaultSensor(Sensor.TYPE_HEART_BEAT) != null
        val hasSkinTemp = findSkinTempSensor(allSensors) != null
        val hasSpO2 = findVendorSensor(allSensors, listOf("spo2", "oxygen", "blood_oxygen")) != null
        val hasResp = findVendorSensor(allSensors, listOf("respir", "breath")) != null

        return WatchVitalSensorCapabilities(
            hasHeartBeatRriSensor = hasHeartBeat,
            hasSkinTemperatureSensor = hasSkinTemp,
            hasVendorSpO2Sensor = hasSpO2,
            hasVendorRespiratorySensor = hasResp
        )
    }

    /**
     * Collects real hardware beat-to-beat timestamps from Sensor.TYPE_HEART_BEAT
     * for up to 22 seconds and computes genuine HRV RMSSD (ms).
     * Returns null if the watch firmware restricts TYPE_HEART_BEAT or fewer than
     * 9 valid beats are observed.
     */
    suspend fun captureSpotHrvRmssd(timeoutMs: Long = 22_000L): VitalReadingPayload? {
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_HEART_BEAT) ?: return null
        val beatTimestampsNs = mutableListOf<Long>()

        val collected = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        val confidence = event.values.firstOrNull() ?: 0f
                        if (confidence > 0f) {
                            beatTimestampsNs += event.timestamp
                            if (beatTimestampsNs.size >= 16 && cont.isActive) {
                                sensorManager.unregisterListener(this)
                                cont.resume(beatTimestampsNs.toList())
                            }
                        }
                    }

                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }

                val registered = sensorManager.registerListener(
                    listener,
                    sensor,
                    SensorManager.SENSOR_DELAY_NORMAL
                )
                if (!registered && cont.isActive) {
                    cont.resume(emptyList())
                }

                cont.invokeOnCancellation {
                    sensorManager.unregisterListener(listener)
                }
            }
        } ?: beatTimestampsNs.toList()

        val rmssdMs = HrvRmssdCalculator.computeRmssdMs(collected) ?: return null
        Log.i(TAG, "Captured real HRV RMSSD = $rmssdMs ms from ${collected.size} beats")
        return VitalReadingPayload(
            readingId = UUID.randomUUID().toString(),
            metricType = VitalMetricType.HRV_RMSSD,
            timestampEpochMs = System.currentTimeMillis(),
            primaryValue = rmssdMs,
            sourceLabel = "WATCH_SENSOR"
        )
    }

    /**
     * Reads a single spot reading from a hardware skin temperature sensor if
     * exposed by the Wear OS firmware, unregistering immediately after 1 event.
     */
    suspend fun captureSpotSkinTemperature(
        baselineCelsius: Double = 33.5,
        timeoutMs: Long = 4_000L
    ): VitalReadingPayload? {
        val sensor = findSkinTempSensor(sensorManager.getSensorList(Sensor.TYPE_ALL))
            ?: return null

        val tempCelsius = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Double?> { cont ->
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        val value = event.values.firstOrNull()?.toDouble()
                        sensorManager.unregisterListener(this)
                        if (cont.isActive) {
                            cont.resume(value)
                        }
                    }

                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }

                val registered = sensorManager.registerListener(
                    listener,
                    sensor,
                    SensorManager.SENSOR_DELAY_NORMAL
                )
                if (!registered && cont.isActive) {
                    cont.resume(null)
                }
                cont.invokeOnCancellation {
                    sensorManager.unregisterListener(listener)
                }
            }
        } ?: return null

        if (tempCelsius !in 25.0..43.0) return null
        val now = System.currentTimeMillis()
        val delta = ((tempCelsius - baselineCelsius) * 100.0).roundToLong() / 100.0

        return VitalReadingPayload(
            readingId = UUID.randomUUID().toString(),
            metricType = VitalMetricType.SKIN_TEMPERATURE,
            timestampEpochMs = now - 60_000L,
            endTimestampEpochMs = now,
            primaryValue = delta,
            secondaryValue = baselineCelsius,
            sourceLabel = "WATCH_SENSOR"
        )
    }

    private fun findSkinTempSensor(sensors: List<Sensor>): Sensor? {
        return sensors.firstOrNull { sensor ->
            val st = sensor.stringType.lowercase()
            val nm = sensor.name.lowercase()
            (st.contains("skin") && st.contains("temp")) ||
                (nm.contains("skin") && nm.contains("temp")) ||
                st.contains("wrist_temp")
        }
    }

    private fun findVendorSensor(sensors: List<Sensor>, keywords: List<String>): Sensor? {
        return sensors.firstOrNull { sensor ->
            val st = sensor.stringType.lowercase()
            val nm = sensor.name.lowercase()
            keywords.any { kw -> st.contains(kw) || nm.contains(kw) }
        }
    }

    companion object {
        private const val TAG = "WearVitalsProber"
    }
}
