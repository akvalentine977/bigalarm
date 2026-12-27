package com.akvalentine.bigalarm.phone

import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the installed app (its merged manifest, as the package manager read it) asks the system
 * for since part B, exactly: these permissions and no other (no overlay grant, no Do Not Disturb
 * access, no SCHEDULE_EXACT_ALARM besides USE_EXACT_ALARM; the watch-phone sync added none), no
 * permission of its own, one receiver, the ringing service (a foreground service of type
 * systemExempted), the sync's listener service (milestone 5, part B: exported for Play services,
 * which binds to it, with filters for the sync's one message path and one capability only), and
 * the ringing screen. Nothing else is exported but the launcher activity, and nothing is
 * direct-boot aware: the app does not run before the first unlock after a restart, and says so.
 */
class ManifestTest {

    private val pm = targetContext.packageManager
    private val pkg = targetContext.packageName
    private val info = pm.getPackageInfo(
        pkg,
        PackageManager.PackageInfoFlags.of(
            (PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS or PackageManager.GET_SERVICES or PackageManager.GET_ACTIVITIES).toLong(),
        ),
    )

    @Test
    fun exactlyThesePermissionsAreRequested() {
        assertEquals(
            listOf(
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.RECEIVE_BOOT_COMPLETED",
                "android.permission.USE_EXACT_ALARM",
                "android.permission.USE_FULL_SCREEN_INTENT",
                "android.permission.VIBRATE",
                "android.permission.WAKE_LOCK",
            ),
            info.requestedPermissions?.toList().orEmpty().sorted(),
        )
    }

    @Test
    fun noPermissionIsDeclared() {
        assertEquals(emptyList<String>(), info.permissions?.map { it.name }.orEmpty())
    }

    @Test
    fun theOneReceiverIsPrivateAndNotDirectBootAware() {
        assertEquals(listOf("com.akvalentine.bigalarm.phone.alarm.PhoneAlarmReceiver"), info.receivers?.map { it.name }.orEmpty())
        val receiver = info.receivers!!.single()
        assertFalse("not exported", receiver.exported)
        assertFalse("not direct-boot aware", receiver.directBootAware)
    }

    @Test
    fun theReceiverAnswersBootClockZoneAndUpdateButNotTheLockedBoot() {
        fun answers(action: String) = pm.queryBroadcastReceivers(Intent(action).setPackage(pkg), PackageManager.ResolveInfoFlags.of(0))
            .map { it.activityInfo.name }
        val receiver = listOf("com.akvalentine.bigalarm.phone.alarm.PhoneAlarmReceiver")
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            assertEquals(action, receiver, answers(action))
        }
        assertEquals(emptyList<String>(), answers(Intent.ACTION_LOCKED_BOOT_COMPLETED))
    }

    @Test
    fun theServicesAreThePrivateRingServiceAndTheSyncListener() {
        assertEquals(
            listOf("com.akvalentine.bigalarm.phone.alarm.PhoneRingService", "com.akvalentine.bigalarm.phone.sync.SyncListenerService"),
            info.services?.map { it.name }.orEmpty().sorted(),
        )
        val ring = info.services!!.single { it.name.endsWith("PhoneRingService") }
        assertFalse(ring.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED, ring.foregroundServiceType)
        // Play services binds to the listener from its own process, so it is exported; it is no foreground service.
        val listener = info.services!!.single { it.name.endsWith("SyncListenerService") }
        assertTrue(listener.exported)
        assertEquals(0, listener.foregroundServiceType)
    }

    @Test
    fun theListenerTakesOnlyTheSyncPathAndTheSyncCapability() {
        fun services(action: String, uri: String): List<String> =
            pm.queryIntentServices(Intent(action, android.net.Uri.parse(uri)).setPackage(pkg), PackageManager.ResolveInfoFlags.of(0)).map { it.serviceInfo.name }
        val listener = listOf("com.akvalentine.bigalarm.phone.sync.SyncListenerService")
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
    fun theRingingScreenIsPrivateAndOnlyTheLauncherIsExported() {
        val ours = info.activities.orEmpty().filter { it.name.startsWith("com.akvalentine.") }
        assertEquals(
            listOf("com.akvalentine.bigalarm.phone.MainActivity", "com.akvalentine.bigalarm.phone.ui.RingActivity"),
            ours.map { it.name }.sorted(),
        )
        assertEquals(listOf("com.akvalentine.bigalarm.phone.MainActivity"), ours.filter { it.exported }.map { it.name })
    }

    @Test
    fun noComponentOfTheAppIsDirectBootAware() {
        val components = info.activities.orEmpty().filter { it.name.startsWith("com.akvalentine.") } +
            info.receivers.orEmpty() + info.services.orEmpty()
        assertEquals(emptyList<String>(), components.filter { it.directBootAware }.map { it.name })
    }
}
