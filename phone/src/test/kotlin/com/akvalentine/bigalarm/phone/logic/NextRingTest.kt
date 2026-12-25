package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * The "next ring" text of a list row, worked out by the shared schedule rules from a fixed clock.
 * Every repeat mode, west and east of UTC: the answers are civil (local) dates and times, so they
 * are the same in both zones.
 */
class NextRingTest {

    private val locale = Locale.US

    private fun now(zone: String) = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, ZoneId.of(zone))

    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    private fun text(alarm: Alarm, zone: String, is24h: Boolean = false) = NextRing.text(alarm, now(zone), is24h, locale)

    private fun bothZones(check: (String) -> Unit) {
        for (zone in listOf(CivilDatesTest.WEST, CivilDatesTest.EAST)) check(zone)
    }

    @Test
    fun undatedOnceRingsTodayOrTomorrow() = bothZones { zone ->
        assertEquals(zone, "Next ring Wed 23 Dec 2026, 7:00 AM", text(Alarm(hour = 7, repeat = Repeat(RepeatType.ONCE)), zone))
        assertEquals(zone, "Next ring Tue 22 Dec 2026, 6:30 PM", text(Alarm(hour = 18, minute = 30, repeat = Repeat(RepeatType.ONCE)), zone))
    }

    @Test
    fun datedOnceRingsOnItsDateOrSaysItHasPassed() = bothZones { zone ->
        val dated = Alarm(hour = 8, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = day(2027, 1, 10)))
        assertEquals(zone, "Next ring Sun 10 Jan 2027, 8:00 AM", text(dated, zone))
        val passed = Alarm(hour = 8, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = day(2026, 12, 21)))
        assertEquals(zone, "Date has passed", text(passed, zone))
    }

    @Test
    fun dailyRingsAtItsNextTime() = bothZones { zone ->
        assertEquals(zone, "Next ring Wed 23 Dec 2026, 7:00 AM", text(Alarm(hour = 7, repeat = Repeat(RepeatType.DAILY)), zone))
    }

    @Test
    fun weeklyRingsOnItsNextChosenDayOrNever() = bothZones { zone ->
        val mask = Repeat.bit(DayOfWeek.FRIDAY) or Repeat.bit(DayOfWeek.SATURDAY)
        assertEquals(zone, "Next ring Fri 25 Dec 2026, 6:00 AM", text(Alarm(hour = 6, repeat = Repeat(RepeatType.WEEKLY, daysMask = mask)), zone))
        assertEquals(zone, "Will not ring: no days chosen", text(Alarm(hour = 6, repeat = Repeat(RepeatType.WEEKLY, daysMask = 0)), zone))
    }

    @Test
    fun everyNDaysCountsFromItsStartDate() = bothZones { zone ->
        val alarm = Alarm(hour = 9, repeat = Repeat(RepeatType.EVERY_N_DAYS, intervalDays = 3, anchorEpochDay = day(2026, 12, 21)))
        assertEquals(zone, "Next ring Thu 24 Dec 2026, 9:00 AM", text(alarm, zone))
        val later = Alarm(hour = 9, repeat = Repeat(RepeatType.EVERY_N_DAYS, intervalDays = 2, anchorEpochDay = day(2027, 1, 10)))
        assertEquals("$zone: a start date ahead is the first ring", "Next ring Sun 10 Jan 2027, 9:00 AM", text(later, zone))
    }

    @Test
    fun aSwitchedOffAlarmSaysOff() = bothZones { zone ->
        assertEquals(zone, "Off", text(Alarm(hour = 7, enabled = false, repeat = Repeat(RepeatType.DAILY)), zone))
    }

    @Test
    fun theTimeFollowsThe24HourSetting() = bothZones { zone ->
        assertEquals(zone, "Next ring Tue 22 Dec 2026, 18:30", text(Alarm(hour = 18, minute = 30, repeat = Repeat(RepeatType.DAILY)), zone, is24h = true))
        assertEquals(zone, "Next ring Wed 23 Dec 2026, 07:05", text(Alarm(hour = 7, minute = 5, repeat = Repeat(RepeatType.DAILY)), zone, is24h = true))
    }

    @Test
    fun theEditorSaysWhenItWouldRingAndWhetherSavingTurnsItOn() {
        val zone = ZoneId.of(CivilDatesTest.WEST)
        val now = now(CivilDatesTest.WEST)
        val identity = com.akvalentine.bigalarm.core.AlarmIdentity("123e4567-e89b-42d3-a456-426614174000", 1, 1, "o", null)
        val daily = Alarm(id = 1, hour = 7, repeat = Repeat(RepeatType.DAILY))
        val fresh = AlarmDraft.opened(com.akvalentine.bigalarm.core.StoredAlarm(daily, identity))
        assertEquals("Next ring Wed 23 Dec 2026, 7:00 AM (in 20h 45min)", NextRing.editorHint(fresh, now, false, locale))

        val off = AlarmDraft.opened(com.akvalentine.bigalarm.core.StoredAlarm(daily.copy(enabled = false), identity))
        assertEquals("This alarm is off. Any change turns it on.", NextRing.editorHint(off, now, false, locale))
        assertEquals(
            "Turns on when saved. Next ring Tue 22 Dec 2026, 11:00 AM (in 45min)",
            NextRing.editorHint(off.update { it.copy(hour = 11) }, now, false, locale),
        )

        val passed = AlarmDraft.new(now, NewAlarmDefaults(true, false, false))
            .choose(RepeatChoice.ONCE_ON_DATE, CivilDates.today(now)).setDate(day(2026, 12, 1))
        assertEquals("Date has passed", NextRing.editorHint(passed, now, false, locale))
        assertEquals(zone, now.zone)
    }

    @Test
    fun aTimeInADaylightSavingGapShowsTheTimeItReallyRings() {
        // Denver skips 02:00-03:00 on 14 Mar 2027 and Auckland on 26 Sep 2027: the schedule rings
        // at 03:30, and the text says so rather than the 02:30 that does not exist that night.
        val alarm = Alarm(hour = 2, minute = 30, repeat = Repeat(RepeatType.DAILY))
        val west = ZonedDateTime.of(2027, 3, 13, 10, 0, 0, 0, ZoneId.of(CivilDatesTest.WEST))
        assertEquals("Next ring Sun 14 Mar 2027, 3:30 AM", NextRing.text(alarm, west, false, locale))
        val east = ZonedDateTime.of(2027, 9, 25, 10, 0, 0, 0, ZoneId.of(CivilDatesTest.EAST))
        assertEquals("Next ring Sun 26 Sep 2027, 3:30 AM", NextRing.text(alarm, east, false, locale))
    }
}
