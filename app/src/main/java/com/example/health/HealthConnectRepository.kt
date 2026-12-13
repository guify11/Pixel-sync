package com.example.health

import android.content.Context
import android.os.RemoteException
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Pressure
import androidx.health.connect.client.units.Temperature
import androidx.health.connect.client.units.TemperatureDelta
import com.example.shared.HeartRateBatchPayload
import com.example.shared.HeartRatePayloadCodec
import com.example.shared.HeartRateSyncContract
import com.example.shared.VitalMetricType
import com.example.shared.VitalReadingPayload
import com.example.shared.VitalsPayloadCodec
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong
import kotlin.reflect.KClass

sealed class HealthConnectWriteOutcome {
    data class Success(val sampleCount: Int, val recordId: String?) : HealthConnectWriteOutcome()
    data object SdkUnavailable : HealthConnectWriteOutcome()
    data object PermissionsMissing : HealthConnectWriteOutcome()
    data object FeatureUnsupported : HealthConnectWriteOutcome()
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

data class HealthConnectVitalItem(
    val id: String,
    val metricType: VitalMetricType,
    val timestampEpochMs: Long,
    val primaryValue: Double,
    val secondaryValue: Double?,
    val originPackage: String,
    val deviceModel: String?
)

data class HealthConnectSnapshot(
    val sdkStatus: Int,
    val permissionsGranted: Boolean,
    val allVitalsPermissionsGranted: Boolean = false,
    val grantedPermissions: Set<String> = emptySet(),
    val skinTemperatureSupported: Boolean = false,
    val records: List<HealthConnectRecordItem> = emptyList(),
    val vitalRecords: List<HealthConnectVitalItem> = emptyList(),
    val aggregateAvgBpm: Long? = null,
    val aggregateMinBpm: Long? = null,
    val aggregateMaxBpm: Long? = null,
    val totalMeasurements: Long = 0L,
    val errorMessage: String? = null
)

class HealthConnectRepository(private val context: Context) {

    val heartRatePermissions: Set<String> = setOf(
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getWritePermission(HeartRateRecord::class)
    )

    val extendedVitalsPermissions: Set<String> = setOf(
        HealthPermission.getReadPermission(Vo2MaxRecord::class),
        HealthPermission.getWritePermission(Vo2MaxRecord::class),
        HealthPermission.getReadPermission(RespiratoryRateRecord::class),
        HealthPermission.getWritePermission(RespiratoryRateRecord::class),
        HealthPermission.getReadPermission(BloodPressureRecord::class),
        HealthPermission.getWritePermission(BloodPressureRecord::class),
        HealthPermission.getReadPermission(OxygenSaturationRecord::class),
        HealthPermission.getWritePermission(OxygenSaturationRecord::class),
        HealthPermission.getReadPermission(SkinTemperatureRecord::class),
        HealthPermission.getWritePermission(SkinTemperatureRecord::class),
        HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
        HealthPermission.getWritePermission(HeartRateVariabilityRmssdRecord::class)
    )

    val requiredPermissions: Set<String> = heartRatePermissions + extendedVitalsPermissions

    fun getSdkStatus(): Int = HealthConnectClient.getSdkStatus(context)

    fun getClientOrNull(): HealthConnectClient? {
        return if (getSdkStatus() == HealthConnectClient.SDK_AVAILABLE) {
            HealthConnectClient.getOrCreate(context)
        } else {
            null
        }
    }

    suspend fun getGrantedPermissions(): Set<String> {
        val client = getClientOrNull() ?: return emptySet()
        return try {
            client.permissionController.getGrantedPermissions()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query Health Connect granted permissions", e)
            emptySet()
        }
    }

    suspend fun hasHeartRatePermissions(): Boolean {
        return getGrantedPermissions().containsAll(heartRatePermissions)
    }

    suspend fun hasAllPermissions(): Boolean {
        return getGrantedPermissions().containsAll(requiredPermissions)
    }

