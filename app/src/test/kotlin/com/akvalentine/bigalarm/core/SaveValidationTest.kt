package com.akvalentine.bigalarm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Regression coverage for the Save-time date guard (plan Phase 1, D2-D6). D1 (the Wear picker
 * interaction) is an instrumented test; these cover the pure [SaveValidation.validateForSave]
 * contract on the JVM.
 */
class SaveValidationTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")

    // "December 2026", the month the plan's date bug is reported in.
    private val now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, zone)

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) =
        ZonedDateTime.of(y, mo, d, h, mi, s, 0, zone)

    private fun datedOnce(epochDay: LocalDate, h: Int = 8, mi: Int = 0, enabled: Boolean = true) =
        Alarm(
            id = 1,
            name = "Dentist",
            hour = h,
            minute = mi,
            enabled = enabled,
            repeat = Repeat(RepeatType.ONCE, anchorEpochDay = epochDay.toEpochDay()),
        )

    // ---- D2: first Save of a past dated one-off is rejected; correcting the year succeeds ----

    @Test
    fun d2PastDatedOnceRejectedThenCorrectedYearAccepted() {
        val past = datedOnce(LocalDate.of(2026, 1, 10))
        val first = SaveValidation.validateForSave(null, past, now)
        assertTrue("first save of a past one-off must be rejected, got $first", first is SaveValidation.Result.PastOnce)

        // The user corrects the year to 2027; the same draft now validates.
        val corrected = past.copy(repeat = past.repeat.copy(anchorEpochDay = LocalDate.of(2027, 1, 10).toEpochDay()))
        assertEquals(SaveValidation.Result.Ok, SaveValidation.validateForSave(null, corrected, now))
    }

    // ---- D3: the boundary is "strictly after now", to the second, across a midnight rollover ----

    @Test
    fun d3StrictlyAfterNowBoundaryInSeconds() {
        // Alarm at 10:15:00 on the anchor date; vary the instant it is validated at.
        val alarmDate = LocalDate.of(2026, 12, 22)
        val alarm = datedOnce(alarmDate, h = 10, mi = 15)

        // now 10:14:59 -> the 10:15:00 trigger is strictly after now: accepted.
        assertEquals(SaveValidation.Result.Ok, SaveValidation.validateForSave(null, alarm, at(2026, 12, 22, 10, 14, 59)))
        // now exactly 10:15:00 -> trigger equals now, not strictly after: rejected.
        assertTrue(SaveValidation.validateForSave(null, alarm, at(2026, 12, 22, 10, 15, 0)) is SaveValidation.Result.PastOnce)
        // now 10:15:01 -> trigger is in the past: rejected.
        assertTrue(SaveValidation.validateForSave(null, alarm, at(2026, 12, 22, 10, 15, 1)) is SaveValidation.Result.PastOnce)
    }

    @Test
    fun d3MidnightRolloverWhileEditing() {
        // A dated one-off for "yesterday" validated just after midnight is in the past: rejected.
        val yesterday = datedOnce(LocalDate.of(2026, 12, 21), h = 23, mi = 59)
        assertTrue(
            SaveValidation.validateForSave(null, yesterday, at(2026, 12, 22, 0, 0, 30)) is SaveValidation.Result.PastOnce,
        )
        // An undated one-off means the next occurrence, so crossing midnight never rejects it.
        val undated = Alarm(id = 2, hour = 8, minute = 0, repeat = Repeat(RepeatType.ONCE))
        assertEquals(SaveValidation.Result.Ok, SaveValidation.validateForSave(null, undated, at(2026, 12, 22, 0, 0, 30)))
    }

    // ---- D4: a past EVERY_N_DAYS anchor is a phase anchor, and undated one-offs, are not rejected ----

    @Test
    fun d4PastIntervalAnchorAndUndatedOnceAreValid() {
        val interval = Alarm(
            id = 3,
            hour = 9,
            minute = 0,
            repeat = Repeat(RepeatType.EVERY_N_DAYS, intervalDays = 3, anchorEpochDay = LocalDate.of(2026, 1, 1).toEpochDay()),
        )
        assertEquals(SaveValidation.Result.Ok, SaveValidation.validateForSave(null, interval, now))

        val undated = Alarm(id = 4, hour = 8, minute = 0, repeat = Repeat(RepeatType.ONCE))
        assertEquals(SaveValidation.Result.Ok, SaveValidation.validateForSave(null, undated, now))
    }

    // ---- D5: an unchanged disabled expired alarm stays off; the other three paths are blocked ----

    @Test
    fun d5DisabledExpiredAlarms() {
        val expired = datedOnce(LocalDate.of(2026, 1, 10), enabled = false)

        // Unchanged and disabled: may remain off, not rejected.
        assertEquals(SaveValidation.Result.Ok, SaveValidation.validateForSave(expired, expired.copy(), now))

        // Changed while disabled: Edits.onSave turns it on, so it is now an enabled past one-off
        // and must be blocked (the editor keeps the draft; no write happens).
        val changed = expired.copy(name = "Changed")
        assertTrue(SaveValidation.validateForSave(expired, changed, now) is SaveValidation.Result.PastOnce)

        // Duplicate: a copy forced on with a fresh id is an enabled past one-off -> blocked.
        val duplicate = expired.copy(id = 0, createdAt = 0, enabled = true)
        assertTrue(SaveValidation.validateForSave(null, duplicate, now) is SaveValidation.Result.PastOnce)

        // Re-enabling an expired dated alarm (toggle on) is blocked until the date is edited.
        val reEnabled = expired.copy(enabled = true)
        assertTrue(SaveValidation.validateForSave(expired, reEnabled, now) is SaveValidation.Result.PastOnce)
    }

    // ---- D6: calendar edges, DST, a stale snooze, and a cancelled editor ----

    @Test
    fun d6LeapDayShortMonthDstStaleSnoozeAndCancelledEditor() {
        // Leap day in a future year is a valid calendar date and resolves to a future trigger.
        val leap = datedOnce(LocalDate.of(2028, 2, 29), h = 8, mi = 0)
        assertEquals(SaveValidation.Result.Ok, SaveValidation.validateForSave(null, leap, now))

        // A short-month edge: 31 Dec of a future year validates.
        val yearEnd = datedOnce(LocalDate.of(2027, 12, 31), h = 23, mi = 59)
        assertEquals(SaveValidation.Result.Ok, SaveValidation.validateForSave(null, yearEnd, now))

        // DST gap: 02:30 on 14 Mar 2027 does not exist in America/New_York (DST starts that day);
        // Schedule shifts it forward and the alarm is still a valid future one-off (no phantom).
        val dst = datedOnce(LocalDate.of(2027, 3, 14), h = 2, mi = 30)
        assertEquals(SaveValidation.Result.Ok, SaveValidation.validateForSave(null, dst, now))

        // A stale (expired) snooze on a past dated one-off is ignored; it is still rejected as past.
        val staleSnooze = datedOnce(LocalDate.of(2026, 1, 10)).copy(
            snoozedUntil = at(2026, 1, 11, 9, 0).toInstant().toEpochMilli(),
        )
        assertTrue(SaveValidation.validateForSave(null, staleSnooze, now) is SaveValidation.Result.PastOnce)

        // A cancelled editor (no draft to save) is not a validation concern; nothing is written.
        // validateForSave is only called with a concrete draft, so there is no path to reject here.
        assertEquals(SaveValidation.Result.Ok, SaveValidation.validateForSave(null, datedOnce(LocalDate.of(2027, 5, 5)), now))
    }
}