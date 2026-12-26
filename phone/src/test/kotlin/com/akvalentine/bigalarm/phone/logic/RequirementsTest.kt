package com.akvalentine.bigalarm.phone.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The status screen's list of what ringing needs (plan milestone 4, items 2 and 3): one row per
 * requirement, each saying whether it is met; a row that is not met says what the owner loses and
 * offers a fix. A channel the owner silenced or blocked is reported, not ignored.
 */
class RequirementsTest {

    private val all = SystemSnapshot.ALL_GRANTED

    private fun row(s: SystemSnapshot, r: Requirement) = Requirements.rows(s).single { it.requirement == r }

    @Test
    fun everyRequirementIsListedAndAllAreMetWhenGranted() {
        assertEquals(Requirement.entries.toList(), Requirements.rows(all).map { it.requirement })
        assertTrue(Requirements.rows(all).all { it.ok && it.fix == null })
        assertEquals(emptyList<RequirementRow>(), Requirements.problems(all))
    }

    @Test
    fun exactAlarmsRefused() {
        val r = row(all.copy(exactAlarms = false), Requirement.EXACT_ALARMS)
        assertFalse(r.ok)
        assertNotNull(r.fix)
    }

    @Test
    fun notificationsDeniedOrSwitchedOff() {
        assertFalse(row(all.copy(notificationsPermission = false), Requirement.NOTIFICATIONS).ok)
        assertFalse(row(all.copy(notificationsEnabled = false), Requirement.NOTIFICATIONS).ok)
        assertNotNull(row(all.copy(notificationsPermission = false), Requirement.NOTIFICATIONS).fix)
    }

    @Test
    fun aSilencedOrBlockedAlarmChannelIsReported() {
        for (state in listOf(ChannelState.LOWERED, ChannelState.BLOCKED, ChannelState.MISSING)) {
            val r = row(all.copy(ringingChannel = state), Requirement.RINGING_CHANNEL)
            assertFalse("$state", r.ok)
            assertNotNull("$state", r.fix)
        }
        assertFalse(row(all.copy(missedChannel = ChannelState.BLOCKED), Requirement.MISSED_CHANNEL).ok)
    }

    @Test
    fun fullScreenRefusedFallsBackToTheNotificationAndSaysSo() {
        val r = row(all.copy(fullScreen = false), Requirement.FULL_SCREEN)
        assertFalse(r.ok)
        assertTrue(r.detail, r.detail.contains("notification"))
    }

    @Test
    fun aRestrictedBatteryIsReported() {
        assertFalse(row(all.copy(backgroundRestricted = true), Requirement.BATTERY).ok)
    }
}
