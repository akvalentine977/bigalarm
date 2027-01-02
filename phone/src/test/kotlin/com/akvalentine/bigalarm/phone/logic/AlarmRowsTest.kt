package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** What a list row shows for an alarm. */
class AlarmRowsTest {

    private val now = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, ZoneId.of(CivilDatesTest.EAST))
    private val locale = Locale.US

    private val alarms = listOf(
        Alarm(id = 4, name = "Dentist appointment", hour = 7, minute = 0, repeat = Repeat(RepeatType.DAILY)),
        Alarm(id = 2, name = "  ", hour = 7, minute = 30, enabled = false, repeat = Repeat(RepeatType.WEEKLY, daysMask = Repeat.MON_TO_FRI)),
        Alarm(id = 9, name = "Bins out", hour = 20, minute = 5, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = LocalDate.of(2027, 1, 10).toEpochDay())),
    )

    @Test
    fun rowsKeepTheOrderTheyAreGiven() {
        // The order is the database's (time, then name), the same query as the watch's list.
        assertEquals(listOf(4L, 2L, 9L), AlarmRows.of(alarms, now, is24h = false, uppercase = true, locale = locale).map { it.id })
    }

    @Test
    fun namesAreFormattedByTheSharedRule() {
        val upper = AlarmRows.of(alarms, now, is24h = false, uppercase = true, locale = locale)
        assertEquals("DENTIST APPT", upper[0].name)
        assertEquals("a blank name reads Alarm", "ALARM", upper[1].name)
        val asTyped = AlarmRows.of(alarms, now, is24h = false, uppercase = false, locale = locale)
        assertEquals("Dentist appt", asTyped[0].name)
    }

    @Test
    fun eachRowHasItsTimeRepeatSwitchAndNextRing() {
        val rows = AlarmRows.of(alarms, now, is24h = false, uppercase = true, locale = locale)
        assertEquals("7:00 AM", rows[0].time)
        assertEquals("Every day", rows[0].repeat)
        assertTrue(rows[0].enabled)
        assertEquals("Next ring Wed 23 Dec 2026, 7:00 AM", rows[0].nextRing)

        assertEquals("Weekdays", rows[1].repeat)
        assertFalse(rows[1].enabled)
        assertEquals("Off", rows[1].nextRing)

        assertEquals("8:05 PM", rows[2].time)
        assertEquals("Once on Sun 10 Jan 2027", rows[2].repeat)
        assertEquals("Next ring Sun 10 Jan 2027, 8:05 PM", rows[2].nextRing)
    }

    @Test
    fun theShortFormHasOnlyTheDayOfTheNextRing() {
        val rows = AlarmRows.of(alarms, now, is24h = false, uppercase = true, locale = locale)
        assertEquals("Wed 23 Dec 2026", rows[0].nextDay)
        assertEquals("an alarm that is off says so", "Off", rows[1].nextDay)
        assertEquals("Sun 10 Jan 2027", rows[2].nextDay)
        assertEquals(rows[0].name + ", 7:00 AM, Wed 23 Dec 2026", rows[0].briefDescription)
    }

    @Test
    fun timesFollowThe24HourSetting() {
        val rows = AlarmRows.of(alarms, now, is24h = true, uppercase = true, locale = locale)
        assertEquals(listOf("07:00", "07:30", "20:05"), rows.map { it.time })
    }

    @Test
    fun aRowReadsAsOneSentenceToAScreenReader() {
        val row = AlarmRows.of(alarms, now, is24h = false, uppercase = false, locale = locale)[0]
        assertEquals("Dentist appt, 7:00 AM, Every day, Next ring Wed 23 Dec 2026, 7:00 AM", row.description)
    }
}
