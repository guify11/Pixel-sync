package com.example.health

import android.content.Context
import android.os.RemoteException
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.example.shared.HeartRateBatchPayload
import com.example.shared.HeartRatePayloadCodec
import com.example.shared.HeartRateSyncContract
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong

sealed class HealthConnectWriteOutcome {
    data class Success(val sampleCount: Int, val recordId: String?) : HealthConnectWriteOutcome()
    data object SdkUnavailable : HealthConnectWriteOutcome()
    data object PermissionsMissing : HealthConnectWriteOutcome()
    data object EmptyPayload : HealthConnectWriteOutcome()
    data class Failure(val reason: String) : HealthConnectWriteOutcome()
}

data class HealthConnectRecordItem(
    val id: String,
    val startTimeEpochMs: Long,
    val endTimeEpochMs: Long,
    val originPackage: String,
    val deviceModel: String?,
    val sampleCount: Int,
    val avgBpm: Long,
    val minBpm: Long,
    val maxBpm: Long
)

data class HealthConnectSnapshot(
    val sdkStatus: Int,
    val permissionsGranted: Boolean,
    val records: List<HealthConnectRecordItem> = emptyList(),
    val aggregateAvgBpm: Long? = null,
    val aggregateMinBpm: Long? = null,
    val aggregateMaxBpm: Long? = null,
    val totalMeasurements: Long = 0L,
    val errorMessage: String? = null
)

class HealthConnectRepository(private val context: Context) {

    val requiredPermissions: Set<String> = setOf(
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getWritePermission(HeartRateRecord::class)
    )

    fun getSdkStatus(): Int = HealthConnectClient.getSdkStatus(context)

    fun getClientOrNull(): HealthConnectClient? {
        return if (getSdkStatus() == HealthConnectClient.SDK_AVAILABLE) {
            HealthConnectClient.getOrCreate(context)
        } else {
            null
        }
    }

    suspend fun hasAllPermissions(): Boolean {
        val client = getClientOrNull() ?: return false
        return try {
            val granted = client.permissionController.getGrantedPermissions()
            granted.containsAll(requiredPermissions)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query Health Connect granted permissions", e)
            false
        }
    }

