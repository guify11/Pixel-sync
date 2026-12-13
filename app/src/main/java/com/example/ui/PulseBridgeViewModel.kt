package com.example.ui

import android.app.Application
import android.os.Build
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.HealthConnectSyncStatus
import com.example.data.PhoneHeartRateDatabase
import com.example.data.StoredSampleEntity
import com.example.data.SyncedBatchEntity
import com.example.data.SyncedVitalEntity
import com.example.health.HealthConnectRepository
import com.example.health.HealthConnectSnapshot
import com.example.health.HealthConnectWriteOutcome
import com.example.shared.VitalMetricType
import com.example.shared.VitalReadingPayload
import com.example.shared.VitalsPayloadCodec
import com.example.sync.HealthConnectWriteWorker
import com.example.sync.WatchConnectionStatus
import com.example.sync.WatchConnector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

data class PulseBridgeUiState(
    val watchStatus: WatchConnectionStatus = WatchConnectionStatus(),
    val healthConnectSnapshot: HealthConnectSnapshot = HealthConnectSnapshot(
        sdkStatus = HealthConnectClient.SDK_UNAVAILABLE,
        permissionsGranted = false
    ),
    val recentBatches: List<SyncedBatchEntity> = emptyList(),
    val recentVitals: List<SyncedVitalEntity> = emptyList(),
    val latestSamples: List<StoredSampleEntity> = emptyList(),
    val latestSample: StoredSampleEntity? = null,
    val totalWrittenSamples: Int = 0,
    val pendingBatchCount: Int = 0,
    val pendingVitalsCount: Int = 0,
    val bannerMessage: String? = null,
    val isRefreshing: Boolean = false
)

class PulseBridgeViewModel(application: Application) : AndroidViewModel(application) {

    private val context = application.applicationContext
    private val db = PhoneHeartRateDatabase.getInstance(context)
    val healthConnectRepo = HealthConnectRepository(context)
    private val watchConnector = WatchConnector(context)

    private val watchStatusFlow = MutableStateFlow(WatchConnectionStatus())
    private val hcSnapshotFlow = MutableStateFlow(
        HealthConnectSnapshot(
            sdkStatus = healthConnectRepo.getSdkStatus(),
            permissionsGranted = false
        )
    )
    private val bannerMessageFlow = MutableStateFlow<String?>(null)
    private val isRefreshingFlow = MutableStateFlow(false)

    private val roomSummaryFlow = combine(
        db.dao().observeRecentBatches(),
        db.dao().observeLatestSamples(),
        db.dao().observeLatestSample(),
        db.dao().observeTotalWrittenSamples(),
        db.dao().observePendingBatchCount()
    ) { batches, samples, latest, totalWritten, pendingBatches ->
        RoomSummary(
            recentBatches = batches,
            latestSamples = samples.reversed(),
            latestSample = latest,
            totalWrittenSamples = totalWritten,
            pendingBatchCount = pendingBatches
        )
    }

    private val vitalsSummaryFlow = combine(
        db.dao().observeRecentVitals(),
        db.dao().observePendingVitalsCount()
    ) { vitals, pendingVitals ->
        vitals to pendingVitals
    }

