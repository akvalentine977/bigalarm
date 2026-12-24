package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.ImportRule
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
 * The import rule at the action boundary ([AlarmActions.importAlarms], deciding through
 * [ImportRule]): an import only ever adds. An alarm with an equivalent already stored is skipped,
 * switched off or not; nothing stored is changed or deleted; a past one-off arrives switched off;
 * the system alarms are re-registered once, and only when something was added. Runs against the
 * recording DAO behind the real [AlarmRepository] and a clock pinned at 22 Dec 2026 10:15.
 */
class AlarmImportTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, zone)

    private val dao = FakeAlarmDao()
    /** Writes and system-alarm calls land in the same list, so their order is visible. */
    private val events: MutableList<String> = dao.writes
    private val system = SequencedSystemAlarms(events)
    private val actions = AlarmActions(AlarmRepository(dao), system, origin = { TEST_ORIGIN }) { now }

    private fun millis(t: ZonedDateTime) = t.toInstant().toEpochMilli()

    private val walk = Alarm(name = "Walk", hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY), createdAt = 111)
    private val meds = Alarm(
        name = "Meds",
        hour = 21,
        minute = 0,
        repeat = Repeat(RepeatType.WEEKLY, daysMask = Repeat.MON_TO_FRI),
        vibrate = false,
        sound = true,
        snoozeMinutes = 4,
        ringUntilDismissed = true,
        createdAt = 222,
    )
    private val water = Alarm(
        name = "Water plants",
        hour = 9,
        minute = 0,
        repeat = Repeat(RepeatType.EVERY_N_DAYS, intervalDays = 3, anchorEpochDay = LocalDate.of(2026, 12, 1).toEpochDay()),
        createdAt = 333,
    )

    private fun stored(alarm: Alarm): Alarm {
        val id = dao.seed(AlarmEntity.from(alarm))
        return dao.row(id)!!.toAlarm()
    }

    private fun rows(): List<Alarm> = (1L..50L).mapNotNull { dao.row(it)?.toAlarm() }

    /** The stored rows without their ids, for comparing what an import added. */
    private fun withoutIds(alarms: List<Alarm>) = alarms.map { it.copy(id = 0) }

    @Test
    fun addsEveryAlarmToAnEmptyStoreKeepingCreatedAtWithNewIds() = runTest {
        val result = actions.importAlarms(listOf(walk.copy(id = 77), meds, water))
        assertEquals(ImportResult(added = 3, alreadyPresent = 0), result)
        assertEquals("rows", listOf(walk, meds, water), withoutIds(rows()))
        assertEquals("new ids", listOf(1L, 2L, 3L), rows().map { it.id })
        assertEquals("createdAt kept", listOf(111L, 222L, 333L), rows().map { it.createdAt })
    }

    @Test
    fun theSequenceIsOneUpsertOfANewRowPerAddedAlarmThenOneReschedule() = runTest {
        stored(walk)
        events.clear()
        actions.importAlarms(listOf(walk, meds, water))
        assertEquals("sequence", listOf("upsert 0", "upsert 0", "rescheduleAll"), events)
        assertEquals("nothing cancelled", emptyList<Long>(), system.cancelled)
    }

    @Test
    fun skipsAnEquivalentStoredAlarmEvenWhenSwitchedOffSnoozedOrCreatedAtAnotherTime() = runTest {
        stored(walk.copy(enabled = false, createdAt = 999, snoozedUntil = millis(now.plusMinutes(5))))
        val before = rows()
        val result = actions.importAlarms(listOf(walk))
        assertEquals(ImportResult(added = 0, alreadyPresent = 1), result)
        assertEquals("rows untouched", before, rows())
        assertEquals("no writes and no reschedule", emptyList<String>(), events)
    }

    @Test
    fun aDifferenceInAnyComparedFieldMakesItANewAlarm() = runTest {
        stored(meds)
        val variants = listOf(
            meds.copy(name = "meds"),
            meds.copy(hour = 22),
            meds.copy(minute = 1),
            meds.copy(repeat = meds.repeat.copy(type = RepeatType.DAILY)),
            meds.copy(repeat = meds.repeat.copy(daysMask = Repeat.WEEKEND)),
            meds.copy(repeat = meds.repeat.copy(intervalDays = 5)),
            meds.copy(repeat = meds.repeat.copy(anchorEpochDay = 1L)),
            meds.copy(vibrate = true),
            meds.copy(sound = false),
            meds.copy(snoozeMinutes = null),
            meds.copy(ringUntilDismissed = false),
        )
        for (variant in variants) {
            assertTrue("$variant counts as different from $meds", !ImportRule.equivalent(meds, variant))
        }
        val result = actions.importAlarms(variants)
        assertEquals(ImportResult(added = variants.size, alreadyPresent = 0), result)
    }

    @Test
    fun identicalAlarmsInsideOneFileAreAddedOnce() = runTest {
        val result = actions.importAlarms(listOf(walk, walk.copy(createdAt = 5, enabled = false), meds, walk))
        assertEquals(ImportResult(added = 2, alreadyPresent = 2), result)
        assertEquals("rows", listOf(walk, meds), withoutIds(rows()))
    }

    @Test
    fun aPastEnabledOneOffArrivesSwitchedOffWhileAFutureOneAndOthersStayAsTheyWere() = runTest {
        val past = Alarm(name = "Dentist", hour = 8, minute = 0, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = LocalDate.of(2026, 1, 10).toEpochDay()))
        val earlierToday = Alarm(name = "Call", hour = 10, minute = 15, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = LocalDate.of(2026, 12, 22).toEpochDay()))
        val future = Alarm(name = "Flight", hour = 6, minute = 0, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = LocalDate.of(2027, 3, 1).toEpochDay()))
        val undated = Alarm(name = "Nap", hour = 8, minute = 0, repeat = Repeat(RepeatType.ONCE))
        val futureOff = future.copy(name = "Flight back", enabled = false)
        val result = actions.importAlarms(listOf(past, earlierToday, future, undated, futureOff))
        assertEquals("nothing refused wholesale", ImportResult(added = 5, alreadyPresent = 0), result)
        val byName = rows().associateBy { it.name }
        assertFalse("past dated one-off stored off", byName.getValue("Dentist").enabled)
        assertFalse("one-off at exactly now stored off", byName.getValue("Call").enabled)
        assertTrue("future dated one-off stays on", byName.getValue("Flight").enabled)
        assertTrue("undated one-off (next occurrence) stays on", byName.getValue("Nap").enabled)
        assertFalse("a switched-off alarm stays off", byName.getValue("Flight back").enabled)
    }

    @Test
    fun aSnoozeInTheFileIsCleared() = runTest {
        actions.importAlarms(listOf(walk.copy(snoozedUntil = millis(now.plusMinutes(9)))))
        assertNull("snooze cleared", rows().single().snoozedUntil)
        assertEquals("all else kept", walk, rows().single().copy(id = 0))
    }

    @Test
    fun oneRescheduleWhenSomethingIsAddedAndNoneWhenNothingIs() = runTest {
        actions.importAlarms(listOf(walk, meds))
        assertEquals("first import", listOf("upsert 0", "upsert 0", "rescheduleAll"), events)
        events.clear()
        actions.importAlarms(listOf(walk, meds))
        assertEquals("second import of the same file", emptyList<String>(), events)
        actions.importAlarms(emptyList())
        assertEquals("an empty file", emptyList<String>(), events)
    }

    @Test
    fun importingTheSameFileTwiceAddsNothingTheSecondTime() = runTest {
        val file = listOf(walk, meds, water)
        assertEquals(ImportResult(added = 3, alreadyPresent = 0), actions.importAlarms(file))
        val afterFirst = rows()
        assertEquals(ImportResult(added = 0, alreadyPresent = 3), actions.importAlarms(file))
        assertEquals("rows after the second import", afterFirst, rows())
    }

    @Test
    fun existingRowsAreNeverChangedOrDeleted() = runTest {
        val snoozed = stored(water.copy(snoozedUntil = millis(now.plusMinutes(3))))
        val off = stored(meds.copy(enabled = false))
        val unrelated = stored(Alarm(name = "Unrelated", hour = 5, minute = 5, createdAt = 4))
        val before = rows()
        // The file has a switched-on copy of the switched-off alarm and an unsnoozed copy of the
        // snoozed one: neither may switch on, unsnooze or otherwise touch the stored rows.
        actions.importAlarms(listOf(meds.copy(enabled = true), water, walk))
        assertEquals("the stored rows, field by field", before, rows().filter { it.id in setOf(snoozed.id, off.id, unrelated.id) })
        assertEquals("only one row added", before.size + 1, rows().size)
        assertEquals("writes", listOf("upsert 0", "rescheduleAll"), events)
    }

    @Test
    fun thePlanShownBeforeImportIsWhatTheImportWrites() = runTest {
        stored(walk)
        val past = Alarm(
            name = "Dentist",
            hour = 8,
            minute = 0,
            repeat = Repeat(RepeatType.ONCE, anchorEpochDay = LocalDate.of(2026, 1, 10).toEpochDay()),
            createdAt = 444,
        )
        val file = listOf(walk, meds, past, meds)
        val plan = ImportRule.plan(rows(), file, now)
        assertEquals("already present (stored, or repeated in the file)", 2, plan.alreadyPresent)
        assertEquals("to add", listOf(meds, past.copy(enabled = false)), plan.toAdd)
        val result = actions.importAlarms(file)
        assertEquals(ImportResult(added = plan.toAdd.size, alreadyPresent = plan.alreadyPresent), result)
        assertEquals("rows", listOf(walk) + plan.toAdd, withoutIds(rows()))
    }
}
