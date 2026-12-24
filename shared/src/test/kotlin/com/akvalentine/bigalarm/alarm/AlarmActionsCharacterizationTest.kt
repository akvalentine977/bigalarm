package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmEntity
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * What [AlarmActions] does today for each accepted write, recorded before the code is split into
 * modules so that the split cannot change it unnoticed (plan milestone 2): the database writes and
 * the calls into [SystemAlarms], in one sequence, with the alarm id each one targets. The refusals
 * are pinned by [AlarmActionsTest]; this class covers the writes that go through.
 */
class AlarmActionsCharacterizationTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, zone)

    private val dao = FakeAlarmDao()
    /** Writes and system-alarm calls land in the same list, so their order is visible. */
    private val events: MutableList<String> = dao.writes
    private val system = SequencedSystemAlarms(events)
    private val actions = AlarmActions(AlarmRepository(dao), system) { now }

    private fun stored(alarm: Alarm): Alarm {
        val id = dao.seed(AlarmEntity.from(alarm.copy(createdAt = 1)))
        return dao.row(id)!!.toAlarm()
    }

    private val daily = Alarm(name = "Walk", hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY))
    private val snoozeMillis = ZonedDateTime.of(2026, 12, 22, 10, 25, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun saveOfANewAlarmWritesOnceThenReschedulesEverything() = runTest {
        val result = actions.save(null, daily)
        assertEquals("result", WriteResult.Saved(1), result)
        assertEquals("sequence", listOf("upsert 0", "rescheduleAll"), events)
        assertTrue("stored on", dao.row(1)!!.enabled)
    }

    @Test
    fun saveOfAnEditWritesThatRowThenReschedulesAndNeverCancelsDirectly() = runTest {
        stored(daily.copy(name = "Other"))
        val original = stored(daily.copy(snoozedUntil = snoozeMillis))
        actions.save(original, original.copy(hour = 8))
        assertEquals("sequence", listOf("upsert ${original.id}", "rescheduleAll"), events)
        assertNull("Save clears the pending snooze", dao.row(original.id)!!.snoozedUntil)
        assertEquals("new time stored", 8, dao.row(original.id)!!.hour)
    }

    @Test
    fun duplicateWritesANewRowThenReschedules() = runTest {
        val source = stored(daily.copy(enabled = false, snoozedUntil = snoozeMillis))
        val result = actions.duplicate(source)
        assertEquals("sequence", listOf("upsert 0", "rescheduleAll"), events)
        val copy = dao.row((result as WriteResult.Saved).id)!!
        assertTrue("copy is a new row", copy.id != source.id)
        assertTrue("copy is on", copy.enabled)
        assertNull("copy has no snooze", copy.snoozedUntil)
    }

    @Test
    fun switchOffWritesTheFlagThenReschedulesAndLeavesTheCancelToTheScheduler() = runTest {
        val alarm = stored(daily.copy(snoozedUntil = snoozeMillis))
        val result = actions.setEnabled(alarm.id, false)
        assertEquals("result", WriteResult.Saved(alarm.id), result)
        assertEquals("sequence", listOf("setEnabled ${alarm.id} false", "rescheduleAll"), events)
        assertNull("switching off clears the snooze", dao.row(alarm.id)!!.snoozedUntil)
    }

    @Test
    fun switchOnOfAFutureAlarmWritesTheFlagThenReschedules() = runTest {
        val alarm = stored(daily.copy(enabled = false))
        assertEquals("result", WriteResult.Saved(alarm.id), actions.setEnabled(alarm.id, true))
        assertEquals("sequence", listOf("setEnabled ${alarm.id} true", "rescheduleAll"), events)
    }

    @Test
    fun deleteCancelsExactlyThatAlarmThenDeletesItThenReschedulesTheRest() = runTest {
        val keep = stored(daily.copy(name = "Keep"))
        val gone = stored(daily.copy(name = "Gone"))
        actions.delete(gone.id)
        assertEquals("sequence", listOf("cancel ${gone.id}", "delete ${gone.id}", "rescheduleAll"), events)
        assertEquals("cancelled ids", listOf(gone.id), system.cancelled)
        assertEquals("the other alarm is untouched", keep, dao.row(keep.id)!!.toAlarm())
    }

    @Test
    fun snoozeStoresNowPlusTheGivenMinutesSwitchesOnAndReschedules() = runTest {
        // A one-off that has just fired is switched off; a snooze of it must still ring.
        val fired = stored(
            Alarm(name = "Pills", hour = 10, minute = 15, enabled = false, repeat = Repeat(RepeatType.ONCE)),
        )
        val before = System.currentTimeMillis()
        actions.snooze(fired.id, 7)
        val after = System.currentTimeMillis()
        assertEquals("sequence", listOf("setSnoozed ${fired.id}", "rescheduleAll"), events)
        val row = dao.row(fired.id)!!
        assertTrue("snooze switches the alarm on", row.enabled)
        val until = row.snoozedUntil!!
        assertTrue(
            "snoozed until now + 7 min (was ${until - before} ms after the call began)",
            until in (before + 7 * 60_000L)..(after + 7 * 60_000L),
        )
    }

    @Test
    fun aRefusedWriteBetweenTwoAcceptedOnesLeavesNoTrace() = runTest {
        actions.save(null, daily)
        val past = Alarm(
            name = "Dentist",
            hour = 8,
            minute = 0,
            repeat = Repeat(RepeatType.ONCE, anchorEpochDay = LocalDate.of(2026, 1, 10).toEpochDay()),
        )
        assertEquals(WriteResult.PastDate, actions.save(null, past))
        actions.setEnabled(1, false)
        assertEquals(
            "sequence",
            listOf("upsert 0", "rescheduleAll", "setEnabled 1 false", "rescheduleAll"),
            events,
        )
    }
}

/**
 * [SystemAlarms] that appends each call, with the alarm id it targets, to [log]. Given the fake
 * DAO's write list, the test sees writes and system-alarm calls in the order they happened.
 */
class SequencedSystemAlarms(private val log: MutableList<String>) : SystemAlarms {
    /** Ids passed to [cancel], in order. */
    val cancelled = mutableListOf<Long>()

    override suspend fun rescheduleAll() {
        log += "rescheduleAll"
    }

    override fun cancel(alarmId: Long) {
        cancelled += alarmId
        log += "cancel $alarmId"
    }
}
