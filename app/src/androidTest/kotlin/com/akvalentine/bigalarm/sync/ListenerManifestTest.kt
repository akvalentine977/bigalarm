package com.akvalentine.bigalarm.sync

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sync's listener service as the installed watch app declares it (plan milestone 5, part B):
 * Play services can deliver to it exactly the sync's message path and the sync capability's
 * changes, and nothing else of the Wearable API (no data items, no channels, no other path); it
 * is the only component of the app's own that is exported besides the launcher; and the app asks
 * for exactly the permissions it did before (part A).
 */
class ListenerManifestTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val pm = context.packageManager
    private val pkg = context.packageName
    private val listener = listOf("com.akvalentine.bigalarm.sync.SyncListenerService")

    private fun services(action: String, uri: String): List<String> =
        pm.queryIntentServices(Intent(action, Uri.parse(uri)).setPackage(pkg), PackageManager.ResolveInfoFlags.of(0)).map { it.serviceInfo.name }

    @Test
    fun theListenerTakesOnlyTheSyncPathAndTheSyncCapability() {
        val message = "com.google.android.gms.wearable.MESSAGE_RECEIVED"
        val capability = "com.google.android.gms.wearable.CAPABILITY_CHANGED"
        assertEquals(listener, services(message, "wear://node-1/bigalarm/v1/sync"))
        assertEquals(listener, services(capability, "wear://node-1/bigalarm_sync_v1"))
        for (uri in listOf("wear://node-1/bigalarm/v1/sync/more", "wear://node-1/bigalarm/v2/sync", "wear://node-1/bigalarm", "wear://node-1/other", "http://node-1/bigalarm/v1/sync")) {
            assertEquals(uri, emptyList<String>(), services(message, uri))
        }
        assertEquals(emptyList<String>(), services(capability, "wear://node-1/bigalarm_sync_v2"))
        for (action in listOf(
            "com.google.android.gms.wearable.DATA_CHANGED",
            "com.google.android.gms.wearable.CHANNEL_EVENT",
            "com.google.android.gms.wearable.BIND_LISTENER",
            "com.google.android.gms.wearable.REQUEST_RECEIVED",
        )) {
            assertEquals(action, emptyList<String>(), services(action, "wear://node-1/bigalarm/v1/sync"))
        }
    }

    @Test
    fun theOnlyExportedComponentsOfTheAppAreTheLauncherAndTheListener() {
        val info = pm.getPackageInfo(
            pkg,
            PackageManager.PackageInfoFlags.of((PackageManager.GET_SERVICES or PackageManager.GET_ACTIVITIES or PackageManager.GET_RECEIVERS).toLong()),
        )
        val ours = { name: String -> name.startsWith("com.akvalentine.") }
        assertEquals(
            listOf("com.akvalentine.bigalarm.alarm.AlarmRingService", "com.akvalentine.bigalarm.sync.SyncListenerService"),
            info.services.orEmpty().map { it.name }.filter(ours).sorted(),
        )
        assertEquals(listener, info.services.orEmpty().filter { ours(it.name) && it.exported }.map { it.name })
        assertEquals(listOf("com.akvalentine.bigalarm.ui.MainActivity"), info.activities.orEmpty().filter { ours(it.name) && it.exported }.map { it.name })
        assertTrue(info.receivers.orEmpty().none { ours(it.name) && it.exported })
    }

    @Test
    fun noPermissionWasAdded() {
        val info = pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
        assertEquals(
            listOf(
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
                "android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.RECEIVE_BOOT_COMPLETED",
                "android.permission.RECORD_AUDIO",
                "android.permission.SYSTEM_ALERT_WINDOW",
                "android.permission.USE_EXACT_ALARM",
                "android.permission.USE_FULL_SCREEN_INTENT",
                "android.permission.VIBRATE",
                "android.permission.WAKE_LOCK",
                "com.akvalentine.bigalarm.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
            ),
            info.requestedPermissions.orEmpty().toList().sorted(),
        )
    }
}