    private fun recordClassFor(metricType: VitalMetricType): KClass<out Record> = when (metricType) {
        VitalMetricType.VO2_MAX -> Vo2MaxRecord::class
        VitalMetricType.RESPIRATORY_RATE -> RespiratoryRateRecord::class
        VitalMetricType.BLOOD_PRESSURE -> BloodPressureRecord::class
        VitalMetricType.OXYGEN_SATURATION -> OxygenSaturationRecord::class
        VitalMetricType.SKIN_TEMPERATURE -> SkinTemperatureRecord::class
        VitalMetricType.HRV_RMSSD -> HeartRateVariabilityRmssdRecord::class
    }

    suspend fun writeHeartRateBatch(batch: HeartRateBatchPayload): HealthConnectWriteOutcome {
        val client = getClientOrNull() ?: return HealthConnectWriteOutcome.SdkUnavailable
        if (!hasHeartRatePermissions()) return HealthConnectWriteOutcome.PermissionsMissing

        val sanitized = HeartRatePayloadCodec.sanitizeSamples(batch.samples)
        if (sanitized.isEmpty()) return HealthConnectWriteOutcome.EmptyPayload

        val zoneRules = ZoneOffset.systemDefault().rules
        val records = sanitized
            .chunked(HeartRateSyncContract.MAX_SAMPLES_PER_HC_RECORD)
            .mapIndexed { chunkIndex, slice ->
                val startInstant = Instant.ofEpochMilli(slice.first().timestampEpochMs)
                val rawEnd = slice.last().timestampEpochMs
                val endInstant = Instant.ofEpochMilli(
                    if (rawEnd <= slice.first().timestampEpochMs) {
                        slice.first().timestampEpochMs + 1L
                    } else {
                        rawEnd
                    }
                )
                HeartRateRecord(
                    startTime = startInstant,
                    startZoneOffset = zoneRules.getOffset(startInstant),
                    endTime = endInstant,
                    endZoneOffset = zoneRules.getOffset(endInstant),
                    samples = slice.map { sample ->
                        HeartRateRecord.Sample(
                            time = Instant.ofEpochMilli(sample.timestampEpochMs),
                            beatsPerMinute = sample.bpm.roundToLong().coerceIn(1L, 300L)
                        )
                    },
                    metadata = Metadata.autoRecorded(
                        device = Device(
                            type = Device.TYPE_WATCH,
                            manufacturer = HeartRateSyncContract.DEVICE_MANUFACTURER_GOOGLE,
                            model = batch.deviceModel
                        ),
                        clientRecordId = "pulsebridge_${batch.batchId}_$chunkIndex",
                        clientRecordVersion = 1L
                    )
                )
            }

        return insertRecordsSafely(client, records, sanitized.size)
    }

