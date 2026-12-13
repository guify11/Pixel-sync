package com.example.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VitalsPayloadCodecTest {

    @Test
    fun gzipRoundTripPreservesAllSixVitalTypes() {
        val now = 1_765_000_000_000L
        val readings = listOf(
            VitalReadingPayload("v1", VitalMetricType.VO2_MAX, now, primaryValue = 48.5),
            VitalReadingPayload("v2", VitalMetricType.RESPIRATORY_RATE, now, primaryValue = 15.2),
            VitalReadingPayload("v3", VitalMetricType.BLOOD_PRESSURE, now, primaryValue = 118.0, secondaryValue = 76.0),
            VitalReadingPayload("v4", VitalMetricType.OXYGEN_SATURATION, now, primaryValue = 98.0),
            VitalReadingPayload(
                "v5",
                VitalMetricType.SKIN_TEMPERATURE,
                now - 60_000L,
                endTimestampEpochMs = now,
                primaryValue = 0.45,
                secondaryValue = 33.6
            ),
            VitalReadingPayload("v6", VitalMetricType.HRV_RMSSD, now, primaryValue = 42.3)
        )
        val batch = VitalsBatchPayload(
            batchId = "vitals-batch-1",
            deviceModel = HeartRateSyncContract.DEVICE_MODEL_PIXEL_WATCH_2,
            sourceNodeId = "watch-node-1",
            createdEpochMs = now,
            readings = readings
        )

        val compressed = VitalsPayloadCodec.compressBatch(batch)
        val decoded = VitalsPayloadCodec.decompressBatch(compressed)

        assertNotNull(decoded)
        assertEquals(batch.batchId, decoded?.batchId)
        assertEquals(6, decoded?.readings?.size)
        decoded?.readings?.forEach {
            assertTrue("Expected ${it.metricType} to be valid", VitalsPayloadCodec.isPhysiologicallyValid(it))
        }
    }

    @Test
    fun physiologicalValidationRejectsInvalidVitals() {
        val now = 1_765_000_000_000L
        assertFalse(
            VitalsPayloadCodec.isPhysiologicallyValid(
                VitalReadingPayload("bad-bp", VitalMetricType.BLOOD_PRESSURE, now, primaryValue = 80.0, secondaryValue = 95.0)
            )
        )
        assertFalse(
            VitalsPayloadCodec.isPhysiologicallyValid(
                VitalReadingPayload("bad-bp-missing-dia", VitalMetricType.BLOOD_PRESSURE, now, primaryValue = 120.0)
            )
        )
        assertFalse(
            VitalsPayloadCodec.isPhysiologicallyValid(
                VitalReadingPayload("bad-spo2", VitalMetricType.OXYGEN_SATURATION, now, primaryValue = 104.0)
            )
        )
        assertFalse(
            VitalsPayloadCodec.isPhysiologicallyValid(
                VitalReadingPayload("bad-vo2", VitalMetricType.VO2_MAX, now, primaryValue = 4.0)
            )
        )
        assertFalse(
            VitalsPayloadCodec.isPhysiologicallyValid(
                VitalReadingPayload("bad-resp", VitalMetricType.RESPIRATORY_RATE, now, primaryValue = 90.0)
            )
        )
        assertFalse(
            VitalsPayloadCodec.isPhysiologicallyValid(
                VitalReadingPayload("bad-temp", VitalMetricType.SKIN_TEMPERATURE, now, primaryValue = 15.0, secondaryValue = 33.5)
            )
        )
    }

    @Test
    fun hrvRmssdCalculatorComputesExpectedMsFromBeatTimestamps() {
        // Successive RR intervals alternating 800ms and 840ms -> successive diffs = +/-40ms -> RMSSD = 40.0ms
        val baseNs = 1_000_000_000_000L
        val rrMs = listOf(800L, 840L, 800L, 840L, 800L, 840L, 800L, 840L, 800L, 840L)
        val timestampsNs = mutableListOf(baseNs)
        var acc = baseNs
        for (interval in rrMs) {
            acc += interval * 1_000_000L
            timestampsNs += acc
        }

        val rmssd = HrvRmssdCalculator.computeRmssdMs(timestampsNs)
        assertEquals(40.0, rmssd ?: -1.0, 0.05)

        // Too few beats returns null
        assertNull(HrvRmssdCalculator.computeRmssdMs(timestampsNs.take(5)))
    }
}
