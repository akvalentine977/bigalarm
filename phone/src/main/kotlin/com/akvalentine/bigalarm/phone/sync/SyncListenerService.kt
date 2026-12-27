package com.akvalentine.bigalarm.phone.sync

import com.akvalentine.bigalarm.alarm.SyncLink
import com.akvalentine.bigalarm.phone.phoneGraph
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/**
 * Where Play services delivers the watch's sync messages and the changes of the sync capability
 * ([SyncLink.CAPABILITY]), with or without the app running: a delivery starts the process if it
 * is not running. Its manifest filters let through only the path [SyncLink.PATH] and that
 * capability. The library itself refuses any caller but Google Play services. Each callback
 * hands its work to the link and returns at once; it starts no activity and no foreground
 * service. A received Dismiss reaches the ringing service through the sync's ringing decisions,
 * as a tap on this phone does.
 */
class SyncListenerService : WearableListenerService() {

    override fun onMessageReceived(event: MessageEvent) {
        phoneGraph.link.onMessage(event.sourceNodeId, event.path, event.data)
    }

    override fun onCapabilityChanged(info: CapabilityInfo) {
        if (info.name == SyncLink.CAPABILITY) phoneGraph.link.onCapabilityChanged()
    }
}
