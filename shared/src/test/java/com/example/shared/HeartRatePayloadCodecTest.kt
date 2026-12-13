package com.example.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeartRatePayloadCodecTest {

    @Test
    fun `encode and decode batch roundtrip preserves samples`() {
        val batch = HeartRateBatchPayload(
            batchId = "batch-001",
            deviceModel = HeartRateSyncContract.DEVICE_MODEL_PIXEL_WATCH_2,
            sourceNodeId = "watch-node-1",
            createdEpochMs = 1_700_000_000_000L,
            powerMode = HeartRateSyncContract.POWER_MODE_PASSIVE_MCU_BATCH,
            samples = listOf(
                HeartRateSamplePayload(1_700_000_001_000L, 68.4, 3),
                HeartRateSamplePayload(1_700_000_002_000L, 72.1, 3)
            )
        )

        val json = HeartRatePayloadCodec.encodeBatch(batch)
        val decoded = HeartRatePayloadCodec.decodeBatch(json)
        assertNotNull(decoded)
        assertEquals("batch-001", decoded?.batchId)
        assertEquals(2, decoded?.samples?.size)
    }

    @Test
    fun `gzip compress and decompress roundtrip shrinks large payloads`() {
        val samples = List(2_000) { idx ->
            HeartRateSamplePayload(
                timestampEpochMs = 1_700_000_000_000L + (idx * 15_000L),
                bpm = 62.0 + (idx % 25),
                accuracyStatus = 3
            )
        }
        val batch = HeartRateBatchPayload(
            batchId = "gzip-2000",
            deviceModel = HeartRateSyncContract.DEVICE_MODEL_PIXEL_WATCH_2,
            sourceNodeId = "watch-node-1",
            createdEpochMs = 1_700_000_000_000L,
            powerMode = HeartRateSyncContract.POWER_MODE_PASSIVE_MCU_BATCH,
            samples = samples
        )

        val rawJsonBytes = HeartRatePayloadCodec.encodeBatch(batch).toByteArray(Charsets.UTF_8)
        val compressed = HeartRatePayloadCodec.compressBatch(batch)
        assertTrue(compressed.size < rawJsonBytes.size / 4)

        val decoded = HeartRatePayloadCodec.decompressBatch(compressed)
        assertNotNull(decoded)
        assertEquals(2_000, decoded?.samples?.size)
        assertEquals("gzip-2000", decoded?.batchId)
    }

    @Test
    fun `downsampleByInterval collapses dense sub-second readings into 15s buckets`() {
        // Simulate 60 seconds at 4 Hz (240 samples) -> should collapse to 4 buckets (15s each)
        val denseSamples = List(240) { idx ->
            HeartRateSamplePayload(
                timestampEpochMs = 1_700_000_010_000L + (idx * 250L),
                bpm = 70.0 + (idx % 4),
                accuracyStatus = 3
            )
        }

        val bucketed = HeartRatePayloadCodec.downsampleByInterval(
            samples = denseSamples,
            bucketIntervalMs = HeartRateSyncContract.ECO_SAMPLE_BUCKET_MS
        )

        assertTrue(bucketed.size in 4..5)
        assertTrue(bucketed.all { it.bpm in 70.0..73.0 })
    }

    @Test
    fun `sanitizeSamples filters off-body zero readings and sorts ascending`() {
        val samples = listOf(
            HeartRateSamplePayload(2000L, 78.0, 3),
            HeartRateSamplePayload(1000L, 0.0, 0),
            HeartRateSamplePayload(1500L, 64.0, 2),
            HeartRateSamplePayload(2500L, 310.0, 1)
        )

        val sanitized = HeartRatePayloadCodec.sanitizeSamples(samples)
        assertEquals(2, sanitized.size)
        assertEquals(1500L, sanitized[0].timestampEpochMs)
        assertEquals(2000L, sanitized[1].timestampEpochMs)
    }

    @Test
    fun `summarize ensures endTime strictly after startTime for single sample`() {
        val batch = HeartRateBatchPayload(
            batchId = "single",
            deviceModel = HeartRateSyncContract.DEVICE_MODEL_PIXEL_WATCH_2,
            sourceNodeId = "node",
            createdEpochMs = 5000L,
            powerMode = HeartRateSyncContract.POWER_MODE_MANUAL_FLUSH,
            samples = listOf(HeartRateSamplePayload(4000L, 71.6, 3))
        )

        val summary = HeartRatePayloadCodec.summarize(batch)
        assertNotNull(summary)
        assertEquals(4000L, summary!!.startEpochMs)
        assertEquals(4001L, summary.endEpochMs)
        assertEquals(72L, summary.avgBpm)
    }

    @Test
    fun `summarize returns null when all samples are invalid`() {
        val batch = HeartRateBatchPayload(
            batchId = "empty",
            deviceModel = HeartRateSyncContract.DEVICE_MODEL_PIXEL_WATCH_2,
            sourceNodeId = "node",
            createdEpochMs = 5000L,
            powerMode = HeartRateSyncContract.POWER_MODE_PASSIVE_MCU_BATCH,
            samples = listOf(HeartRateSamplePayload(4000L, 0.0, 0))
        )

        assertNull(HeartRatePayloadCodec.summarize(batch))
    }
}
