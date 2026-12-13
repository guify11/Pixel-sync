package com.example.wear.health

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

object WatchPermissions {
    // HealthPermissions constants for API 36+ (Wear OS 6)
    const val PERMISSION_READ_HEART_RATE = "android.permission.health.READ_HEART_RATE"
    const val PERMISSION_READ_HEART_RATE_VARIABILITY =
        "android.permission.health.READ_HEART_RATE_VARIABILITY"
    const val PERMISSION_READ_OXYGEN_SATURATION =
        "android.permission.health.READ_OXYGEN_SATURATION"
    const val PERMISSION_READ_SKIN_TEMPERATURE =
        "android.permission.health.READ_SKIN_TEMPERATURE"
    const val PERMISSION_READ_RESPIRATORY_RATE =
        "android.permission.health.READ_RESPIRATORY_RATE"
    const val PERMISSION_READ_BLOOD_PRESSURE =
        "android.permission.health.READ_BLOOD_PRESSURE"
    const val PERMISSION_READ_VO2_MAX = "android.permission.health.READ_VO2_MAX"
    const val PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND =
        "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

    private val wearOs6ForegroundPermissions = arrayOf(
        PERMISSION_READ_HEART_RATE,
        PERMISSION_READ_HEART_RATE_VARIABILITY,
        PERMISSION_READ_OXYGEN_SATURATION,
        PERMISSION_READ_SKIN_TEMPERATURE,
        PERMISSION_READ_RESPIRATORY_RATE,
        PERMISSION_READ_BLOOD_PRESSURE,
        PERMISSION_READ_VO2_MAX
    )

    fun foregroundHeartRatePermission(): String {
        return if (Build.VERSION.SDK_INT >= 36) {
            PERMISSION_READ_HEART_RATE
        } else {
            Manifest.permission.BODY_SENSORS
        }
    }

    fun foregroundVitalPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= 36) {
            wearOs6ForegroundPermissions
        } else {
            arrayOf(Manifest.permission.BODY_SENSORS)
        }
    }

    fun missingForegroundPermissions(context: Context): Array<String> {
        return foregroundVitalPermissions()
            .filter {
                ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
            }
            .toTypedArray()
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

    fun hasAllForegroundVitalPermissions(context: Context): Boolean {
        return missingForegroundPermissions(context).isEmpty()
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

    fun missingPermissionCount(context: Context): Int {
        val fgMissing = missingForegroundPermissions(context).size
        val bgMissing = if (hasBackgroundPermission(context)) 0 else 1
        return fgMissing + bgMissing
    }
}
