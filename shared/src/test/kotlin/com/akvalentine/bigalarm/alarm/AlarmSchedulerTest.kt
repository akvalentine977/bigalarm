package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmEntity
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The scheduling rule of [AlarmScheduler] (which alarms are registered, at what instant, and which
 * are cancelled or switched off) and, through [AlarmActions], what is registered after each user
 * action. Runs against the fake DAO and a [FakeExactAlarms] that keeps registrations by alarm id.
 * The same rule on a device, with the real AlarmManager, is covered by the app's
 * `AlarmSchedulerCharacterizationTest`.
 */
class AlarmSchedulerTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")

    /** Tuesday 22 Dec 2026, 10:15. Tests move it to show when it is read. */
    private var now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, zone)

    private val dao = FakeAlarmDao()
    private val repository = AlarmRepository(dao)
    private val exact = FakeExactAlarms()
    private val scheduler = AlarmScheduler(repository, exact) { now }
    private val actions = AlarmActions(repository, scheduler, origin = { TEST_ORIGIN }) { now }

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone)

    private var seeded = 0

    /** Puts [alarm] in the table as if stored earlier, with an identity of its own (registrations are by uuid). */
    private fun stored(alarm: Alarm): Long {
        val uuid = "5eed0000-0000-4000-8000-" + (++seeded).toString().padStart(12, '0')
        return dao.seed(AlarmEntity.from(alarm.copy(createdAt = 1), AlarmIdentity(uuid, 1, 1, TEST_ORIGIN, null)))
    }

    private val daily = Alarm(name = "Walk", hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY))

    @Test
    fun eachAlarmThatWillRingIsRegisteredAtItsNextTriggerUnderItsOwnId() = runTest {
        val walk = stored(daily)
        val friday = stored(
            Alarm(name = "Bins", hour = 6, minute = 0, repeat = Repeat(RepeatType.WEEKLY, daysMask = Repeat.bit(DayOfWeek.FRIDAY))),
        )
        val snoozedOff = stored(
            Alarm(name = "Pills", hour = 10, minute = 0, enabled = false, snoozedUntil = at(2026, 12, 22, 10, 25).toInstant().toEpochMilli()),
        )
        scheduler.rescheduleAll()
        assertEquals(
            mapOf(
                walk to at(2026, 12, 23, 7, 30),
                friday to at(2026, 12, 25, 6, 0),
                snoozedOff to at(2026, 12, 22, 10, 25),
            ),
            exact.registered.toMap(),
        )
        assertEquals("nothing cancelled", emptyList<Long>(), exact.cancelled)
    }

    @Test
    fun aSwitchedOffAlarmIsCancelledAndLeftAsItIs() = runTest {
        stored(daily.copy(enabled = false))
        scheduler.rescheduleAll()
        // Plan milestone 3, item 3: a registration is cancelled by its key, and this alarm was never
        // registered, so there is nothing to cancel (the cancel of a registered one is
        // afterSwitchingOffOnlyThatAlarmIsCancelled).
        assertEquals(emptyList<Long>(), exact.cancelled)
        assertTrue(exact.registered.isEmpty())
        assertEquals("no write", emptyList<String>(), dao.writes)
        assertEquals("nothing recorded as registered", emptyMap<String, Any>(), dao.registrations)
    }

    @Test
    fun anExpiredOneOffIsCancelledAndSwitchedOff() = runTest {
        val expired = stored(
            Alarm(name = "Dentist", hour = 8, minute = 0, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = LocalDate.of(2026, 12, 21).toEpochDay())),
        )
        val walk = stored(daily)
        scheduler.rescheduleAll()
        // Plan milestone 3, item 5: scheduler expiry is local bookkeeping, not a disable edit, and is
        // stored apart from the user's switch. Nothing was registered for it, so nothing is cancelled.
        assertEquals("cancelled", emptyList<Long>(), exact.cancelled)
        val nominal = at(2026, 12, 21, 8, 0).toInstant().toEpochMilli()
        assertEquals("written", listOf("markConsumed ${dao.row(expired)!!.uuid.take(8)} 1 $nominal"), dao.writes)
        assertFalse("shown as off", dao.row(expired)!!.toAlarm().enabled)
        assertTrue("the user's switch is left on", dao.row(expired)!!.enabled)
        assertEquals(setOf(walk), exact.registered.keys)
    }

    @Test
    fun twoAlarmsInTheSameMinuteAreRegisteredSeparately() = runTest {
        val a = stored(daily.copy(name = "A"))
        val b = stored(daily.copy(name = "B"))
        scheduler.rescheduleAll()
        assertEquals(mapOf(a to at(2026, 12, 23, 7, 30), b to at(2026, 12, 23, 7, 30)), exact.registered.toMap())
    }

    @Test
    fun theClockIsReadAtEachReschedule() = runTest {
        val walk = stored(daily)
        now = at(2026, 12, 22, 7, 0)
        scheduler.rescheduleAll()
        assertEquals(at(2026, 12, 22, 7, 30), exact.registered[walk])
        // Plan milestone 3, item 3: "Persist due/reserved attempts so a reschedule during delivery
        // cannot skip that ring". At 07:30 the ring is due and not yet delivered, so it stays; once
        // its time is over (the auto-silence time, 5 minutes by default) the next one is registered.
        now = at(2026, 12, 22, 7, 30)
        scheduler.rescheduleAll()
        assertEquals(at(2026, 12, 22, 7, 30), exact.registered[walk])
        now = at(2026, 12, 22, 7, 36)
        scheduler.rescheduleAll()
        assertEquals(at(2026, 12, 23, 7, 30), exact.registered[walk])
    }

    // ---- What is registered after each user action, end to end through AlarmActions ----

    @Test
    fun afterSaveTheNewAlarmIsRegistered() = runTest {
        val id = (actions.save(null, daily) as WriteResult.Saved).id
        assertEquals(mapOf(id to at(2026, 12, 23, 7, 30)), exact.registered.toMap())
    }

    @Test
    fun afterAnEditTheOldTimeIsReplaced() = runTest {
        val id = stored(daily)
        scheduler.rescheduleAll()
        val original = dao.row(id)!!.toAlarm()
        actions.save(original, original.copy(hour = 11, minute = 0))
        assertEquals(mapOf(id to at(2026, 12, 22, 11, 0)), exact.registered.toMap())
    }

    @Test
    fun afterSwitchingOffOnlyThatAlarmIsCancelled() = runTest {
        val keep = stored(daily.copy(name = "Keep"))
        val off = stored(daily.copy(name = "Off"))
        scheduler.rescheduleAll()
        actions.setEnabled(off, false)
        assertEquals(listOf(off), exact.cancelled)
        assertEquals(setOf(keep), exact.registered.keys)
    }

    @Test
    fun afterDeleteOnlyThatAlarmIsCancelledAndTheRestStayRegistered() = runTest {
        val keep = stored(daily.copy(name = "Keep"))
        val gone = stored(daily.copy(name = "Gone", hour = 9))
        scheduler.rescheduleAll()
        actions.delete(gone)
        assertEquals(listOf(gone), exact.cancelled)
        assertEquals(mapOf(keep to at(2026, 12, 23, 7, 30)), exact.registered.toMap())
    }

    @Test
    fun afterSnoozeTheAlarmIsRegisteredAtTheSnoozeInstant() = runTest {
        // AlarmActions.snooze reads the injected clock (it read the system clock before part B of
        // milestone 3); the test's clock is near the system's so the alarm's time is plausible.
        now = ZonedDateTime.now(zone)
        val id = stored(daily.copy(hour = now.hour, minute = now.minute))
        actions.snooze(id, 5)
        val until = dao.row(id)!!.snoozedUntil!!
        assertEquals(Instant.ofEpochMilli(until), exact.registered[id]!!.toInstant())
    }
}
