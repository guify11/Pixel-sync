package com.example.shared

import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.roundToLong
import kotlin.math.sqrt

enum class VitalMetricType(val displayLabel: String, val unitLabel: String) {
    VO2_MAX("VO2 Max", "mL/kg/min"),
    RESPIRATORY_RATE("Respiratory Rate", "rpm"),
    BLOOD_PRESSURE("Blood Pressure", "mmHg"),
    OXYGEN_SATURATION("Oxygen Saturation (SpO2)", "%"),
    SKIN_TEMPERATURE("Skin Temperature", "°C"),
    HRV_RMSSD("HRV (RMSSD)", "ms")
}

@JsonClass(generateAdapter = true)
data class VitalReadingPayload(
    val readingId: String,
    val metricType: VitalMetricType,
    val timestampEpochMs: Long,
    val endTimestampEpochMs: Long? = null,
    val primaryValue: Double,
    val secondaryValue: Double? = null,
    val sourceLabel: String = "WATCH_SENSOR"
)

@JsonClass(generateAdapter = true)
data class VitalsBatchPayload(
    val batchId: String,
    val deviceModel: String,
    val sourceNodeId: String,
    val createdEpochMs: Long,
    val readings: List<VitalReadingPayload>
)

@JsonClass(generateAdapter = true)
data class VitalsAckPayload(
    val batchId: String,
    val receivedEpochMs: Long,
    val writtenCount: Int,
    val totalCount: Int
)

object VitalsPayloadCodec {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val batchAdapter = moshi.adapter(VitalsBatchPayload::class.java)
    private val ackAdapter = moshi.adapter(VitalsAckPayload::class.java)

    fun encodeBatch(payload: VitalsBatchPayload): String = batchAdapter.toJson(payload)

    fun decodeBatch(json: String): VitalsBatchPayload? = runCatching {
        batchAdapter.fromJson(json)
    }.getOrNull()

    fun compressBatch(payload: VitalsBatchPayload): ByteArray {
        val jsonBytes = encodeBatch(payload).toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(jsonBytes) }
        return out.toByteArray()
    }

    fun decompressBatch(compressedBytes: ByteArray): VitalsBatchPayload? = runCatching {
        val json = GZIPInputStream(ByteArrayInputStream(compressedBytes))
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        decodeBatch(json)
    }.getOrNull()

    fun encodeAck(ack: VitalsAckPayload): String = ackAdapter.toJson(ack)

    fun decodeAck(json: String): VitalsAckPayload? = runCatching {
        ackAdapter.fromJson(json)
    }.getOrNull()

    fun isPhysiologicallyValid(reading: VitalReadingPayload): Boolean {
        if (reading.timestampEpochMs <= 0L) return false
        return when (reading.metricType) {
            VitalMetricType.VO2_MAX -> reading.primaryValue in 10.0..100.0
            VitalMetricType.RESPIRATORY_RATE -> reading.primaryValue in 4.0..60.0
            VitalMetricType.BLOOD_PRESSURE -> {
                val dia = reading.secondaryValue ?: return false
                reading.primaryValue in 50.0..260.0 &&
                    dia in 30.0..180.0 &&
                    reading.primaryValue > dia
            }
            VitalMetricType.OXYGEN_SATURATION -> reading.primaryValue in 50.0..100.0
            VitalMetricType.SKIN_TEMPERATURE -> {
                val deltaValid = reading.primaryValue in -10.0..10.0
                val baselineValid = reading.secondaryValue?.let { it in 25.0..43.0 } ?: true
                deltaValid && baselineValid
            }
            VitalMetricType.HRV_RMSSD -> reading.primaryValue in 1.0..500.0
        }
    }
}

object HrvRmssdCalculator {
    /**
     * Computes genuine Root Mean Square of Successive Differences (RMSSD) in ms
     * from hardware inter-beat peak timestamps (nanoseconds).
     * Filters non-physiological RR intervals outside 300ms..2000ms (30-200 BPM).
     */
    fun computeRmssdMs(beatTimestampsNs: List<Long>): Double? {
        if (beatTimestampsNs.size < 9) return null
        val sorted = beatTimestampsNs.sorted()
        val rrIntervalsMs = mutableListOf<Double>()
        for (i in 1 until sorted.size) {
            val deltaMs = (sorted[i] - sorted[i - 1]) / 1_000_000.0
            if (deltaMs in 300.0..2000.0) {
                rrIntervalsMs += deltaMs
            }
        }
        if (rrIntervalsMs.size < 8) return null

        var sumSquaredDiffs = 0.0
        var count = 0
        for (i in 1 until rrIntervalsMs.size) {
            val diff = rrIntervalsMs[i] - rrIntervalsMs[i - 1]
            sumSquaredDiffs += diff * diff
            count++
        }
        if (count == 0) return null
        val rmssd = sqrt(sumSquaredDiffs / count)
        return (rmssd * 10.0).roundToLong() / 10.0
    }
}
