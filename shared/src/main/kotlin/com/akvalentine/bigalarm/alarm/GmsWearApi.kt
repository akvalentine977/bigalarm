package com.akvalentine.bigalarm.alarm

import android.content.Context
import com.akvalentine.bigalarm.core.ServicesState
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableStatusCodes
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * [WearApi] over Google Play services' Wearable clients: the MessageClient (send only), the
 * CapabilityClient (find the other app, advertise this one) and the NodeClient (list connected
 * nodes for the diagnostics screen). Nothing of the DataClient or the ChannelClient is used: no
 * record is ever stored in the Data Layer, which Google relays through its servers.
 */
class GmsWearApi(context: Context) : WearApi {
    private val app = context.applicationContext
    private val messages by lazy { Wearable.getMessageClient(app) }
    private val capabilities by lazy { Wearable.getCapabilityClient(app) }
    private val nodes by lazy { Wearable.getNodeClient(app) }

    override fun services(): Services {
        val availability = GoogleApiAvailability.getInstance()
        val state = when (availability.isGooglePlayServicesAvailable(app)) {
            ConnectionResult.SUCCESS -> ServicesState.OK
            ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED, ConnectionResult.SERVICE_UPDATING -> ServicesState.TOO_OLD
            else -> ServicesState.MISSING
        }
        val version = runCatching { availability.getApkVersion(app).toLong() }.getOrNull()?.takeIf { it > 0 }
        return Services(state, version)
    }

    override suspend fun capableNodes(): List<LinkNode> = wear {
        capabilities.getCapability(SyncLink.CAPABILITY, CapabilityClient.FILTER_REACHABLE).await()
            .nodes.map { LinkNode(it.id, it.displayName, it.isNearby) }
    }

    override suspend fun connectedNodes(): List<LinkNode> = wear {
        nodes.connectedNodes.await().map { LinkNode(it.id, it.displayName, it.isNearby) }
    }

    override suspend fun send(nodeId: String, path: String, data: ByteArray) {
        wear { messages.sendMessage(nodeId, path, data).await() }
    }

    override suspend fun advertise(on: Boolean) {
        try {
            wear {
                if (on) capabilities.addLocalCapability(SyncLink.CAPABILITY).await() else capabilities.removeLocalCapability(SyncLink.CAPABILITY).await()
            }
        } catch (e: ApiException) {
            // Already added, or not added (nothing to remove): what was asked for is so.
            if (e.statusCode != WearableStatusCodes.DUPLICATE_CAPABILITY && e.statusCode != WearableStatusCodes.UNKNOWN_CAPABILITY) throw e
        }
    }

    /** [block], with "the Wearable API is not on this device" turned into [NoWearLinkException]. */
    private suspend fun <T> wear(block: suspend () -> T): T = try {
        block()
    } catch (e: ApiException) {
        // A phone without the Wear OS app (or Galaxy Wearable) has no Wearable API: API_NOT_CONNECTED,
        // with API_UNAVAILABLE as its cause.
        if (e.statusCode == CommonStatusCodes.API_NOT_CONNECTED || e.statusCode == ConnectionResult.API_UNAVAILABLE) {
            throw NoWearLinkException("Wearable API not available (${e.statusCode})")
        }
        throw e
    }
}

/** Waits for a Play services task without blocking a thread. */
private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { task ->
        val error = task.exception
        when {
            error != null -> cont.resumeWithException(error)
            task.isCanceled -> cont.cancel()
            else -> cont.resume(task.result)
        }
    }
}
