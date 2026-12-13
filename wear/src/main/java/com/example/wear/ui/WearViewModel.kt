package com.example.wear.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.wear.data.QueuedSampleEntity
import com.example.wear.data.QueuedVitalEntity
import com.example.wear.data.WatchHeartRateDatabase
import com.example.wear.data.WatchPreferencesRepository
import com.example.wear.data.WearSyncLogEntity
import com.example.wear.health.PassiveMonitoringManager
import com.example.wear.health.WatchPermissions
import com.example.wear.health.WatchVitalSensorCapabilities
import com.example.wear.health.WearVitalsSensorProber
import com.example.wear.sync.SyncDispatchResult
import com.example.wear.sync.SyncHeartRateWorker
import com.example.wear.sync.WearDataLayerSyncManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class WearUiState(
    val monitoringEnabled: Boolean = false,
    val batterySaverBatching: Boolean = true,
    val supportsPassiveHeartRate: Boolean? = null,
    val vitalSensorCapabilities: WatchVitalSensorCapabilities = WatchVitalSensorCapabilities(
        hasHeartBeatRriSensor = false,
        hasSkinTemperatureSensor = false,
        hasVendorSpO2Sensor = false,
        hasVendorRespiratorySensor = false
    ),
    val hasForegroundPermission: Boolean = false,
    val hasBackgroundPermission: Boolean = false,
    val pendingSampleCount: Int = 0,
    val pendingVitalsCount: Int = 0,
    val latestSample: QueuedSampleEntity? = null,
    val totalCapturedSamples: Long = 0L,
    val lastSyncEpochMs: Long = 0L,
    val recentSyncLogs: List<WearSyncLogEntity> = emptyList(),
    val statusMessage: String = "Passive MCU batching ready",
    val isSyncing: Boolean = false,
    val isMeasuringSpotVital: Boolean = false
)

class WearViewModel(application: Application) : AndroidViewModel(application) {

    private val context = application.applicationContext
    private val db = WatchHeartRateDatabase.getInstance(context)
    private val prefsRepo = WatchPreferencesRepository(context)
    private val passiveManager = PassiveMonitoringManager(context)
    private val sensorProber = WearVitalsSensorProber(context)
    private val syncManager = WearDataLayerSyncManager(context)

    private val supportsHrState = MutableStateFlow<Boolean?>(null)
    private val vitalCapsState = MutableStateFlow(sensorProber.probeCapabilities())
    private val permissionState = MutableStateFlow(
        WatchPermissions.hasForegroundPermission(context) to
            WatchPermissions.hasBackgroundPermission(context)
    )
    private val statusMessageState = MutableStateFlow("Passive MCU batching ready")
    private val isSyncingState = MutableStateFlow(false)
    private val isMeasuringSpotState = MutableStateFlow(false)

    val uiState: StateFlow<WearUiState> = combine(
        prefsRepo.preferencesFlow,
        db.dao().observePendingCount(),
        db.dao().observePendingVitalsCount(),
        db.dao().observeLatestSample(),
        db.dao().observeRecentSyncLogs(),
        supportsHrState,
        vitalCapsState,
        permissionState,
        statusMessageState,
        isSyncingState,
        isMeasuringSpotState
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val prefs = values[0] as com.example.wear.data.WatchMonitorPreferences
        val pendingCount = values[1] as Int
        val pendingVitals = values[2] as Int
        val latestSample = values[3] as QueuedSampleEntity?
        val logs = values[4] as List<WearSyncLogEntity>
        val supportsHr = values[5] as Boolean?
        val vitalCaps = values[6] as WatchVitalSensorCapabilities
        val perms = values[7] as Pair<Boolean, Boolean>
        val statusMsg = values[8] as String
        val syncing = values[9] as Boolean
        val measuringSpot = values[10] as Boolean

        WearUiState(
            monitoringEnabled = prefs.monitoringEnabled,
            batterySaverBatching = prefs.batterySaverBatching,
            supportsPassiveHeartRate = supportsHr,
            vitalSensorCapabilities = vitalCaps,
            hasForegroundPermission = perms.first,
            hasBackgroundPermission = perms.second,
            pendingSampleCount = pendingCount,
            pendingVitalsCount = pendingVitals,
            latestSample = latestSample,
            totalCapturedSamples = prefs.totalCapturedSamples,
            lastSyncEpochMs = prefs.lastSyncEpochMs,
            recentSyncLogs = logs,
            statusMessage = statusMsg,
            isSyncing = syncing,
            isMeasuringSpotVital = measuringSpot
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = WearUiState()
    )

    init {
        refreshEnvironment()
    }

    fun refreshEnvironment() {
        permissionState.value = WatchPermissions.hasForegroundPermission(context) to
            WatchPermissions.hasBackgroundPermission(context)
        vitalCapsState.value = sensorProber.probeCapabilities()

        viewModelScope.launch {
            supportsHrState.value = passiveManager.supportsPassiveHeartRate()
        }
    }

    fun setMonitoringEnabled(enable: Boolean) {
        viewModelScope.launch {
            if (enable) {
                if (!WatchPermissions.hasAllRequiredPermissions(context)) {
                    statusMessageState.value = "Grant HR & background permissions first"
                    return@launch
                }
                passiveManager.registerPassiveHeartRate().fold(
                    onSuccess = {
                        prefsRepo.setMonitoringEnabled(true)
                        SyncHeartRateWorker.schedulePeriodicSync(context)
                        statusMessageState.value = "MCU passive monitoring active"
                    },
                    onFailure = { err ->
                        statusMessageState.value = err.message ?: "Failed to register listener"
                    }
                )
            } else {
                passiveManager.unregisterPassiveHeartRate()
                prefsRepo.setMonitoringEnabled(false)
                SyncHeartRateWorker.cancelPeriodicSync(context)
                statusMessageState.value = "Monitoring paused"
            }
        }
    }

    fun setBatterySaverBatching(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setBatterySaverBatching(enabled)
            statusMessageState.value = if (enabled) {
                "Eco batching: 15s bucket • BLE defer"
            } else {
                "Standard batching: 5s bucket"
            }
        }
    }

