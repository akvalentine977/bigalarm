package com.akvalentine.bigalarm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * [Schedule.pinnedDay]: the day an undated one-off that is switched on is for (plan milestone 3,
 * item 2). It must be the date [Schedule.nextTrigger] rings it on, worked out by the same rule:
 * today if its time is still ahead, otherwise tomorrow, including at midnight and in a DST gap.
 */
class PinnedDayTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) = ZonedDateTime.of(y, mo, d, h, mi, s, 0, zone)
    private fun day(y: Int, mo: Int, d: Int) = LocalDate.of(y, mo, d).toEpochDay()
    private fun undated(h: Int, mi: Int) = Alarm(name = "Nap", hour = h, minute = mi, repeat = Repeat(RepeatType.ONCE))

    @Test
    fun aTimeStillAheadTodayIsForTodayAndOneThatHasPassedOrIsNowIsForTomorrow() {
        val now = at(2026, 12, 22, 10, 15)
        assertEquals("10:16", day(2026, 12, 22), Schedule.pinnedDay(undated(10, 16), now))
        assertEquals("10:15, equal to now", day(2026, 12, 23), Schedule.pinnedDay(undated(10, 15), now))
        assertEquals("10:14", day(2026, 12, 23), Schedule.pinnedDay(undated(10, 14), now))
        assertEquals("10:15 seen at 10:14:59", day(2026, 12, 22), Schedule.pinnedDay(undated(10, 15), at(2026, 12, 22, 10, 14, 59)))
    }

    @Test
    fun acrossMidnightAndTheEndOfTheYear() {
        val now = at(2026, 12, 31, 23, 50)
        assertEquals("23:55 on New Year's Eve", day(2026, 12, 31), Schedule.pinnedDay(undated(23, 55), now))
        assertEquals("00:05 is next year", day(2027, 1, 1), Schedule.pinnedDay(undated(0, 5), now))
        assertEquals("00:00 seen at 00:00:30 is the next night", day(2027, 1, 2), Schedule.pinnedDay(undated(0, 0), at(2027, 1, 1, 0, 0, 30)))
    }

    @Test
    fun aTimeInTheSpringForwardGapIsForThatDayAsTheScheduleShiftsIt() {
        // 14 Mar 2027 in New York: 02:00 to 03:00 does not exist; 02:30 rings at 03:30 that day.
        val now = at(2027, 3, 14, 1, 30)
        assertEquals(day(2027, 3, 14), Schedule.pinnedDay(undated(2, 30), now))
        assertEquals(LocalDate.of(2027, 3, 14), Schedule.nextTrigger(undated(2, 30), now)!!.toLocalDate())
    }

    @Test
    fun aSnoozeIsIgnoredBecauseSavingOrSwitchingClearsIt() {
        val now = at(2026, 12, 22, 10, 15)
        val snoozed = undated(8, 0).copy(snoozedUntil = at(2026, 12, 22, 10, 20).toInstant().toEpochMilli())
        assertEquals(day(2026, 12, 23), Schedule.pinnedDay(snoozed, now))
    }

    @Test
    fun noOtherAlarmIsPinned() {
        val now = at(2026, 12, 22, 10, 15)
        assertNull("switched off", Schedule.pinnedDay(undated(11, 0).copy(enabled = false), now))
        assertNull("dated", Schedule.pinnedDay(undated(11, 0).copy(repeat = Repeat(RepeatType.ONCE, anchorEpochDay = day(2027, 1, 10))), now))
        for (type in listOf(RepeatType.DAILY, RepeatType.WEEKLY, RepeatType.EVERY_N_DAYS)) {
            assertNull("$type", Schedule.pinnedDay(undated(11, 0).copy(repeat = Repeat(type, daysMask = Repeat.ALL_DAYS)), now))
        }
    }

    @Test
    fun atEveryTimeOfDayThePinIsTheDateNextTriggerRingsOn() {
        // The same rule as the schedule, not a second copy of it: checked over a whole day.
        val now = at(2026, 12, 22, 10, 15)
        for (minuteOfDay in 0 until 24 * 60 step 7) {
            val alarm = undated(minuteOfDay / 60, minuteOfDay % 60)
            assertEquals("${alarm.time}", Schedule.nextTrigger(alarm, now)!!.toLocalDate().toEpochDay(), Schedule.pinnedDay(alarm, now))
        }
    }
}
