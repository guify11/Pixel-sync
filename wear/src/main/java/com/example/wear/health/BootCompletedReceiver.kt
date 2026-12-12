package com.example.wear.health

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

/**
 * Re-registers PassiveMonitoringClient after Pixel Watch 2 reboot.
 * Delegates to WorkManager because Health Services startup can exceed
 * BroadcastReceiver's execution window.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        Log.i(TAG, "Boot completed on watch; scheduling passive HR re-registration")
        val workRequest = OneTimeWorkRequestBuilder<RegisterPassiveMonitoringWorker>().build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            RegisterPassiveMonitoringWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            workRequest
        )
    }

    companion object {
        private const val TAG = "BootCompletedReceiver"
    }
}
