package com.akvalentine.bigalarm.phone

import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Part A of the phone app asks the system for nothing: the installed app (its merged manifest, as
 * the package manager read it) requests and declares no permission and has no receiver and no
 * service, so nothing in it can be woken by an alarm, a boot or a notification. Part B changes
 * this test together with the manifest.
 */
class ManifestTest {

    private val info = targetContext.packageManager.getPackageInfo(
        targetContext.packageName,
        PackageManager.PackageInfoFlags.of(
            (PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS or PackageManager.GET_SERVICES).toLong(),
        ),
    )

    @Test
    fun noPermissionIsRequested() {
        assertEquals(emptyList<String>(), info.requestedPermissions?.toList().orEmpty())
    }

    @Test
    fun noPermissionIsDeclared() {
        assertEquals(emptyList<String>(), info.permissions?.map { it.name }.orEmpty())
    }

    @Test
    fun noReceiverIsDeclared() {
        assertEquals(emptyList<String>(), info.receivers?.map { it.name }.orEmpty())
    }

    @Test
    fun noServiceIsDeclared() {
        assertEquals(emptyList<String>(), info.services?.map { it.name }.orEmpty())
    }
}