    /**
     * Writes an extended vital reading (VO2 Max, Respiratory Rate, Blood Pressure,
     * SpO2, Skin Temperature, or HRV RMSSD) to Health Connect with idempotent
     * clientRecordId and authentic Watch/Manual metadata.
     */
    suspend fun writeVitalReading(
        reading: VitalReadingPayload,
        deviceModel: String = HeartRateSyncContract.DEVICE_MODEL_PIXEL_WATCH_2
    ): HealthConnectWriteOutcome {
        val client = getClientOrNull() ?: return HealthConnectWriteOutcome.SdkUnavailable
        if (!VitalsPayloadCodec.isPhysiologicallyValid(reading)) {
            return HealthConnectWriteOutcome.EmptyPayload
        }

        val granted = getGrantedPermissions()
        val writePerm = HealthPermission.getWritePermission(recordClassFor(reading.metricType))
        if (!granted.contains(writePerm)) {
            return HealthConnectWriteOutcome.PermissionsMissing
        }

        if (reading.metricType == VitalMetricType.SKIN_TEMPERATURE) {
            val featureStatus = client.features.getFeatureStatus(
                HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE
            )
            if (featureStatus != HealthConnectFeatures.FEATURE_STATUS_AVAILABLE) {
                return HealthConnectWriteOutcome.FeatureUnsupported
            }
        }

        val zoneRules = ZoneOffset.systemDefault().rules
        val instant = Instant.ofEpochMilli(reading.timestampEpochMs)
        val offset = zoneRules.getOffset(instant)

        val clientId = "pulsebridge_vital_${reading.readingId}"
        val metadata = if (reading.sourceLabel == "WATCH_SENSOR") {
            Metadata.autoRecorded(
                device = Device(
                    type = Device.TYPE_WATCH,
                    manufacturer = HeartRateSyncContract.DEVICE_MANUFACTURER_GOOGLE,
                    model = deviceModel
                ),
                clientRecordId = clientId,
                clientRecordVersion = 1L
            )
        } else {
            Metadata.manualEntry(
                clientRecordId = clientId,
                clientRecordVersion = 1L
            )
        }

        val record: Record = when (reading.metricType) {
            VitalMetricType.VO2_MAX -> Vo2MaxRecord(
                time = instant,
                zoneOffset = offset,
                metadata = metadata,
                vo2MillilitersPerMinuteKilogram = reading.primaryValue,
                measurementMethod = Vo2MaxRecord.MEASUREMENT_METHOD_OTHER
            )

            VitalMetricType.RESPIRATORY_RATE -> RespiratoryRateRecord(
                time = instant,
                zoneOffset = offset,
                rate = reading.primaryValue,
                metadata = metadata
            )

            VitalMetricType.BLOOD_PRESSURE -> {
                val dia = reading.secondaryValue ?: return HealthConnectWriteOutcome.EmptyPayload
                BloodPressureRecord(
                    time = instant,
                    zoneOffset = offset,
                    metadata = metadata,
                    systolic = Pressure.millimetersOfMercury(reading.primaryValue),
                    diastolic = Pressure.millimetersOfMercury(dia),
                    bodyPosition = BloodPressureRecord.BODY_POSITION_SITTING_DOWN,
                    measurementLocation = BloodPressureRecord.MEASUREMENT_LOCATION_LEFT_WRIST
                )
            }

            VitalMetricType.OXYGEN_SATURATION -> OxygenSaturationRecord(
                time = instant,
                zoneOffset = offset,
                percentage = Percentage(reading.primaryValue),
                metadata = metadata
            )

            VitalMetricType.SKIN_TEMPERATURE -> {
                val endEpoch = reading.endTimestampEpochMs
                    ?.takeIf { it > reading.timestampEpochMs }
                    ?: (reading.timestampEpochMs + 60_000L)
                val endInstant = Instant.ofEpochMilli(endEpoch)
                SkinTemperatureRecord(
                    startTime = instant,
                    startZoneOffset = offset,
                    endTime = endInstant,
                    endZoneOffset = zoneRules.getOffset(endInstant),
                    metadata = metadata,
                    deltas = listOf(
                        SkinTemperatureRecord.Delta(
                            time = endInstant,
                            delta = TemperatureDelta.celsius(reading.primaryValue)
                        )
                    ),
                    baseline = reading.secondaryValue?.let { Temperature.celsius(it) },
                    measurementLocation = SkinTemperatureRecord.MEASUREMENT_LOCATION_WRIST
                )
            }

            VitalMetricType.HRV_RMSSD -> HeartRateVariabilityRmssdRecord(
                time = instant,
                zoneOffset = offset,
                heartRateVariabilityMillis = reading.primaryValue,
                metadata = metadata
            )
        }

        return insertRecordsSafely(client, listOf(record), 1)
    }

