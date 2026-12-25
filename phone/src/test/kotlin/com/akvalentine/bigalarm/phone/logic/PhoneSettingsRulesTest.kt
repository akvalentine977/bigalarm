package com.akvalentine.bigalarm.phone.logic

import org.junit.Assert.assertEquals
import org.junit.Test

/** The phone's own settings: the same text sizes and snooze range as the watch's. */
class PhoneSettingsRulesTest {

    @Test
    fun theTextSizeStepsAreTheWatchesAndStopAtTheEnds() {
        assertEquals(listOf(1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f), PhoneSettingsRules.TEXT_SCALES)
        assertEquals(1.5f, PhoneSettingsRules.DEFAULT_TEXT_SCALE)
        assertEquals(1.75f, PhoneSettingsRules.stepScale(1.5f, up = true))
        assertEquals(1.25f, PhoneSettingsRules.stepScale(1.5f, up = false))
        assertEquals(3.0f, PhoneSettingsRules.stepScale(3.0f, up = true))
        assertEquals(1.0f, PhoneSettingsRules.stepScale(1.0f, up = false))
        assertEquals("a stored value between steps moves to the next step", 2.0f, PhoneSettingsRules.stepScale(1.8f, up = true))
    }

    @Test
    fun theSnoozeLengthStaysInTheWatchesRange() {
        assertEquals(10, PhoneSettingsRules.DEFAULT_SNOOZE_MINUTES)
        assertEquals(1, PhoneSettingsRules.snooze(0))
        assertEquals(60, PhoneSettingsRules.snooze(61))
        assertEquals(25, PhoneSettingsRules.snooze(25))
    }

    @Test
    fun thePerAlarmSnoozeChoicesAreTheWatches() {
        assertEquals(listOf(null, 1, 3, 5, 10, 15, 20, 30, 45, 60), PhoneSettingsRules.ALARM_SNOOZE_CHOICES)
    }
}
