package com.akvalentine.bigalarm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Snooze precedence and the state after firing, as [Schedule] decides them today, recorded before
 * the code is split into modules (plan milestone 2). Until part B of milestone 3 the ring service's
 * `markFired` stored [Schedule.afterFiring] and rescheduled; since then a ring is recorded as
 * consumed instead (see `RingPlanTest`), with the same outcome for what rings next.
 * [ScheduleTest] covers the basic rules; this class pins the cases between them.
 */
class ScheduleCharacterizationTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone)

    private fun millis(t: ZonedDateTime) = t.toInstant().toEpochMilli()

    @Test
    fun aPendingSnoozeWinsEvenOverAnEarlierRegularRing() {
        // Daily 08:00; at 07:00 a snooze until 08:30 is pending. Today's 08:00 is not registered.
        val alarm = Alarm(hour = 8, minute = 0, repeat = Repeat(RepeatType.DAILY), snoozedUntil = millis(at(2026, 12, 22, 8, 30)))
        assertEquals(at(2026, 12, 22, 8, 30), Schedule.nextTrigger(alarm, at(2026, 12, 22, 7, 0)))
    }

    @Test
    fun aSnoozeDueExactlyNowIsOverAndTheRegularScheduleApplies() {
        val now = at(2026, 12, 22, 10, 15)
        val alarm = Alarm(hour = 8, minute = 0, repeat = Repeat(RepeatType.DAILY), snoozedUntil = millis(now))
        assertEquals(at(2026, 12, 23, 8, 0), Schedule.nextTrigger(alarm, now))
    }

    @Test
    fun aSnoozeRingsForASwitchedOffRepeatingAlarmAndThenNothing() {
        val now = at(2026, 12, 22, 10, 15)
        val alarm = Alarm(
            hour = 8,
            minute = 0,
            enabled = false,
            repeat = Repeat(RepeatType.DAILY),
            snoozedUntil = millis(at(2026, 12, 22, 10, 25)),
        )
        assertEquals(at(2026, 12, 22, 10, 25), Schedule.nextTrigger(alarm, now))
        assertNull("after the snooze has passed", Schedule.nextTrigger(alarm, at(2026, 12, 22, 10, 26)))
    }

    @Test
    fun aSnoozeOverridesAPastDatedOneOff() {
        val alarm = Alarm(
            hour = 8,
            minute = 0,
            repeat = Repeat(RepeatType.ONCE, anchorEpochDay = LocalDate.of(2026, 12, 22).toEpochDay()),
            snoozedUntil = millis(at(2026, 12, 22, 10, 25)),
        )
        assertEquals(at(2026, 12, 22, 10, 25), Schedule.nextTrigger(alarm, at(2026, 12, 22, 10, 15)))
    }

    @Test
    fun afterFiringAOneOffNothingMoreIsRegistered() {
        val ringAt = at(2026, 12, 22, 8, 0)
        val once = Alarm(hour = 8, minute = 0, repeat = Repeat(RepeatType.ONCE))
        val fired = Schedule.afterFiring(once)
        assertFalse("one-off switched off", fired.enabled)
        assertNull(Schedule.nextTrigger(fired, ringAt.plusSeconds(1)))
    }

    @Test
    fun afterFiringASnoozedRingADailyAlarmReturnsToItsRegularTime() {
        // Daily 08:00, snoozed to 08:10, the snooze rings at 08:10.
        val snoozed = Alarm(hour = 8, minute = 0, repeat = Repeat(RepeatType.DAILY), snoozedUntil = millis(at(2026, 12, 22, 8, 10)))
        val fired = Schedule.afterFiring(snoozed)
        assertTrue(fired.enabled)
        assertNull(fired.snoozedUntil)
        assertEquals(at(2026, 12, 23, 8, 0), Schedule.nextTrigger(fired, at(2026, 12, 22, 8, 10)))
    }

    @Test
    fun afterFiringTheIntervalPhaseIsKept() {
        // Every 3 days from Sun 20 Dec 2026 at 09:00: rings 20, 23, 26 Dec.
        val alarm = Alarm(
            hour = 9,
            minute = 0,
            repeat = Repeat(RepeatType.EVERY_N_DAYS, intervalDays = 3, anchorEpochDay = LocalDate.of(2026, 12, 20).toEpochDay()),
        )
        val fired = Schedule.afterFiring(alarm)
        assertEquals(alarm, fired)
        assertEquals(at(2026, 12, 26, 9, 0), Schedule.nextTrigger(fired, at(2026, 12, 23, 9, 0)))
    }

    @Test
    fun twoAlarmsInTheSameMinuteAreDueAtTheSameInstant() {
        val now = at(2026, 12, 22, 6, 0)
        val a = Alarm(id = 1, name = "A", hour = 7, minute = 0, repeat = Repeat(RepeatType.DAILY))
        val b = Alarm(id = 2, name = "B", hour = 7, minute = 0, repeat = Repeat(RepeatType.ONCE))
        assertEquals(Schedule.nextTrigger(a, now), Schedule.nextTrigger(b, now))
        assertEquals(at(2026, 12, 22, 7, 0), Schedule.nextTrigger(a, now))
    }
}
