package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.RingEffect
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.RingOutcome
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Plan milestone 4, item 2, on the JVM: the phone's writes and ringing go through the shared
 * AlarmScheduler, AlarmActions and RingCoordinator, wired as the phone wires them ([PhoneAlarms]),
 * and reach the system only through [ExactRegistry] (here over [FakeAlarmClock], which keeps
 * registrations as AlarmManager does). Each alarm that will ring has exactly one exact registration
 * at its next time; a switched-off or deleted alarm has none (the cancellation is proven on the
 * registry, not inferred); refused exact alarms register nothing at all (no inexact fallback) and
 * the alarm says "needs permission"; and the shared rules decide what happens across a time-zone
 * change, a clock change, a ring and an alarm whose time passed while the phone was off.
 */
class PhoneSchedulingTest {

    private val dao = MemoryAlarmDao()
    private val repository = AlarmRepository(dao)
    private val denver: ZoneId = ZoneId.of("America/Denver")
    private var now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, denver)
    private val system = FakeAlarmClock()
    private var uuids = 0
    private val alarms = PhoneAlarms(
        repository,
        system,
        origin = { "phone-test-origin" },
        ringMillis = { WINDOW },
        clock = { now },
        newUuid = { "5c4e0000-0000-4000-8000-%012d".format(++uuids) },
    )
    private val defaults = NewAlarmDefaults(vibrate = true, sound = false, ringUntilDismissed = false)

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int, zone: ZoneId = denver): Long =
        ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()

    private suspend fun save(name: String, hour: Int, minute: Int, repeat: Repeat = Repeat(RepeatType.DAILY)): Long {
        val draft = AlarmDraft.new(now, defaults).update { it.copy(name = name, hour = hour, minute = minute, repeat = repeat) }
        return (alarms.writes.save(draft) as SaveOutcome.Saved).id
    }

    private suspend fun uuid(id: Long): String = repository.getStored(id)!!.identity.uuid

    private suspend fun status(id: Long): AlarmStatus {
        val u = uuid(id)
        return AlarmStatuses.of(repository.get(id)!!, repository.registrations()[u], alarms.ledger.records.value[u])
    }

    private suspend fun keyOf(id: Long): AttemptKey = system.of(uuid(id)).keys.single()

    @Test
    fun aSavedAlarmIsRegisteredExactlyOnceAtItsNextTime() = runTest {
        val id = save("Feed the fish", 7, 30)
        assertEquals("one exact registration, tomorrow 07:30", listOf(at(2026, 12, 23, 7, 30)), system.of(uuid(id)).values.toList())
        assertEquals(AlarmStatus(ScheduleState.SCHEDULED, at(2026, 12, 23, 7, 30)), status(id))
    }

    @Test
    fun switchingAnAlarmOffCancelsItsRegistration() = runTest {
        val id = save("Water the plants", 7, 30)
        val u = uuid(id)
        alarms.writes.setEnabled(id, false)
        assertEquals("no registration left on the system", emptyMap<AttemptKey, Long>(), system.of(u))
        assertNull("none recorded either", repository.registrations()[u])
        assertEquals(ExactOutcome.CANCELLED, alarms.ledger.records.value[u]?.outcome)
        assertEquals(ScheduleState.OFF, status(id).state)
    }

    @Test
    fun deletingAnAlarmCancelsItsRegistration() = runTest {
        val id = save("Bins out", 19, 0)
        val u = uuid(id)
        alarms.writes.delete(id)
        assertEquals(emptyMap<AttemptKey, Long>(), system.of(u))
        assertNull(repository.registrations()[u])
        assertEquals(ExactOutcome.CANCELLED, alarms.ledger.records.value[u]?.outcome)
    }

    @Test
    fun aChangedTimeMovesTheOneRegistration() = runTest {
        val id = save("Stretch", 7, 30)
        val draft = alarms.writes.open(id)!!.update { it.copy(hour = 8, minute = 5) }
        alarms.writes.save(draft)
        assertEquals(listOf(at(2026, 12, 23, 8, 5)), system.of(uuid(id)).values.toList())
    }

    @Test
    fun refusedExactAlarmsRegisterNothingAndTheAlarmNeedsPermission() = runTest {
        system.allowed = false
        val id = save("Call the vet", 7, 30)
        assertTrue("nothing registered, exactly or otherwise: ${system.calls}", system.registered.isEmpty())
        assertTrue("setAlarmClock not even tried while refused: ${system.calls}", system.calls.none { it.startsWith("setAlarmClock") })
        assertEquals(ScheduleState.NEEDS_PERMISSION, status(id).state)
        assertTrue(alarms.ledger.anyRefused)
    }

    @Test
    fun aSecurityExceptionFromTheSystemIsNeedsPermissionNotScheduled() = runTest {
        system.refuseWith = SecurityException("exact alarms not allowed")
        val id = save("Pay the rent", 9, 0)
        assertTrue(system.registered.isEmpty())
        assertEquals(ScheduleState.NEEDS_PERMISSION, status(id).state)
    }

    @Test
    fun permissionGivenBackRegistersOnTheNextReconcileWithoutReinstalling() = runTest {
        system.allowed = false
        val id = save("Read a chapter", 21, 0)
        system.allowed = true
        alarms.scheduler.rescheduleAll()
        assertEquals(listOf(at(2026, 12, 22, 21, 0)), system.of(uuid(id)).values.toList())
        assertEquals(ScheduleState.SCHEDULED, status(id).state)
        assertFalse(alarms.ledger.anyRefused)
    }

    @Test
    fun aTimeZoneChangeMovesTheRegistrationToTheSameWallClockTime() = runTest {
        val id = save("Morning tea", 7, 30)
        val berlin = ZoneId.of("Europe/Berlin")
        now = now.withZoneSameInstant(berlin) // 18:15 in Berlin
        alarms.scheduler.rescheduleAll()
        assertEquals(listOf(at(2026, 12, 23, 7, 30, berlin)), system.of(uuid(id)).values.toList())
    }

    @Test
    fun aClockSetForwardPastAnAlarmIsRegisteredForItsNextDay() = runTest {
        // Only the reconcile. On the emulator AlarmManager also delivers the skipped registration at
        // once after the jump; the shared reducer reports that missed (see the next test).
        val id = save("Check the post", 11, 0)
        now = ZonedDateTime.of(2026, 12, 22, 12, 0, 0, 0, denver) // an hour past it, beyond the window
        alarms.scheduler.rescheduleAll()
        assertEquals(listOf(at(2026, 12, 23, 11, 0)), system.of(uuid(id)).values.toList())
    }

    @Test
    fun theSkippedDeliveryAfterAClockSetForwardIsMissedNotRung() = runTest {
        val id = save("Check the post", 11, 0)
        val key = keyOf(id)
        now = ZonedDateTime.of(2026, 12, 22, 12, 0, 0, 0, denver) // an hour past it, beyond the window
        alarms.scheduler.rescheduleAll()
        // AlarmManager delivers the skipped registration after the jump: reported missed, never rung.
        val step = alarms.coordinator.dispatch { RingEvent.Due(key, it) }
        assertEquals(RingOutcome.Late, step.outcome)
        assertEquals(listOf(RingEffect.PostMissed(key)), step.effects.filterIsInstance<RingEffect.PostMissed>())
        assertTrue("nothing starts: ${step.effects}", step.effects.none { it is RingEffect.StartOutput || it is RingEffect.ShowNotification || it is RingEffect.OpenScreen })
        assertEquals("tomorrow is registered", listOf(at(2026, 12, 23, 11, 0)), system.of(uuid(id)).values.toList())
        assertTrue("its switch stays on", repository.get(id)!!.enabled)
        assertEquals(ScheduleState.SCHEDULED, status(id).state)
    }

    @Test
    fun aDeliveryLateWithinTheRingLengthStillRings() = runTest {
        val id = save("Take the pills", 10, 30)
        val key = keyOf(id)
        now = ZonedDateTime.of(2026, 12, 22, 10, 34, 59, 0, denver) // within the five-minute window
        assertEquals(RingOutcome.Accepted, alarms.coordinator.dispatch { RingEvent.Due(key, it) }.outcome)
        now = ZonedDateTime.of(2026, 12, 22, 10, 35, 0, 0, denver)
        assertEquals(RingOutcome.Dismissed, alarms.coordinator.dispatch { RingEvent.UserDismiss(key, it) }.outcome)
    }

    @Test
    fun aDailyAlarmThatRangAndWasDismissedIsRegisteredForTomorrow() = runTest {
        val id = save("Wake up", 10, 20)
        val key = keyOf(id)
        now = ZonedDateTime.of(2026, 12, 22, 10, 20, 0, 0, denver)
        assertEquals(RingOutcome.Accepted, alarms.coordinator.dispatch { RingEvent.Due(key, it) }.outcome)
        assertEquals(RingOutcome.Dismissed, alarms.coordinator.dispatch { RingEvent.UserDismiss(key, it) }.outcome)
        assertEquals(listOf(at(2026, 12, 23, 10, 20)), system.of(uuid(id)).values.toList())
    }

    @Test
    fun aSnoozeIsRegisteredAsItsOwnAttemptOnce() = runTest {
        val id = save("Tea is ready", 10, 20)
        val key = keyOf(id)
        now = ZonedDateTime.of(2026, 12, 22, 10, 20, 5, 0, denver)
        alarms.coordinator.dispatch { RingEvent.Due(key, it) }
        alarms.coordinator.dispatch { RingEvent.UserSnooze(key, 1, it) }
        val registered = system.of(uuid(id))
        assertEquals("the snooze's round, one minute on", listOf(1), registered.keys.map { it.round })
        assertEquals(now.toInstant().toEpochMilli() + 60_000L, registered.values.single())
    }

    @Test
    fun aOneOffRingsOnceAndNothingIsRegisteredAfterIt() = runTest {
        val id = save("Parcel pickup", 10, 20, Repeat(RepeatType.ONCE))
        val key = keyOf(id)
        now = ZonedDateTime.of(2026, 12, 22, 10, 20, 0, 0, denver)
        alarms.coordinator.dispatch { RingEvent.Due(key, it) }
        alarms.coordinator.dispatch { RingEvent.UserDismiss(key, it) }
        assertTrue("nothing registered after it: ${system.registered}", system.of(uuid(id)).isEmpty())
        assertFalse("shown as off", repository.get(id)!!.enabled)
        assertEquals(ScheduleState.OFF, status(id).state)
    }

    @Test
    fun aOneOffWhoseTimePassedWhileThePhoneWasOffIsExpiredNotRungLate() = runTest {
        val day = LocalDate.of(2026, 12, 22).toEpochDay()
        val id = save("Dentist", 10, 30, Repeat(RepeatType.ONCE, anchorEpochDay = day))
        // The phone was off from 10:25 to 11:00: the first reconcile after the unlock.
        now = ZonedDateTime.of(2026, 12, 22, 11, 0, 0, 0, denver)
        alarms.scheduler.rescheduleAll()
        assertTrue(system.of(uuid(id)).isEmpty())
        assertFalse("shown as off: it was not rung", repository.get(id)!!.enabled)
    }

    @Test
    fun anAlarmDueMinutesBeforeTheUnlockIsStillRegisteredAtItsOwnTime() = runTest {
        val id = save("Take the pills", 10, 30)
        // Unlocked two minutes after it was due, within its ring time: delivered at once.
        now = ZonedDateTime.of(2026, 12, 22, 10, 32, 0, 0, denver)
        alarms.scheduler.rescheduleAll()
        assertEquals(listOf(at(2026, 12, 22, 10, 30)), system.of(uuid(id)).values.toList())
    }

    @Test
    fun twoAlarmsInTheSameMinuteAreTwoRegistrations() = runTest {
        val a = save("Twin one", 7, 30)
        val b = save("Twin two", 7, 30)
        assertEquals(2, system.registered.size)
        assertEquals(system.of(uuid(a)).values.toList(), system.of(uuid(b)).values.toList())
        assertTrue("each by its own key", keyOf(a) != keyOf(b))
    }

    @Test
    fun theWritesRegisterThroughTheSharedSchedulerOnItsOneLock() = runTest {
        assertSame("the writes' registry is the shared scheduler", alarms.scheduler, alarms.systemAlarms)
        // While the lock is held (as a ringing decision holds it), a write waits and registers nothing.
        alarms.scheduler.lock.lock()
        val write = launch { save("Waits its turn", 7, 30) }
        testScheduler.runCurrent()
        assertFalse(write.isCompleted)
        assertTrue(system.registered.isEmpty())
        alarms.scheduler.lock.unlock()
        write.join()
        assertEquals(1, system.registered.size)
    }

    private companion object {
        const val WINDOW = 5 * 60_000L
    }
}