    private suspend fun insertRecordsSafely(
        client: HealthConnectClient,
        records: List<Record>,
        count: Int
    ): HealthConnectWriteOutcome {
        return try {
            val response = client.insertRecords(records)
            val insertedId = response.recordIdsList.firstOrNull()
            Log.i(TAG, "Inserted ${records.size} Health Connect record(s) ($insertedId)")
            HealthConnectWriteOutcome.Success(
                sampleCount = count,
                recordId = insertedId
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing Health Connect write permission", e)
            HealthConnectWriteOutcome.PermissionsMissing
        } catch (e: UnsupportedOperationException) {
            Log.w(TAG, "Unsupported Health Connect feature on device", e)
            HealthConnectWriteOutcome.FeatureUnsupported
        } catch (e: IOException) {
            Log.e(TAG, "Health Connect IO failure", e)
            HealthConnectWriteOutcome.Failure(e.message ?: "Disk I/O error")
        } catch (e: RemoteException) {
            Log.e(TAG, "Health Connect IPC failure", e)
            HealthConnectWriteOutcome.Failure(e.message ?: "IPC failure")
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Health Connect invalid state", e)
            HealthConnectWriteOutcome.Failure(e.message ?: "Invalid Health Connect state")
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Health Connect validation error", e)
            HealthConnectWriteOutcome.Failure(e.message ?: "Record out of range")
        }
    }

    /**
     * Reads back HeartRateRecords and all granted extended vitals directly from
     * Health Connect so users can inspect what third-party apps can consume.
     */
    suspend fun readRecentSnapshot(hoursBack: Long = 24L): HealthConnectSnapshot {
        val status = getSdkStatus()
        if (status != HealthConnectClient.SDK_AVAILABLE) {
            return HealthConnectSnapshot(sdkStatus = status, permissionsGranted = false)
        }

        val client = getClientOrNull()
            ?: return HealthConnectSnapshot(sdkStatus = status, permissionsGranted = false)

        val granted = getGrantedPermissions()
        val hrGranted = granted.containsAll(heartRatePermissions)
        val allGranted = granted.containsAll(requiredPermissions)
        val skinTempSupported = runCatching {
            client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE) ==
                HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        }.getOrDefault(false)

        val end = Instant.now()
        val start = end.minus(hoursBack, ChronoUnit.HOURS)
        val filter = TimeRangeFilter.between(start, end)

        return try {
            var mappedHrRecords = emptyList<HealthConnectRecordItem>()
            var avgBpm: Long? = null
            var minBpm: Long? = null
            var maxBpm: Long? = null
            var measurementsCount = 0L

            if (hrGranted) {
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
                mappedHrRecords = recordsResponse.records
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
                avgBpm = aggregateResponse[HeartRateRecord.BPM_AVG]
                minBpm = aggregateResponse[HeartRateRecord.BPM_MIN]
                maxBpm = aggregateResponse[HeartRateRecord.BPM_MAX]
                measurementsCount = aggregateResponse[HeartRateRecord.MEASUREMENTS_COUNT] ?: 0L
            }

            val vitals = readGrantedVitals(client, filter, granted, skinTempSupported)

            HealthConnectSnapshot(
                sdkStatus = status,
                permissionsGranted = hrGranted,
                allVitalsPermissionsGranted = allGranted,
                grantedPermissions = granted,
                skinTemperatureSupported = skinTempSupported,
                records = mappedHrRecords,
                vitalRecords = vitals,
                aggregateAvgBpm = avgBpm,
                aggregateMinBpm = minBpm,
                aggregateMaxBpm = maxBpm,
                totalMeasurements = measurementsCount
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error reading Health Connect snapshot", e)
            HealthConnectSnapshot(
                sdkStatus = status,
                permissionsGranted = hrGranted,
                allVitalsPermissionsGranted = allGranted,
                grantedPermissions = granted,
                skinTemperatureSupported = skinTempSupported,
                errorMessage = e.message ?: "Failed to read Health Connect"
            )
        }
    }

    private suspend fun readGrantedVitals(
        client: HealthConnectClient,
        filter: TimeRangeFilter,
        granted: Set<String>,
        skinTempSupported: Boolean
    ): List<HealthConnectVitalItem> {
        val items = mutableListOf<HealthConnectVitalItem>()

        if (granted.contains(HealthPermission.getReadPermission(Vo2MaxRecord::class))) {
            runCatching {
                client.readRecords(ReadRecordsRequest(Vo2MaxRecord::class, filter)).records
            }.getOrNull()?.forEach { rec ->
                items += HealthConnectVitalItem(
                    id = rec.metadata.id,
                    metricType = VitalMetricType.VO2_MAX,
                    timestampEpochMs = rec.time.toEpochMilli(),
                    primaryValue = rec.vo2MillilitersPerMinuteKilogram,
                    secondaryValue = null,
                    originPackage = rec.metadata.dataOrigin.packageName,
                    deviceModel = rec.metadata.device?.model
                )
            }
        }

        if (granted.contains(HealthPermission.getReadPermission(RespiratoryRateRecord::class))) {
            runCatching {
                client.readRecords(ReadRecordsRequest(RespiratoryRateRecord::class, filter)).records
            }.getOrNull()?.forEach { rec ->
                items += HealthConnectVitalItem(
                    id = rec.metadata.id,
                    metricType = VitalMetricType.RESPIRATORY_RATE,
                    timestampEpochMs = rec.time.toEpochMilli(),
                    primaryValue = rec.rate,
                    secondaryValue = null,
                    originPackage = rec.metadata.dataOrigin.packageName,
                    deviceModel = rec.metadata.device?.model
                )
            }
        }

        if (granted.contains(HealthPermission.getReadPermission(BloodPressureRecord::class))) {
            runCatching {
                client.readRecords(ReadRecordsRequest(BloodPressureRecord::class, filter)).records
            }.getOrNull()?.forEach { rec ->
                items += HealthConnectVitalItem(
                    id = rec.metadata.id,
                    metricType = VitalMetricType.BLOOD_PRESSURE,
                    timestampEpochMs = rec.time.toEpochMilli(),
                    primaryValue = rec.systolic.inMillimetersOfMercury,
                    secondaryValue = rec.diastolic.inMillimetersOfMercury,
                    originPackage = rec.metadata.dataOrigin.packageName,
                    deviceModel = rec.metadata.device?.model
                )
            }
        }

        if (granted.contains(HealthPermission.getReadPermission(OxygenSaturationRecord::class))) {
            runCatching {
                client.readRecords(ReadRecordsRequest(OxygenSaturationRecord::class, filter)).records
            }.getOrNull()?.forEach { rec ->
                items += HealthConnectVitalItem(
                    id = rec.metadata.id,
                    metricType = VitalMetricType.OXYGEN_SATURATION,
                    timestampEpochMs = rec.time.toEpochMilli(),
                    primaryValue = rec.percentage.value,
                    secondaryValue = null,
                    originPackage = rec.metadata.dataOrigin.packageName,
                    deviceModel = rec.metadata.device?.model
                )
            }
        }

        if (skinTempSupported && granted.contains(HealthPermission.getReadPermission(SkinTemperatureRecord::class))) {
            runCatching {
                client.readRecords(ReadRecordsRequest(SkinTemperatureRecord::class, filter)).records
            }.getOrNull()?.forEach { rec ->
                val latestDelta = rec.deltas.lastOrNull()?.delta?.inCelsius ?: 0.0
                items += HealthConnectVitalItem(
                    id = rec.metadata.id,
                    metricType = VitalMetricType.SKIN_TEMPERATURE,
                    timestampEpochMs = rec.endTime.toEpochMilli(),
                    primaryValue = latestDelta,
                    secondaryValue = rec.baseline?.inCelsius,
                    originPackage = rec.metadata.dataOrigin.packageName,
                    deviceModel = rec.metadata.device?.model
                )
            }
        }

        if (granted.contains(HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class))) {
            runCatching {
                client.readRecords(ReadRecordsRequest(HeartRateVariabilityRmssdRecord::class, filter)).records
            }.getOrNull()?.forEach { rec ->
                items += HealthConnectVitalItem(
                    id = rec.metadata.id,
                    metricType = VitalMetricType.HRV_RMSSD,
                    timestampEpochMs = rec.time.toEpochMilli(),
                    primaryValue = rec.heartRateVariabilityMillis,
                    secondaryValue = null,
                    originPackage = rec.metadata.dataOrigin.packageName,
                    deviceModel = rec.metadata.device?.model
                )
            }
        }

        return items.sortedByDescending { it.timestampEpochMs }
    }

    companion object {
        private const val TAG = "HealthConnectRepo"
    }
}
