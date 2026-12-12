package com.example.wear.health

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

object WatchPermissions {
    // HealthPermissions constants for API 36+ (Wear OS 6)
    private const val PERMISSION_READ_HEART_RATE = "android.permission.health.READ_HEART_RATE"
    private const val PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND =
        "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

    fun foregroundHeartRatePermission(): String {
        return if (Build.VERSION.SDK_INT >= 36) {
            PERMISSION_READ_HEART_RATE
        } else {
            Manifest.permission.BODY_SENSORS
        }
    }

    fun backgroundHeartRatePermission(): String {
        return if (Build.VERSION.SDK_INT >= 36) {
            PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND
        } else {
            Manifest.permission.BODY_SENSORS_BACKGROUND
        }
    }

    fun hasForegroundPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            foregroundHeartRatePermission()
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasBackgroundPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            backgroundHeartRatePermission()
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasAllRequiredPermissions(context: Context): Boolean {
        return hasForegroundPermission(context) && hasBackgroundPermission(context)
    }
}
