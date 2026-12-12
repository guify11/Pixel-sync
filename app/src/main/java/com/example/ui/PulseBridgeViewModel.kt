package com.example.ui

import android.app.Application
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.PhoneHeartRateDatabase
import com.example.data.StoredSampleEntity
import com.example.data.SyncedBatchEntity
import com.example.health.HealthConnectRepository
import com.example.health.HealthConnectSnapshot
import com.example.sync.HealthConnectWriteWorker
import com.example.sync.WatchConnectionStatus
import com.example.sync.WatchConnector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PulseBridgeUiState(
    val watchStatus: WatchConnectionStatus = WatchConnectionStatus(),
    val healthConnectSnapshot: HealthConnectSnapshot = HealthConnectSnapshot(
        sdkStatus = HealthConnectClient.SDK_UNAVAILABLE,
        permissionsGranted = false
    ),
    val recentBatches: List<SyncedBatchEntity> = emptyList(),
    val latestSamples: List<StoredSampleEntity> = emptyList(),
    val latestSample: StoredSampleEntity? = null,
    val totalWrittenSamples: Int = 0,
    val pendingBatchCount: Int = 0,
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

    val uiState: StateFlow<PulseBridgeUiState> = combine(
        watchStatusFlow,
        hcSnapshotFlow,
        db.dao().observeRecentBatches(),
        db.dao().observeLatestSamples(),
        db.dao().observeLatestSample(),
        db.dao().observeTotalWrittenSamples(),
        db.dao().observePendingBatchCount(),
        bannerMessageFlow,
        isRefreshingFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        PulseBridgeUiState(
            watchStatus = values[0] as WatchConnectionStatus,
            healthConnectSnapshot = values[1] as HealthConnectSnapshot,
            recentBatches = values[2] as List<SyncedBatchEntity>,
            latestSamples = (values[3] as List<StoredSampleEntity>).reversed(),
            latestSample = values[4] as StoredSampleEntity?,
            totalWrittenSamples = values[5] as Int,
            pendingBatchCount = values[6] as Int,
            bannerMessage = values[7] as String?,
            isRefreshing = values[8] as Boolean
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
            if (allGranted) {
                bannerMessageFlow.value = "Health Connect permissions granted. Retrying queued batches."
                HealthConnectWriteWorker.enqueue(context)
            } else {
                bannerMessageFlow.value = "Read & Write Heart Rate permissions are required to expose Watch data."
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
                onSuccess = { nodeName -> "Requested immediate heart rate flush from $nodeName" },
                onFailure = { err -> err.message ?: "Unable to reach Pixel Watch 2" }
            )
            refreshAll()
        }
    }

    fun dismissBanner() {
        bannerMessageFlow.value = null
    }
}
