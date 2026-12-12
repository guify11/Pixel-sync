package com.example.sync

import android.content.Context
import android.util.Log
import com.example.shared.HeartRateSyncContract
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await

data class WatchConnectionStatus(
    val wearableApiAvailable: Boolean = false,
    val watchAppInstalled: Boolean = false,
    val connectedNodeName: String? = null,
    val connectedNodeId: String? = null,
    val isNearby: Boolean = false
)

class WatchConnector(private val context: Context) {

    suspend fun checkWatchStatus(): WatchConnectionStatus {
        val gmsStatus = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
        if (gmsStatus != ConnectionResult.SUCCESS) {
            return WatchConnectionStatus(wearableApiAvailable = false)
        }

        return try {
            val capabilityInfo = Wearable.getCapabilityClient(context)
                .getCapability(
                    HeartRateSyncContract.CAPABILITY_WATCH_MONITOR,
                    CapabilityClient.FILTER_ALL
                )
                .await()

            val nodes = capabilityInfo.nodes
            val nearbyNode = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
            if (nearbyNode != null) {
                WatchConnectionStatus(
                    wearableApiAvailable = true,
                    watchAppInstalled = true,
                    connectedNodeName = nearbyNode.displayName,
                    connectedNodeId = nearbyNode.id,
                    isNearby = nearbyNode.isNearby
                )
            } else {
                val connectedNodes = Wearable.getNodeClient(context).connectedNodes.await()
                val rawNode = connectedNodes.firstOrNull()
                WatchConnectionStatus(
                    wearableApiAvailable = true,
                    watchAppInstalled = false,
                    connectedNodeName = rawNode?.displayName,
                    connectedNodeId = rawNode?.id,
                    isNearby = rawNode?.isNearby ?: false
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query watch capability", e)
            WatchConnectionStatus(wearableApiAvailable = true, watchAppInstalled = false)
        }
    }

    suspend fun requestImmediateWatchFlush(): Result<String> = runCatching {
        val status = checkWatchStatus()
        val nodeId = status.connectedNodeId
            ?: error("No paired Wear OS watch reachable")
        Wearable.getMessageClient(context)
            .sendMessage(nodeId, HeartRateSyncContract.PATH_SYNC_REQUEST, ByteArray(0))
            .await()
        status.connectedNodeName ?: "Pixel Watch 2"
    }

    companion object {
        private const val TAG = "WatchConnector"
    }
}
