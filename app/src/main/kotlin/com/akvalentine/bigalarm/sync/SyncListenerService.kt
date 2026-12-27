package com.akvalentine.bigalarm.sync

import com.akvalentine.bigalarm.alarm.SyncLink
import com.akvalentine.bigalarm.appGraph
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/**
 * Where Play services delivers the phone's sync messages and the changes of the sync capability
 * ([SyncLink.CAPABILITY]), with or without the app running: a delivery starts the process if it
 * is not running (the Application makes the graph first). Its manifest filters let through only
 * the path [SyncLink.PATH] and that capability. The library itself refuses any caller but Google
 * Play services. Each callback hands its work to the link and returns at once; it starts no
 * activity and no foreground service. A received Dismiss reaches the ringing service through the
 * sync's ringing decisions, as a tap on this watch does.
 */
class SyncListenerService : WearableListenerService() {

    override fun onMessageReceived(event: MessageEvent) {
        appGraph.link.onMessage(event.sourceNodeId, event.path, event.data)
    }

    override fun onCapabilityChanged(info: CapabilityInfo) {
        if (info.name == SyncLink.CAPABILITY) appGraph.link.onCapabilityChanged()
    }
}
