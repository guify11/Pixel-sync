package com.example.wear.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.watchPrefsDataStore by preferencesDataStore(name = "pulsebridge_watch_prefs")

data class WatchMonitorPreferences(
    val monitoringEnabled: Boolean = false,
    val batterySaverBatching: Boolean = true,
    val lastSyncEpochMs: Long = 0L,
    val totalCapturedSamples: Long = 0L
)

class WatchPreferencesRepository(private val context: Context) {
    private object Keys {
        val MONITORING_ENABLED = booleanPreferencesKey("monitoring_enabled")
        val BATTERY_SAVER_BATCHING = booleanPreferencesKey("battery_saver_batching")
        val LAST_SYNC_EPOCH_MS = longPreferencesKey("last_sync_epoch_ms")
        val TOTAL_CAPTURED = longPreferencesKey("total_captured")
    }

    val preferencesFlow: Flow<WatchMonitorPreferences> = context.watchPrefsDataStore.data.map { prefs ->
        WatchMonitorPreferences(
            monitoringEnabled = prefs[Keys.MONITORING_ENABLED] ?: false,
            batterySaverBatching = prefs[Keys.BATTERY_SAVER_BATCHING] ?: true,
            lastSyncEpochMs = prefs[Keys.LAST_SYNC_EPOCH_MS] ?: 0L,
            totalCapturedSamples = prefs[Keys.TOTAL_CAPTURED] ?: 0L
        )
    }

    suspend fun setMonitoringEnabled(enabled: Boolean) {
        context.watchPrefsDataStore.edit { it[Keys.MONITORING_ENABLED] = enabled }
    }

    suspend fun setBatterySaverBatching(enabled: Boolean) {
        context.watchPrefsDataStore.edit { it[Keys.BATTERY_SAVER_BATCHING] = enabled }
    }

    suspend fun recordSyncTimestamp(epochMs: Long) {
        context.watchPrefsDataStore.edit { it[Keys.LAST_SYNC_EPOCH_MS] = epochMs }
    }

    suspend fun incrementCapturedSamples(delta: Int) {
        if (delta <= 0) return
        context.watchPrefsDataStore.edit { prefs ->
            val current = prefs[Keys.TOTAL_CAPTURED] ?: 0L
            prefs[Keys.TOTAL_CAPTURED] = current + delta
        }
    }
}