    fun measureSpotHrv() {
        if (isMeasuringSpotState.value) return
        if (!WatchPermissions.hasForegroundPermission(context)) {
            statusMessageState.value = "Grant HR Sensor permission first"
            return
        }
        viewModelScope.launch {
            isMeasuringSpotState.value = true
            statusMessageState.value = "Sampling beats (22s)..."
            val reading = sensorProber.captureSpotHrvRmssd()
            if (reading != null) {
                db.dao().insertVital(
                    QueuedVitalEntity(
                        readingId = reading.readingId,
                        metricType = reading.metricType.name,
                        timestampEpochMs = reading.timestampEpochMs,
                        endTimestampEpochMs = reading.endTimestampEpochMs,
                        primaryValue = reading.primaryValue,
                        secondaryValue = reading.secondaryValue,
                        sourceLabel = reading.sourceLabel
                    )
                )
                statusMessageState.value = "HRV ${reading.primaryValue} ms queued"
                syncNow()
            } else {
                statusMessageState.value = "Beat-to-beat sensor unavailable"
            }
            isMeasuringSpotState.value = false
        }
    }

    fun measureSpotSkinTemp() {
        if (isMeasuringSpotState.value) return
        viewModelScope.launch {
            isMeasuringSpotState.value = true
            statusMessageState.value = "Reading skin temp..."
            val reading = sensorProber.captureSpotSkinTemperature()
            if (reading != null) {
                db.dao().insertVital(
                    QueuedVitalEntity(
                        readingId = reading.readingId,
                        metricType = reading.metricType.name,
                        timestampEpochMs = reading.timestampEpochMs,
                        endTimestampEpochMs = reading.endTimestampEpochMs,
                        primaryValue = reading.primaryValue,
                        secondaryValue = reading.secondaryValue,
                        sourceLabel = reading.sourceLabel
                    )
                )
                statusMessageState.value = "Skin Δ${reading.primaryValue}°C queued"
                syncNow()
            } else {
                statusMessageState.value = "Skin temp sensor restricted"
            }
            isMeasuringSpotState.value = false
        }
    }

    fun syncNow() {
        if (isSyncingState.value) return
        viewModelScope.launch {
            isSyncingState.value = true
            statusMessageState.value = "Flushing queues to phone..."
            statusMessageState.value = when (val result = syncManager.flushPendingSamples(manualFlush = true)) {
                is SyncDispatchResult.Dispatched -> {
                    val parts = buildList {
                        if (result.sampleCount > 0) add("${result.sampleCount} HR")
                        if (result.vitalsCount > 0) add("${result.vitalsCount} vitals")
                    }.joinToString(" + ")
                    "Sent $parts (${result.batchCount} batch)"
                }
                SyncDispatchResult.NoPendingSamples -> "No pending samples queued"
                SyncDispatchResult.NoReachableCompanion -> "Phone offline; queued in Room"
                SyncDispatchResult.WearableApiUnavailable -> "Wearable Data Layer unavailable"
                is SyncDispatchResult.Error -> result.message
            }
            isSyncingState.value = false
        }
    }
}
