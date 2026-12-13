package com.example.wear.ui

import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.wear.data.QueuedSampleEntity
import com.example.wear.data.QueuedVitalEntity
import com.example.wear.data.WatchHeartRateDatabase
import com.example.wear.data.WatchPreferencesRepository
import com.example.wear.data.WearSyncLogEntity
import com.example.wear.health.HeartRateIngestor
import com.example.wear.health.PassiveMonitoringManager
import com.example.wear.health.WatchPermissions
import com.example.wear.health.WatchVitalSensorCapabilities
import com.example.wear.health.WearVitalsSensorProber
import com.example.wear.sync.SyncDispatchResult
import com.example.wear.sync.SyncHeartRateWorker
import com.example.wear.sync.WearDataLayerSyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class WearUiState(
    val monitoringEnabled: Boolean = false,
    val batterySaverBatching: Boolean = true,
    val supportsPassiveHeartRate: Boolean? = null,
    val supportsMeasureHeartRate: Boolean? = null,
    val vitalSensorCapabilities: WatchVitalSensorCapabilities = WatchVitalSensorCapabilities(),
    val hasForegroundPermission: Boolean = false,
    val hasAllForegroundVitalsPermission: Boolean = false,
    val hasBackgroundPermission: Boolean = false,
    val missingPermissionsCount: Int = 0,
    val pendingSampleCount: Int = 0,
    val pendingVitalsCount: Int = 0,
    val liveBpm: Double? = null,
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
    private val supportsMeasureHrState = MutableStateFlow<Boolean?>(null)
    private val vitalCapsState = MutableStateFlow(sensorProber.probeCapabilities())
    private val permissionState = MutableStateFlow(readPermissionSnapshot())
    private val liveBpmState = MutableStateFlow<Double?>(null)
    private val statusMessageState = MutableStateFlow("Passive MCU batching ready")
    private val isSyncingState = MutableStateFlow(false)
    private val isMeasuringSpotState = MutableStateFlow(false)

    private val coreSummaryFlow = combine(
        prefsRepo.preferencesFlow,
        db.dao().observePendingCount(),
        db.dao().observePendingVitalsCount(),
        db.dao().observeLatestSample(),
        db.dao().observeRecentSyncLogs()
    ) { prefs, pendingCount, pendingVitals, latestSample, logs ->
        CoreSummary(prefs, pendingCount, pendingVitals, latestSample, logs)
    }

    private val hwSupportFlow = combine(
        supportsHrState,
        supportsMeasureHrState,
        vitalCapsState,
        permissionState
    ) { passiveHr, measureHr, vitalCaps, perms ->
        HwSnapshot(passiveHr, measureHr, vitalCaps, perms)
    }

    val uiState: StateFlow<WearUiState> = combine(
        coreSummaryFlow,
        hwSupportFlow,
        liveBpmState,
        statusMessageState,
        isSyncingState,
        isMeasuringSpotState
    ) { values ->
        val core = values[0] as CoreSummary
        val hw = values[1] as HwSnapshot
        val liveBpm = values[2] as Double?
        val statusMsg = values[3] as String
        val syncing = values[4] as Boolean
        val measuringSpot = values[5] as Boolean

        WearUiState(
            monitoringEnabled = core.prefs.monitoringEnabled,
            batterySaverBatching = core.prefs.batterySaverBatching,
            supportsPassiveHeartRate = hw.supportsPassiveHr,
            supportsMeasureHeartRate = hw.supportsMeasureHr,
            vitalSensorCapabilities = hw.vitalCaps,
            hasForegroundPermission = hw.perms.hasCoreHr,
            hasAllForegroundVitalsPermission = hw.perms.hasAllFgVitals,
            hasBackgroundPermission = hw.perms.hasBackground,
            missingPermissionsCount = hw.perms.missingCount,
            pendingSampleCount = core.pendingCount,
            pendingVitalsCount = core.pendingVitals,
            liveBpm = liveBpm,
            latestSample = core.latestSample,
            totalCapturedSamples = core.prefs.totalCapturedSamples,
            lastSyncEpochMs = core.prefs.lastSyncEpochMs,
            recentSyncLogs = core.logs,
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
        permissionState.value = readPermissionSnapshot()
        vitalCapsState.value = sensorProber.probeCapabilities()

        viewModelScope.launch {
            supportsHrState.value = passiveManager.supportsPassiveHeartRate()
            supportsMeasureHrState.value = passiveManager.supportsMeasureHeartRate()

            val prefs = prefsRepo.preferencesFlow.first()
            if (prefs.monitoringEnabled && WatchPermissions.hasAllRequiredPermissions(context)) {
                passiveManager.registerPassiveHeartRate()
                SyncHeartRateWorker.schedulePeriodicSync(context)
                startForegroundLiveHeartRate()
            }
        }
    }

    fun startForegroundLiveHeartRate() {
        if (!WatchPermissions.hasForegroundPermission(context)) return
        viewModelScope.launch {
            val prefs = prefsRepo.preferencesFlow.first()
            if (!prefs.monitoringEnabled) return@launch
            passiveManager.startForegroundLiveHeartRate(
                onDataPoints = { container ->
                    viewModelScope.launch(Dispatchers.IO) {
                        val latest = HeartRateIngestor.ingestDataPoints(
                            context = context,
                            dataPoints = container,
                            triggerImmediateSync = true
                        )
                        if (latest != null) {
                            liveBpmState.value = latest
                        }
                    }
                }
            )
        }
    }

    fun stopForegroundLiveHeartRate() {
        viewModelScope.launch {
            withContext(NonCancellable) {
                passiveManager.stopForegroundLiveHeartRate()
            }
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
                        startForegroundLiveHeartRate()
                    },
                    onFailure = { err ->
                        statusMessageState.value = err.message ?: "Failed to register listener"
                    }
                )
            } else {
                passiveManager.unregisterPassiveHeartRate()
                prefsRepo.setMonitoringEnabled(false)
                SyncHeartRateWorker.cancelPeriodicSync(context)
                liveBpmState.value = null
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
                statusMessageState.value = if (vitalCapsState.value.hasHeartBeatRriSensor) {
                    "Keep wrist still for 22s to capture R-R beats"
                } else {
                    "Firmware restricts raw IBI sensor; log HRV on Phone"
                }
            }
            isMeasuringSpotState.value = false
        }
    }

    fun measureSpotSkinTemp() {
        if (isMeasuringSpotState.value) return
        if (Build.VERSION.SDK_INT >= 36 &&
            ContextCompat.checkSelfPermission(
                context,
                WatchPermissions.PERMISSION_READ_SKIN_TEMPERATURE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            statusMessageState.value = "Grant Skin Temp permission first"
            return
        }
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
                statusMessageState.value =
                    "Firmware restricts raw skin temp sensor; log on Phone"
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

    private fun readPermissionSnapshot(): PermissionSnapshot {
        return PermissionSnapshot(
            hasCoreHr = WatchPermissions.hasForegroundPermission(context),
            hasAllFgVitals = WatchPermissions.hasAllForegroundVitalPermissions(context),
            hasBackground = WatchPermissions.hasBackgroundPermission(context),
            missingCount = WatchPermissions.missingPermissionCount(context)
        )
    }

    override fun onCleared() {
        stopForegroundLiveHeartRate()
        super.onCleared()
    }

    private data class PermissionSnapshot(
        val hasCoreHr: Boolean,
        val hasAllFgVitals: Boolean,
        val hasBackground: Boolean,
        val missingCount: Int
    )

    private data class CoreSummary(
        val prefs: com.example.wear.data.WatchMonitorPreferences,
        val pendingCount: Int,
        val pendingVitals: Int,
        val latestSample: QueuedSampleEntity?,
        val logs: List<WearSyncLogEntity>
    )

    private data class HwSnapshot(
        val supportsPassiveHr: Boolean?,
        val supportsMeasureHr: Boolean?,
        val vitalCaps: WatchVitalSensorCapabilities,
        val perms: PermissionSnapshot
    )
}
