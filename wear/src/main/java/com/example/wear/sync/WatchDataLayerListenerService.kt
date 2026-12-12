package com.example.wear.sync

import android.util.Log
import com.example.shared.HeartRatePayloadCodec
import com.example.shared.HeartRateSyncContract
import com.example.wear.data.WatchHeartRateDatabase
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WatchDataLayerListenerService : WearableListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onMessageReceived(messageEvent: MessageEvent) {
        when (messageEvent.path) {
            HeartRateSyncContract.PATH_HEART_RATE_ACK -> {
                val json = String(messageEvent.data, Charsets.UTF_8)
                val ack = HeartRatePayloadCodec.decodeAck(json) ?: return
                scope.launch {
                    val dao = WatchHeartRateDatabase.getInstance(applicationContext).dao()
                    dao.markBatchAcknowledged(ack.batchId)
                    if (ack.writtenToHealthConnect) {
                        dao.deleteAcknowledgedSamples(ack.batchId)
                    }
                    Log.i(TAG, "Received HC ack for batch ${ack.batchId} (${ack.sampleCount} samples)")
                }
            }

            HeartRateSyncContract.PATH_SYNC_REQUEST -> {
                Log.i(TAG, "Phone requested immediate batch flush")
                SyncHeartRateWorker.enqueueImmediateBatchSync(
                    applicationContext,
                    manualFlush = true
                )
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WatchDataLayerListener"
    }
}
