package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmEntity
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The date guard at the action boundary (plan milestone 1, D2-D6): what [AlarmActions] writes,
 * cancels and reschedules for each user-facing store or switch-on, against a recording DAO behind
 * the real [AlarmRepository], a recording [SystemAlarms] and a clock the test moves.
 */
class AlarmActionsTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val today: LocalDate = LocalDate.of(2026, 12, 22)

    /** The clock [AlarmActions] reads; tests move it to show when it is sampled. */
    private var now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, zone)

    private val dao = FakeAlarmDao()
    private val system = RecordingSystemAlarms()
    private val actions = AlarmActions(AlarmRepository(dao), system, origin = { TEST_ORIGIN }) { now }

    private fun datedOnce(date: LocalDate, h: Int = 8, mi: Int = 0, enabled: Boolean = true, id: Long = 0) =
        Alarm(
            id = id,
            name = "Dentist",
            hour = h,
            minute = mi,
            enabled = enabled,
            repeat = Repeat(RepeatType.ONCE, anchorEpochDay = date.toEpochDay()),
            createdAt = if (id == 0L) 0 else 1,
        )

    /** Puts [alarm] in the table as if stored earlier; not counted as a write. */
    private fun stored(alarm: Alarm): Alarm {
        val id = dao.seed(AlarmEntity.from(alarm.copy(createdAt = 1)))
        return dao.row(id)!!.toAlarm()
    }

    private fun assertRefusedUntouched(what: String, result: WriteResult) {
        assertEquals("$what: result", WriteResult.PastDate, result)
        assertEquals("$what: database writes", emptyList<String>(), dao.writes)
        assertEquals("$what: cancels", emptyList<Long>(), system.cancels)
        assertEquals("$what: reschedules", 0, system.reschedules)
    }

    // ---- D2: first Save of a past dated one-off writes nothing; the corrected year saves one row ----

    @Test
    fun d2PastDateRefusedWithNothingWrittenThenCorrectedYearSavesExactlyOneRow() = runTest {
        val draft = datedOnce(LocalDate.of(2026, 1, 10))
        assertRefusedUntouched("first Save of 10 Jan 2026", actions.save(null, draft))
        assertEquals("rows after the refused Save", 0, dao.count)

        // The editor kept the draft; the user changes only the year.
        val corrected = draft.copy(repeat = draft.repeat.copy(anchorEpochDay = LocalDate.of(2027, 1, 10).toEpochDay()))
        val result = actions.save(null, corrected)
        assertTrue("second Save should succeed, was $result", result is WriteResult.Saved)
        assertEquals("rows after the corrected Save", 1, dao.count)
        val row = dao.row((result as WriteResult.Saved).id)!!.toAlarm()
        assertEquals("stored date", LocalDate.of(2027, 1, 10), LocalDate.ofEpochDay(row.repeat.anchorEpochDay!!))
        assertTrue("stored alarm should be on", row.enabled)
        assertEquals("reschedules after the one successful Save", 1, system.reschedules)
    }

    // ---- D3: strictly after now, to the minute; the clock is read when Save is pressed ----

    @Test
    fun d3SameDayTenFourteenAndTenFifteenRefusedTenSixteenSaved() = runTest {
        // now is 10:15:00 on 22 Dec 2026.
        assertRefusedUntouched("10:14 today", actions.save(null, datedOnce(today, 10, 14)))
        assertRefusedUntouched("10:15 today (equal to now)", actions.save(null, datedOnce(today, 10, 15)))
        val result = actions.save(null, datedOnce(today, 10, 16))
        assertTrue("10:16 today should be saved, was $result", result is WriteResult.Saved)
        assertEquals("rows", 1, dao.count)
    }

    @Test
    fun d3ClockIsSampledAtSaveNotWhenTheEditorOpened() = runTest {
        // The editor opens at 10:15:00 on a draft for 10:20 today: valid at that moment.
        val draft = datedOnce(today, 10, 20)
        // The user dawdles; Save is pressed at 10:20:01.
        now = ZonedDateTime.of(2026, 12, 22, 10, 20, 1, 0, zone)
        assertRefusedUntouched("draft that became past while editing", actions.save(null, draft))
    }

    @Test
    fun d3MidnightRolloverWhileEditing() = runTest {
        // Opened at 23:58 on 22 Dec for 23:59 that day; Save pressed at 00:00:30 on 23 Dec.
        now = ZonedDateTime.of(2026, 12, 22, 23, 58, 0, 0, zone)
        val draft = datedOnce(today, 23, 59)
        now = ZonedDateTime.of(2026, 12, 23, 0, 0, 30, 0, zone)
        assertRefusedUntouched("23:59 yesterday saved after midnight", actions.save(null, draft))
    }

    // ---- D4: a past interval anchor and an undated one-off are never refused ----

    @Test
    fun d4PastIntervalAnchorAndUndatedOnceSaveAndSwitchOn() = runTest {
        val interval = Alarm(
            name = "Water plants",
            hour = 9,
            minute = 0,
            repeat = Repeat(RepeatType.EVERY_N_DAYS, intervalDays = 3, anchorEpochDay = today.minusDays(1).toEpochDay()),
        )
        val undated = Alarm(name = "Pills", hour = 8, minute = 0, repeat = Repeat(RepeatType.ONCE))
        assertTrue("interval with yesterday's anchor", actions.save(null, interval) is WriteResult.Saved)
        assertTrue("undated 08:00 one-off", actions.save(null, undated) is WriteResult.Saved)
        assertEquals("rows", 2, dao.count)

        // Switched off, both may be switched back on from the list.
        val offInterval = stored(interval.copy(enabled = false))
        val offUndated = stored(undated.copy(enabled = false))
        assertTrue("switch on interval", actions.setEnabled(offInterval.id, true) is WriteResult.Saved)
        assertTrue("switch on undated", actions.setEnabled(offUndated.id, true) is WriteResult.Saved)
        assertTrue("interval row on", dao.row(offInterval.id)!!.enabled)
        assertTrue("undated row on", dao.row(offUndated.id)!!.enabled)
    }

    // ---- D5: unchanged disabled expired stays off; changed, Duplicate and switch-on are refused ----

    @Test
    fun d5UnchangedDisabledExpiredSavesAndStaysOff() = runTest {
        val expired = stored(datedOnce(LocalDate.of(2026, 1, 10), enabled = false))
        val result = actions.save(expired, expired.copy())
        assertTrue("untouched Save of a switched-off expired alarm is not an error, was $result", result is WriteResult.Saved)
        assertFalse("it stays off", dao.row(expired.id)!!.enabled)
        assertEquals("rows", 1, dao.count)
    }

    @Test
    fun d5ChangedDisabledExpiredRefused() = runTest {
        val expired = stored(datedOnce(LocalDate.of(2026, 1, 10), enabled = false))
        assertRefusedUntouched("changed switched-off expired alarm", actions.save(expired, expired.copy(name = "Changed")))
        assertEquals("stored row unchanged", expired, dao.row(expired.id)!!.toAlarm())
    }

    @Test
    fun d5DuplicateOfExpiredRefused() = runTest {
        val expired = stored(datedOnce(LocalDate.of(2026, 1, 10), enabled = false))
        assertRefusedUntouched("Duplicate of an expired one-off", actions.duplicate(expired))
        assertEquals("rows", 1, dao.count)
    }

    @Test
    fun d5SwitchOnOfExpiredRefusedButSwitchOffAlwaysWorks() = runTest {
        val expired = stored(datedOnce(LocalDate.of(2026, 1, 10), enabled = false))
        assertRefusedUntouched("switch-on of an expired one-off", actions.setEnabled(expired.id, true))
        assertFalse("switch stays off", dao.row(expired.id)!!.enabled)

        // An expired one-off the scheduler has not yet switched off can always be switched off.
        val stillOn = stored(datedOnce(LocalDate.of(2026, 1, 11), enabled = true))
        assertTrue("switch-off is never refused", actions.setEnabled(stillOn.id, false) is WriteResult.Saved)
        assertFalse("row is off", dao.row(stillOn.id)!!.enabled)
        // Plan milestone 3, item 2: the list's switch is a user change; see AlarmActionsCharacterizationTest.
        assertEquals("writes", listOf("setEnabledByUser ${stillOn.id} false"), dao.writes)
    }

    @Test
    fun d5DuplicateOfFutureAlarmStoresOneNewSwitchedOnRow() = runTest {
        val source = stored(datedOnce(LocalDate.of(2027, 1, 10), enabled = false))
        val result = actions.duplicate(source)
        assertTrue("Duplicate of a future one-off, was $result", result is WriteResult.Saved)
        val copy = dao.row((result as WriteResult.Saved).id)!!
        assertTrue("copy has a new id", copy.id != source.id)
        assertTrue("copy is on", copy.enabled)
        assertEquals("rows", 2, dao.count)
    }

    // ---- D6: a stale snooze is ignored; Save still clears snoozes and turns changed alarms on ----

    @Test
    fun d6PendingSnoozeDoesNotStandInForAPastDate() = runTest {
        // Rang at 08:00 today and was snoozed to 10:20; the date itself has passed.
        val snoozedUntil = ZonedDateTime.of(2026, 12, 22, 10, 20, 0, 0, zone).toInstant().toEpochMilli()
        val snoozed = stored(datedOnce(today, 8, 0).copy(snoozedUntil = snoozedUntil))
        assertRefusedUntouched("Save of a past one-off with a pending snooze", actions.save(snoozed, snoozed.copy()))
        assertEquals("snooze left as it was", snoozedUntil, dao.row(snoozed.id)!!.snoozedUntil)
    }

    @Test
    fun d6SaveClearsSnoozeAndTurnsAChangedOffAlarmOn() = runTest {
        val snoozedUntil = ZonedDateTime.of(2026, 12, 22, 10, 20, 0, 0, zone).toInstant().toEpochMilli()
        val off = stored(datedOnce(LocalDate.of(2027, 1, 10), enabled = false).copy(snoozedUntil = snoozedUntil))
        val result = actions.save(off, off.copy(name = "Dentist, early"))
        assertTrue("Save of a changed future alarm, was $result", result is WriteResult.Saved)
        val row = dao.row(off.id)!!
        assertNull("Save clears the snooze", row.snoozedUntil)
        assertTrue("a changed switched-off alarm turns on", row.enabled)
        assertEquals("writes", listOf("upsert ${off.id}"), dao.writes)
    }

    // ---- Bookkeeping is never refused ----

    @Test
    fun snoozeAndDeleteOfExpiredOneOffAreNotGuarded() = runTest {
        val expired = stored(datedOnce(LocalDate.of(2026, 1, 10), enabled = true))
        actions.snooze(expired.id, 5)
        assertEquals("snooze wrote", listOf("setSnoozed ${expired.id}"), dao.writes)
        actions.delete(expired.id)
        assertEquals("delete cancelled the system alarm", listOf(expired.id), system.cancels)
        assertEquals("rows after delete", 0, dao.count)
    }
}
