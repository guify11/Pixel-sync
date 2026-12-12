package com.example.shared

import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlin.math.roundToLong

@JsonClass(generateAdapter = true)
data class HeartRateSamplePayload(
    val timestampEpochMs: Long,
    val bpm: Double,
    val accuracyStatus: Int = 3
)

@JsonClass(generateAdapter = true)
data class HeartRateBatchPayload(
    val batchId: String,
    val deviceModel: String,
    val sourceNodeId: String,
    val createdEpochMs: Long,
    val powerMode: String,
    val samples: List<HeartRateSamplePayload>
)

@JsonClass(generateAdapter = true)
data class BatchAckPayload(
    val batchId: String,
    val receivedEpochMs: Long,
    val writtenToHealthConnect: Boolean,
    val sampleCount: Int
)

data class HeartRateBatchSummary(
    val batchId: String,
    val sampleCount: Int,
    val minBpm: Long,
    val maxBpm: Long,
    val avgBpm: Long,
    val startEpochMs: Long,
    val endEpochMs: Long
)

object HeartRatePayloadCodec {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val batchAdapter = moshi.adapter(HeartRateBatchPayload::class.java)
    private val ackAdapter = moshi.adapter(BatchAckPayload::class.java)

    fun encodeBatch(payload: HeartRateBatchPayload): String = batchAdapter.toJson(payload)

    fun decodeBatch(json: String): HeartRateBatchPayload? = runCatching {
        batchAdapter.fromJson(json)
    }.getOrNull()

    fun encodeAck(ack: BatchAckPayload): String = ackAdapter.toJson(ack)

    fun decodeAck(json: String): BatchAckPayload? = runCatching {
        ackAdapter.fromJson(json)
    }.getOrNull()

    /**
     * Filters out off-body / invalid BPM readings (e.g. 0.0 when sensor has no lock)
     * and normalizes timestamps in ascending chronological order for Health Connect.
     */
    fun sanitizeSamples(samples: List<HeartRateSamplePayload>): List<HeartRateSamplePayload> {
        return samples
            .filter { sample ->
                sample.timestampEpochMs > 0L &&
                    sample.bpm in HeartRateSyncContract.MIN_VALID_BPM..HeartRateSyncContract.MAX_VALID_BPM
            }
            .sortedBy { it.timestampEpochMs }
            .distinctBy { it.timestampEpochMs }
    }

    fun summarize(batch: HeartRateBatchPayload): HeartRateBatchSummary? {
        val valid = sanitizeSamples(batch.samples)
        if (valid.isEmpty()) return null
        val bpms = valid.map { it.bpm.roundToLong().coerceIn(1L, 300L) }
        val start = valid.first().timestampEpochMs
        val rawEnd = valid.last().timestampEpochMs
        // Health Connect HeartRateRecord requires endTime strictly after startTime
        val end = if (rawEnd <= start) start + 1L else rawEnd
        return HeartRateBatchSummary(
            batchId = batch.batchId,
            sampleCount = valid.size,
            minBpm = bpms.min(),
            maxBpm = bpms.max(),
            avgBpm = bpms.average().roundToLong(),
            startEpochMs = start,
            endEpochMs = end
        )
    }
}
