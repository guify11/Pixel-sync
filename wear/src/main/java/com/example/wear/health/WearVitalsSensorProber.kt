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
    val hasHeartRateSensor: Boolean = false,
    val hasHeartBeatRriSensor: Boolean = false,
    val hasSkinTemperatureSensor: Boolean = false,
    val hasVendorSpO2Sensor: Boolean = false,
    val hasVendorRespiratorySensor: Boolean = false,
    val sensorInventorySummary: String = "Checking sensors..."
)

/**
 * Probes real Wear OS hardware sensors via SensorManager and performs
 * strictly bounded one-shot spot captures (immediately unregistering listeners
 * on completion) to preserve Pixel Watch 2 battery life.
 */
class WearVitalsSensorProber(context: Context) {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    fun probeCapabilities(): WatchVitalSensorCapabilities {
        val allSensors = sensorManager.getSensorList(Sensor.TYPE_ALL)
        val hasHrSensor = sensorManager.getDefaultSensor(Sensor.TYPE_HEART_RATE) != null ||
            allSensors.any { it.type == Sensor.TYPE_HEART_RATE }
        val heartBeatSensor = findHeartBeatSensor(allSensors)
        val skinTempSensor = findSkinTempSensor(allSensors)
        val spo2Sensor = findVendorSensor(allSensors, listOf("spo2", "oxygen", "blood_oxygen"))
        val respSensor = findVendorSensor(allSensors, listOf("respir", "breath"))

        val detectedLabels = buildList {
            if (hasHrSensor) add("HR")
            if (heartBeatSensor != null) add("RRI/HRV")
            if (skinTempSensor != null) add("SkinTemp")
            if (spo2Sensor != null) add("SpO2")
            if (respSensor != null) add("Resp")
        }
        val extraHalSensors = allSensors
            .filter { it.type >= Sensor.TYPE_DEVICE_PRIVATE_BASE }
            .map { it.name.take(18) }
            .filterNot { name ->
                val lc = name.lowercase()
                listOf("accel", "gyro", "mag", "baro", "light", "prox", "step", "tilt", "wake", "glance", "orient", "gravity")
                    .any { lc.contains(it) }
            }
            .distinct()
            .take(3)

        val summary = buildString {
            append(
                if (detectedLabels.isEmpty()) {
                    "MCU (${allSensors.size} sensors)"
                } else {
                    detectedLabels.joinToString(" • ")
                }
            )
            if (extraHalSensors.isNotEmpty()) {
                append(" [${extraHalSensors.joinToString(",")}]")
            }
        }

        return WatchVitalSensorCapabilities(
            hasHeartRateSensor = hasHrSensor,
            hasHeartBeatRriSensor = heartBeatSensor != null,
            hasSkinTemperatureSensor = skinTempSensor != null,
            hasVendorSpO2Sensor = spo2Sensor != null,
            hasVendorRespiratorySensor = respSensor != null,
            sensorInventorySummary = summary
        )
    }

    /**
     * Collects real hardware beat-to-beat timestamps from Sensor.TYPE_HEART_BEAT
     * (or vendor IBI/PPI/RRI sensor if exposed) for up to 22 seconds and computes
     * genuine HRV RMSSD (ms). Returns null if the watch firmware restricts raw IBI
     * or fewer than 9 valid beats are observed.
     */
    suspend fun captureSpotHrvRmssd(timeoutMs: Long = 22_000L): VitalReadingPayload? {
        val allSensors = sensorManager.getSensorList(Sensor.TYPE_ALL)
        val sensor = findHeartBeatSensor(allSensors) ?: return null
        val beatTimestampsNs = mutableListOf<Long>()

        val collected = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        val value = event.values.firstOrNull() ?: 0f
                        if (value > 0f) {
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
        Log.i(TAG, "Captured real HRV RMSSD = $rmssdMs ms from ${collected.size} beats (${sensor.name})")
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

    private fun findHeartBeatSensor(sensors: List<Sensor>): Sensor? {
        sensorManager.getDefaultSensor(Sensor.TYPE_HEART_BEAT)?.let { return it }
        return sensors.firstOrNull { sensor ->
            if (sensor.type == Sensor.TYPE_HEART_BEAT) return@firstOrNull true
            val st = sensor.stringType.lowercase()
            val nm = sensor.name.lowercase()
            st.contains("heart_beat") ||
                nm.contains("heart beat") ||
                st.contains("ibi") ||
                st.contains("ppi") ||
                st.contains("rri") ||
                st.contains("hrv") ||
                nm.contains("ibi") ||
                nm.contains("hrv")
        }
    }

    private fun findSkinTempSensor(sensors: List<Sensor>): Sensor? {
        val ignoredKeywords = listOf("battery", "cpu", "soc", "charger", "pmic", "usb", "board", "pa_therm")
        return sensors.firstOrNull { sensor ->
            val st = sensor.stringType.lowercase()
            val nm = sensor.name.lowercase()
            if (ignoredKeywords.any { st.contains(it) || nm.contains(it) }) return@firstOrNull false
            ((st.contains("skin") || st.contains("wrist") || st.contains("body")) && st.contains("temp")) ||
                ((nm.contains("skin") || nm.contains("wrist") || nm.contains("body")) && nm.contains("temp")) ||
                st.contains("skintemp") ||
                nm.contains("skintemp")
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
