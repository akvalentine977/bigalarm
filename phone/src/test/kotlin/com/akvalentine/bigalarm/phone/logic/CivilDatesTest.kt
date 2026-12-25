package com.akvalentine.bigalarm.phone.logic

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.TimeZone

/**
 * The Material date picker hands back the chosen day as the epoch millis of its midnight in UTC.
 * The day picked must be the day stored, whatever the phone's own zone: these run with the
 * default zone set west of UTC (America/Denver) and east of it (Pacific/Auckland).
 */
class CivilDatesTest {

    private var savedZone: TimeZone? = null

    @Before
    fun saveZone() {
        savedZone = TimeZone.getDefault()
    }

    @After
    fun restoreZone() {
        savedZone?.let(TimeZone::setDefault)
    }

    private fun inZone(id: String, block: () -> Unit) {
        TimeZone.setDefault(TimeZone.getTimeZone(id))
        block()
    }

    /** What the picker returns for [date]: its midnight in UTC, in epoch millis. */
    private fun pickerMillis(date: LocalDate): Long = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    @Test
    fun theDayPickedIsTheDayStoredWestOfUtc() = inZone(WEST) {
        val picked = LocalDate.of(2027, 1, 20)
        assertEquals(picked, LocalDate.ofEpochDay(CivilDates.fromPickerMillis(pickerMillis(picked))))
    }

    @Test
    fun theDayPickedIsTheDayStoredEastOfUtc() = inZone(EAST) {
        val picked = LocalDate.of(2027, 1, 20)
        assertEquals(picked, LocalDate.ofEpochDay(CivilDates.fromPickerMillis(pickerMillis(picked))))
    }

    @Test
    fun theStoredDayIsTheDayThePickerShowsWestAndEast() {
        for (zone in listOf(WEST, EAST)) inZone(zone) {
            val stored = LocalDate.of(2027, 1, 20)
            assertEquals("in $zone", pickerMillis(stored), CivilDates.toPickerMillis(stored.toEpochDay()))
        }
    }

    @Test
    fun everyDayOfAYearRoundTripsInBothZones() {
        // Includes a leap day and both of each zone's daylight-saving changes.
        for (zone in listOf(WEST, EAST, "UTC")) inZone(zone) {
            var date = LocalDate.of(2027, 12, 25)
            val end = LocalDate.of(2029, 1, 5)
            while (date <= end) {
                val day = date.toEpochDay()
                assertEquals("$date in $zone", day, CivilDates.fromPickerMillis(CivilDates.toPickerMillis(day)))
                assertEquals("$date in $zone", date, LocalDate.ofEpochDay(CivilDates.fromPickerMillis(pickerMillis(date))))
                date = date.plusDays(1)
            }
        }
    }

    @Test
    fun aPickerValueThatIsNotMidnightStillNamesItsUtcDay() {
        // Defensive: a value a few hours into the UTC day is still that day, never the local one.
        inZone(WEST) {
            val noonUtc = pickerMillis(LocalDate.of(2027, 3, 14)) + 12 * 3_600_000L
            assertEquals(LocalDate.of(2027, 3, 14), LocalDate.ofEpochDay(CivilDates.fromPickerMillis(noonUtc)))
        }
    }

    @Test
    fun todayIsTheLocalDayOfNowNotTheUtcDay() {
        // 23:30 on 31 Dec in Denver is already 1 Jan in UTC; 00:30 on 1 Jan in Auckland is still 31 Dec in UTC.
        val lateWest = ZonedDateTime.of(2026, 12, 31, 23, 30, 0, 0, ZoneId.of(WEST))
        assertEquals(LocalDate.of(2026, 12, 31), LocalDate.ofEpochDay(CivilDates.today(lateWest)))
        val earlyEast = ZonedDateTime.of(2027, 1, 1, 0, 30, 0, 0, ZoneId.of(EAST))
        assertEquals(LocalDate.of(2027, 1, 1), LocalDate.ofEpochDay(CivilDates.today(earlyEast)))
    }

    companion object {
        const val WEST = "America/Denver"
        const val EAST = "Pacific/Auckland"
    }
}
