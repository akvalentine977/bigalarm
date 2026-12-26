package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.phone.logic.ReceiverRules.Reaction
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the phone's receiver does with each broadcast it is sent: a due registration rings; a
 * reboot (after the first unlock: the app is not direct-boot aware), a clock or time-zone change
 * and an update of the app reconcile every registration; anything else, including the boot
 * broadcast sent before the first unlock, is ignored.
 */
class ReceiverRulesTest {

    @Test
    fun aDueRegistrationRings() {
        assertEquals(Reaction.RING, ReceiverRules.of("com.akvalentine.bigalarm.phone.action.FIRE"))
    }

    @Test
    fun bootClockZoneAndUpdateReregister() {
        for (action in listOf(
            "android.intent.action.BOOT_COMPLETED",
            "android.intent.action.TIME_SET",
            "android.intent.action.TIMEZONE_CHANGED",
            "android.intent.action.MY_PACKAGE_REPLACED",
        )) {
            assertEquals(action, Reaction.RESCHEDULE, ReceiverRules.of(action))
        }
    }

    @Test
    fun theWatchsActionTheLockedBootAndAnythingElseAreIgnored() {
        for (action in listOf("com.akvalentine.bigalarm.action.FIRE", "android.intent.action.LOCKED_BOOT_COMPLETED", "something.else", null)) {
            assertEquals("$action", Reaction.IGNORE, ReceiverRules.of(action))
        }
    }
}
