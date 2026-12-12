package com.example.shared

/**
 * Shared Wearable Data Layer contract between the Wear OS monitor (:wear)
 * and the Android companion Health Connect bridge (:app).
 */
object HeartRateSyncContract {
    const val CAPABILITY_PHONE_RECEIVER = "pulsebridge_phone_receiver"
    const val CAPABILITY_WATCH_MONITOR = "pulsebridge_watch_monitor"

    const val PATH_HEART_RATE_BATCH = "/pulsebridge/heartrate/batch"
    const val PATH_HEART_RATE_ACK = "/pulsebridge/heartrate/ack"
    const val PATH_SYNC_REQUEST = "/pulsebridge/sync/request"

    const val KEY_BATCH_PAYLOAD_JSON = "batch_payload_json"
    const val KEY_SENT_TIMESTAMP_MS = "sent_timestamp_ms"

    const val DEVICE_MODEL_PIXEL_WATCH_2 = "Pixel Watch 2"
    const val DEVICE_MANUFACTURER_GOOGLE = "Google"

    const val POWER_MODE_PASSIVE_MCU_BATCH = "PASSIVE_MCU_BATCH"
    const val POWER_MODE_CHARGING_FLUSH = "CHARGING_FLUSH"
    const val POWER_MODE_MANUAL_FLUSH = "MANUAL_FLUSH"

    const val MIN_VALID_BPM = 25.0
    const val MAX_VALID_BPM = 240.0

    // Optimal batch sizes to minimize Bluetooth radio wakeups on Pixel Watch 2
    const val DEFAULT_WATCH_BATCH_THRESHOLD = 12
    const val MAX_BATCH_AGE_MINUTES = 15L
}
