package com.example.wear

import android.app.Application
import android.util.Log
import com.example.wear.data.WatchPreferencesRepository
import com.example.wear.health.PassiveMonitoringManager
import com.example.wear.health.WatchPermissions
import com.example.wear.sync.SyncHeartRateWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class WearApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            val prefs = WatchPreferencesRepository(this@WearApplication).preferencesFlow.first()
            if (prefs.monitoringEnabled && WatchPermissions.hasAllRequiredPermissions(this@WearApplication)) {
                PassiveMonitoringManager(this@WearApplication).registerPassiveHeartRate()
                SyncHeartRateWorker.schedulePeriodicSync(this@WearApplication)
                Log.i("WearApplication", "Verified passive heart rate monitoring registration")
            }
        }
    }
}