    val uiState: StateFlow<PulseBridgeUiState> = combine(
        watchStatusFlow,
        hcSnapshotFlow,
        roomSummaryFlow,
        vitalsSummaryFlow,
        bannerMessageFlow,
        isRefreshingFlow
    ) { values ->
        val watchStatus = values[0] as WatchConnectionStatus
        val hcSnapshot = values[1] as HealthConnectSnapshot
        val room = values[2] as RoomSummary
        @Suppress("UNCHECKED_CAST")
        val vitalsPair = values[3] as Pair<List<SyncedVitalEntity>, Int>
        val banner = values[4] as String?
        val refreshing = values[5] as Boolean

        PulseBridgeUiState(
            watchStatus = watchStatus,
            healthConnectSnapshot = hcSnapshot,
            recentBatches = room.recentBatches,
            recentVitals = vitalsPair.first,
            latestSamples = room.latestSamples,
            latestSample = room.latestSample,
            totalWrittenSamples = room.totalWrittenSamples,
            pendingBatchCount = room.pendingBatchCount,
            pendingVitalsCount = vitalsPair.second,
            bannerMessage = banner,
            isRefreshing = refreshing
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = PulseBridgeUiState()
    )

    init {
        refreshAll()
    }

    fun refreshAll() {
        viewModelScope.launch {
            isRefreshingFlow.value = true
            watchStatusFlow.value = watchConnector.checkWatchStatus()
            hcSnapshotFlow.value = healthConnectRepo.readRecentSnapshot(hoursBack = 24L)
            isRefreshingFlow.value = false
        }
    }

    fun onHealthConnectPermissionsResult(granted: Set<String>) {
        viewModelScope.launch {
            val allGranted = granted.containsAll(healthConnectRepo.requiredPermissions)
            val hrGranted = granted.containsAll(healthConnectRepo.heartRatePermissions)
            when {
                allGranted -> {
                    bannerMessageFlow.value =
                        "All Heart Rate & Extended Vitals Health Connect permissions granted."
                    HealthConnectWriteWorker.enqueue(context)
                }

                hrGranted -> {
                    bannerMessageFlow.value =
                        "Heart Rate granted; some extended vitals permissions remain ungranted."
                    HealthConnectWriteWorker.enqueue(context)
                }

                granted.isNotEmpty() -> {
                    bannerMessageFlow.value =
                        "Partial Health Connect permissions granted. Retrying queued items."
                    HealthConnectWriteWorker.enqueue(context)
                }

                else -> {
                    bannerMessageFlow.value =
                        "Health Connect Read & Write permissions are required to expose Watch data."
                }
            }
            refreshAll()
        }
    }

    fun logAndSyncVital(
        metricType: VitalMetricType,
        primaryValue: Double,
        secondaryValue: Double? = null
    ) {
        viewModelScope.launch {
            val nowMs = System.currentTimeMillis()
            val startMs = if (metricType == VitalMetricType.SKIN_TEMPERATURE) nowMs - 60_000L else nowMs
            val endMs = if (metricType == VitalMetricType.SKIN_TEMPERATURE) nowMs else null

            val reading = VitalReadingPayload(
                readingId = UUID.randomUUID().toString(),
                metricType = metricType,
                timestampEpochMs = startMs,
                endTimestampEpochMs = endMs,
                primaryValue = primaryValue,
                secondaryValue = secondaryValue,
                sourceLabel = "PHONE_MANUAL"
            )

            if (!VitalsPayloadCodec.isPhysiologicallyValid(reading)) {
                bannerMessageFlow.value =
                    "Invalid ${metricType.displayLabel} value outside physiological range."
                return@launch
            }

            val deviceModel = Build.MODEL.orEmpty().ifBlank { "Android Companion" }
            val entity = SyncedVitalEntity(
                readingId = reading.readingId,
                batchId = "manual_phone",
                deviceModel = deviceModel,
                metricType = metricType.name,
                timestampEpochMs = reading.timestampEpochMs,
                endTimestampEpochMs = reading.endTimestampEpochMs,
                primaryValue = reading.primaryValue,
                secondaryValue = reading.secondaryValue,
                sourceLabel = reading.sourceLabel,
                healthConnectStatus = HealthConnectSyncStatus.PENDING
            )
            db.dao().upsertVitals(listOf(entity))

            when (val outcome = healthConnectRepo.writeVitalReading(reading, deviceModel)) {
                is HealthConnectWriteOutcome.Success -> {
                    db.dao().updateVitalStatus(reading.readingId, HealthConnectSyncStatus.WRITTEN, null)
                    bannerMessageFlow.value = "${metricType.displayLabel} written to Health Connect."
                }

                HealthConnectWriteOutcome.PermissionsMissing -> {
                    db.dao().updateVitalStatus(
                        reading.readingId,
                        HealthConnectSyncStatus.PERMISSION_REQUIRED,
                        "Grant ${metricType.displayLabel} permission"
                    )
                    HealthConnectWriteWorker.enqueue(context)
                    bannerMessageFlow.value =
                        "Queued locally. Grant ${metricType.displayLabel} permission in Health Connect."
                }

                HealthConnectWriteOutcome.FeatureUnsupported -> {
                    db.dao().updateVitalStatus(
                        reading.readingId,
                        HealthConnectSyncStatus.FEATURE_UNSUPPORTED,
                        "Health Connect feature unsupported on this OS"
                    )
                    bannerMessageFlow.value =
                        "${metricType.displayLabel} is not supported by Health Connect on this OS build."
                }

                HealthConnectWriteOutcome.SdkUnavailable,
                HealthConnectWriteOutcome.EmptyPayload -> {
                    db.dao().updateVitalStatus(
                        reading.readingId,
                        HealthConnectSyncStatus.FAILED,
                        "Health Connect unavailable"
                    )
                    bannerMessageFlow.value = "Health Connect unavailable on this device."
                }

                is HealthConnectWriteOutcome.Failure -> {
                    db.dao().updateVitalStatus(
                        reading.readingId,
                        HealthConnectSyncStatus.FAILED,
                        outcome.reason
                    )
                    HealthConnectWriteWorker.enqueue(context)
                    bannerMessageFlow.value = "Queued for retry: ${outcome.reason}"
                }
            }
            refreshAll()
        }
    }

    fun retryPendingWrites() {
        HealthConnectWriteWorker.enqueue(context)
        bannerMessageFlow.value = "Scheduled WorkManager sync to Health Connect"
        refreshAll()
    }

    fun requestWatchFlush() {
        viewModelScope.launch {
            isRefreshingFlow.value = true
            val result = watchConnector.requestImmediateWatchFlush()
            bannerMessageFlow.value = result.fold(
                onSuccess = { nodeName -> "Requested immediate heart rate & vitals flush from $nodeName" },
                onFailure = { err -> err.message ?: "Unable to reach Pixel Watch 2" }
            )
            refreshAll()
        }
    }

    fun dismissBanner() {
        bannerMessageFlow.value = null
    }

    private data class RoomSummary(
        val recentBatches: List<SyncedBatchEntity>,
        val latestSamples: List<StoredSampleEntity>,
        val latestSample: StoredSampleEntity?,
        val totalWrittenSamples: Int,
        val pendingBatchCount: Int
    )
}