    /**
     * Converts a sanitized Watch heart rate batch into an idempotent Health Connect
     * HeartRateRecord using clientRecordId = "pulsebridge_<batchId>" so retries
     * never create duplicate entries for third-party readers.
     */
    suspend fun writeHeartRateBatch(batch: HeartRateBatchPayload): HealthConnectWriteOutcome {
        val client = getClientOrNull() ?: return HealthConnectWriteOutcome.SdkUnavailable
        if (!hasAllPermissions()) return HealthConnectWriteOutcome.PermissionsMissing

        val sanitized = HeartRatePayloadCodec.sanitizeSamples(batch.samples)
        val summary = HeartRatePayloadCodec.summarize(batch)
            ?: return HealthConnectWriteOutcome.EmptyPayload

        val startInstant = Instant.ofEpochMilli(summary.startEpochMs)
        val endInstant = Instant.ofEpochMilli(summary.endEpochMs)
        val zoneRules = ZoneOffset.systemDefault().rules

        val hcSamples = sanitized.map { sample ->
            HeartRateRecord.Sample(
                time = Instant.ofEpochMilli(sample.timestampEpochMs),
                beatsPerMinute = sample.bpm.roundToLong().coerceIn(1L, 300L)
            )
        }

        val record = HeartRateRecord(
            startTime = startInstant,
            startZoneOffset = zoneRules.getOffset(startInstant),
            endTime = endInstant,
            endZoneOffset = zoneRules.getOffset(endInstant),
            samples = hcSamples,
            metadata = Metadata.autoRecorded(
                device = Device(
                    type = Device.TYPE_WATCH,
                    manufacturer = HeartRateSyncContract.DEVICE_MANUFACTURER_GOOGLE,
                    model = batch.deviceModel
                ),
                clientRecordId = "pulsebridge_${batch.batchId}",
                clientRecordVersion = 1L
            )
        )

        return try {
            val response = client.insertRecords(listOf(record))
            val insertedId = response.recordIdsList.firstOrNull()
            Log.i(TAG, "Inserted HeartRateRecord ($insertedId) with ${hcSamples.size} samples")
            HealthConnectWriteOutcome.Success(
                sampleCount = hcSamples.size,
                recordId = insertedId
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing Health Connect write permission", e)
            HealthConnectWriteOutcome.PermissionsMissing
        } catch (e: IOException) {
            Log.e(TAG, "Health Connect IO failure writing HeartRateRecord", e)
            HealthConnectWriteOutcome.Failure(e.message ?: "Disk I/O error")
        } catch (e: RemoteException) {
            Log.e(TAG, "Health Connect IPC failure writing HeartRateRecord", e)
            HealthConnectWriteOutcome.Failure(e.message ?: "IPC failure")
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Health Connect invalid state writing HeartRateRecord", e)
            HealthConnectWriteOutcome.Failure(e.message ?: "Invalid Health Connect state")
        }
    }

    /**
     * Reads back HeartRateRecords directly from Health Connect so users can verify
     * third-party apps can discover and read the Pixel Watch 2 heart rate data.
     */
    suspend fun readRecentSnapshot(hoursBack: Long = 24L): HealthConnectSnapshot {
        val status = getSdkStatus()
        if (status != HealthConnectClient.SDK_AVAILABLE) {
            return HealthConnectSnapshot(sdkStatus = status, permissionsGranted = false)
        }

        val client = getClientOrNull()
            ?: return HealthConnectSnapshot(sdkStatus = status, permissionsGranted = false)

        val granted = hasAllPermissions()
        if (!granted) {
            return HealthConnectSnapshot(sdkStatus = status, permissionsGranted = false)
        }

        return try {
            val end = Instant.now()
            val start = end.minus(hoursBack, ChronoUnit.HOURS)
            val filter = TimeRangeFilter.between(start, end)

            val recordsResponse = client.readRecords(
                ReadRecordsRequest(
                    recordType = HeartRateRecord::class,
                    timeRangeFilter = filter
                )
            )

            val aggregateResponse = client.aggregate(
                AggregateRequest(
                    metrics = setOf(
                        HeartRateRecord.BPM_AVG,
                        HeartRateRecord.BPM_MIN,
                        HeartRateRecord.BPM_MAX,
                        HeartRateRecord.MEASUREMENTS_COUNT
                    ),
                    timeRangeFilter = filter
                )
            )

            val mapped = recordsResponse.records
                .sortedByDescending { it.endTime }
                .map { record ->
                    val bpms = record.samples.map { it.beatsPerMinute }
                    HealthConnectRecordItem(
                        id = record.metadata.id,
                        startTimeEpochMs = record.startTime.toEpochMilli(),
                        endTimeEpochMs = record.endTime.toEpochMilli(),
                        originPackage = record.metadata.dataOrigin.packageName,
                        deviceModel = record.metadata.device?.model,
                        sampleCount = record.samples.size,
                        avgBpm = if (bpms.isNotEmpty()) bpms.average().roundToLong() else 0L,
                        minBpm = bpms.minOrNull() ?: 0L,
                        maxBpm = bpms.maxOrNull() ?: 0L
                    )
                }

            HealthConnectSnapshot(
                sdkStatus = status,
                permissionsGranted = true,
                records = mapped,
                aggregateAvgBpm = aggregateResponse[HeartRateRecord.BPM_AVG],
                aggregateMinBpm = aggregateResponse[HeartRateRecord.BPM_MIN],
                aggregateMaxBpm = aggregateResponse[HeartRateRecord.BPM_MAX],
                totalMeasurements = aggregateResponse[HeartRateRecord.MEASUREMENTS_COUNT] ?: 0L
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error reading Health Connect snapshot", e)
            HealthConnectSnapshot(
                sdkStatus = status,
                permissionsGranted = granted,
                errorMessage = e.message ?: "Failed to read Health Connect"
            )
        }
    }

    companion object {
        private const val TAG = "HealthConnectRepo"
    }
}
