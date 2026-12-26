package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.RejectReason
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.RingEffect
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.RingOutcome
import com.akvalentine.bigalarm.core.RingPolicy
import com.akvalentine.bigalarm.core.RingStep
import com.akvalentine.bigalarm.data.AlarmEntity
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * [RingCoordinator] with the real [AlarmScheduler] and [AlarmActions] over the recording DAO and a
 * [FakeExactAlarms] that keeps registrations by key (plan milestone 3, items 3 to 5): what a ring
 * writes and registers; that consumption is not a user disable; that the write after a ring never
 * brings back a deleted alarm; that a switch-off, a delete or an edit stops rings and cancels
 * snoozes through the same path; the interruption points of the gate (a change committed but not
 * registered, a ring decided but not played); and the retirement of the old registrations.
 */
class RingCoordinatorTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")
    private var now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 7, 0, 0, 0, zone)
    private fun at(h: Int, mi: Int, s: Int = 0, d: Int = 22) = ZonedDateTime.of(2026, 12, d, h, mi, s, 0, zone)
    private fun ms(t: ZonedDateTime) = t.toInstant().toEpochMilli()

    private val dao = FakeAlarmDao()
    private val repository = AlarmRepository(dao)
    private val exact = FakeExactAlarms()
    private val scheduler = AlarmScheduler(repository, exact) { now }
    private val coordinator = RingCoordinator(repository, scheduler, policy = { RingPolicy(5 * 60_000L) }, clock = { now })
    private val actions = AlarmActions(repository, scheduler, origin = { TEST_ORIGIN }, rings = coordinator) { now }

    /** What the ringing service was handed, in order. */
    private val delivered = mutableListOf<RingStep>()
    private val outputs: List<RingEffect> get() = delivered.flatMap { it.effects }

    init {
        coordinator.attach { step, _ -> delivered += step }
    }

    private var seeded = 0

    private fun stored(alarm: Alarm, generation: Long = 1): Long {
        val uuid = "c0de0000-0000-4000-8000-" + (++seeded).toString().padStart(12, '0')
        return dao.seed(AlarmEntity.from(alarm.copy(createdAt = 1), AlarmIdentity(uuid, 1, generation, TEST_ORIGIN, null)))
    }

    private fun uuid(id: Long) = dao.row(id)!!.uuid
    private fun keyAt(id: Long, t: ZonedDateTime, round: Int = 0) = AttemptKey(OccurrenceKey(uuid(id), dao.row(id)!!.generation, ms(t)), round)

    private val daily = Alarm(name = "Walk", hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY))
    private val oneOff = Alarm(name = "Nap", hour = 7, minute = 30, repeat = Repeat(RepeatType.ONCE))

    private suspend fun due(key: AttemptKey) = coordinator.dispatch { RingEvent.Due(key, it) }

    @Test
    fun aRingIsConsumedAndTheNextOccurrenceRegisteredUnderItsOwnKey() = runTest {
        val walk = stored(daily)
        scheduler.rescheduleAll()
        val key = exact.keyOf(walk)!!
        assertEquals(keyAt(walk, at(7, 30)), key)
        now = at(7, 30, 1)
        assertEquals(RingOutcome.Accepted, due(key).outcome)
        assertEquals("consumed through its instant", ms(at(7, 30)), dao.row(walk)!!.consumedThrough)
        assertEquals("one attempt, ringing", 1, dao.attemptRows.size)
        assertEquals("tomorrow is registered", mapOf(walk to at(7, 30, d = 23)), exact.registered)
        assertEquals("and recorded", keyAt(walk, at(7, 30, d = 23)), repository.registrations()[uuid(walk)]!!.key)
        assertTrue(outputs.contains(RingEffect.StartOutput(key)))
    }

    @Test
    fun consumptionLeavesTheUsersSwitchRevisionAndGenerationAsTheyWere() = runTest {
        val nap = stored(oneOff)
        scheduler.rescheduleAll()
        val before = dao.row(nap)!!
        now = at(7, 30)
        due(exact.keyOf(nap)!!)
        coordinator.dispatch { RingEvent.UserDismiss(keyAt(nap, at(7, 30)), it) }
        val row = dao.row(nap)!!
        assertTrue("the user's switch is still on", row.enabled)
        assertEquals("identity untouched", before.toIdentity(), row.toIdentity())
        assertFalse("but the list shows it off: it has rung", row.toAlarm().enabled)
        assertTrue("and nothing is registered for it", exact.registered.isEmpty())
        // The user switching it on again is a user change: a new generation, rings tomorrow.
        assertEquals(WriteResult.Saved(nap), actions.setEnabled(nap, true))
        assertTrue(dao.row(nap)!!.toAlarm().enabled)
        assertEquals(mapOf(nap to at(7, 30, d = 23)), exact.registered)
    }

    @Test
    fun aRescheduleWhileTheRingIsOnItsWayDoesNotSkipIt() = runTest {
        val walk = stored(daily)
        scheduler.rescheduleAll()
        val key = exact.keyOf(walk)!!
        // The system has fired 07:30; before the receiver's Due is decided the app is opened.
        now = at(7, 30).plusNanos(300_000_000)
        scheduler.rescheduleAll()
        assertEquals("still registered for 07:30", key, exact.keyOf(walk))
        assertEquals(RingOutcome.Accepted, due(key).outcome)
        assertEquals(1, outputs.count { it == RingEffect.StartOutput(key) })
    }

    @Test
    fun theWriteAfterARingNeverBringsBackAnAlarmDeletedMeanwhile() = runTest {
        val walk = stored(daily)
        scheduler.rescheduleAll()
        val key = exact.keyOf(walk)!!
        actions.delete(walk)
        now = at(7, 30)
        assertEquals(RingOutcome.Rejected(com.akvalentine.bigalarm.core.RejectReason.DELETED), due(key).outcome)
        assertEquals("not brought back", 0, dao.count)
        // Even if the ring had been decided before the delete: the consumption write is an update.
        assertEquals(0, dao.markConsumed(key.alarmUuid, key.generation, key.root.nominalAt))
        assertEquals(0, dao.count)
        assertTrue(exact.registered.isEmpty())
    }

    @Test
    fun switchOffDeleteAndEditStopTheRingAndCancelTheSnoozeThroughTheSamePath() = runTest {
        for (change in listOf("off", "delete", "edit")) {
            delivered.clear()
            val walk = stored(daily.copy(name = change))
            scheduler.rescheduleAll()
            now = at(7, 30)
            val key = exact.keyOf(walk)!!
            due(key)
            coordinator.dispatch { RingEvent.UserSnooze(key, 5, it) }
            val snoozeKey = keyAt(walk, at(7, 30), round = 1)
            assertEquals("$change: the snooze is registered", snoozeKey, exact.keyOf(walk))
            when (change) {
                "off" -> actions.setEnabled(walk, false)
                "delete" -> actions.delete(walk)
                else -> actions.save(dao.row(walk)!!.toAlarm(), dao.row(walk)!!.toAlarm().copy(hour = 9))
            }
            assertNull("$change: the snooze is no longer registered", exact.byKey[snoozeKey])
            assertEquals("$change: its delivery rings nothing", false, due(snoozeKey).outcome == RingOutcome.Accepted)
            now = at(7, 0)
        }
    }

    @Test
    fun aSwitchOffWhileRingingStopsItOnceAndTheQueuedOneRings() = runTest {
        val a = stored(daily.copy(name = "A"))
        val b = stored(daily.copy(name = "B"))
        scheduler.rescheduleAll()
        now = at(7, 30)
        val keyA = exact.keyOf(a)!!
        val keyB = exact.keyOf(b)!!
        due(keyA)
        due(keyB)
        actions.setEnabled(a, false)
        assertEquals(1, outputs.count { it == RingEffect.StopOutput(keyA) })
        assertTrue(outputs.contains(RingEffect.StartOutput(keyB)))
        assertEquals(1, dao.attemptRows.size)
    }

    @Test
    fun aChangeCommittedButNotRegisteredIsRegisteredOnceByTheStartupReconcile() = runTest {
        // The process died right after the database write, before AlarmManager was called.
        val walk = repository.store(daily, AlarmIdentity.first("d1ed0000-0000-4000-8000-000000000001", TEST_ORIGIN, null))
        assertTrue("nothing registered yet", exact.registered.isEmpty())
        // What BigAlarmApp does on every process start, twice for good measure.
        scheduler.rescheduleAll()
        scheduler.rescheduleAll()
        assertEquals("exactly one registration", 1, exact.byKey.size)
        assertEquals(mapOf(walk to at(7, 30)), exact.registered)
    }

    @Test
    fun aRingDecidedButNotPlayedIsPlayedOnceWhenTheServiceStartsAgain() = runTest {
        val walk = stored(daily)
        scheduler.rescheduleAll()
        now = at(7, 30)
        val key = exact.keyOf(walk)!!
        // Decided and persisted, but the process died before the service carried out the output:
        // decided here by a coordinator with no service attached, so the output went nowhere.
        val lost = RingCoordinator(repository, scheduler, policy = { RingPolicy(5 * 60_000L) }, clock = { now })
        lost.dispatch { RingEvent.Due(key, it) }
        assertTrue("nothing played", outputs.isEmpty())
        now = at(7, 31)
        val restarted = coordinator.dispatch { RingEvent.ServiceRestarted(it) }
        assertEquals(1, restarted.effects.count { it == RingEffect.StartOutput(key) })
        // A redelivery of the same ring after the restart rings nothing more.
        assertEquals(RingOutcome.Rejected(com.akvalentine.bigalarm.core.RejectReason.ALREADY_RINGING), due(key).outcome)
        assertEquals(1, outputs.count { it is RingEffect.StartOutput })
    }

    @Test
    fun aFailedDecisionWritesNothing() = runTest {
        val walk = stored(daily)
        scheduler.rescheduleAll()
        now = at(7, 30)
        dao.failNextApplyRing = IllegalStateException("disk full (injected)")
        try {
            due(exact.keyOf(walk)!!)
            fail("the decision should have failed")
        } catch (e: IllegalStateException) {
            assertEquals("disk full (injected)", e.message)
        }
        assertNull("not consumed", dao.row(walk)!!.consumedThrough)
        assertTrue("no attempt", dao.attemptRows.isEmpty())
        assertTrue("nothing played", outputs.isEmpty())
        // The same ring delivered again rings.
        assertEquals(RingOutcome.Accepted, due(exact.keyOf(walk)!!).outcome)
    }

    @Test
    fun theOldRegistrationsAreRetiredOnceBeforeAnyNewOneIsRegistered() = runTest {
        val walk = stored(daily)
        val off = stored(daily.copy(enabled = false))
        exact.legacy += listOf(walk, off)
        scheduler.rescheduleAll()
        assertEquals("retired first, then registered", listOf("retireLegacy 2 of 2", "set $walk ${at(7, 30)}"), exact.calls)
        assertTrue(exact.legacy.isEmpty())
        scheduler.rescheduleAll()
        assertEquals("only once per process", 1, exact.calls.count { it.startsWith("retireLegacy") })
    }

    @Test
    fun aMigratedSnoozeOfASwitchedOffOneOffRingsAtItsInstantUnderItsOwnKey() = runTest {
        // As version 2 left it and the migration made it: off, snoozed, the snooze its own occurrence.
        val until = at(7, 10)
        val id = dao.seed(
            AlarmEntity.from(oneOff.copy(enabled = false, createdAt = 1), AlarmIdentity("5a0e0000-0000-4000-8000-000000000001", 1, 1, TEST_ORIGIN, null))
                .copy(snoozedUntil = ms(until), snoozeRootAt = ms(until), snoozeRound = 1),
        )
        scheduler.rescheduleAll()
        val key = keyAt(id, until, round = 1)
        assertEquals(mapOf(id to until), exact.registered)
        assertEquals(key, exact.keyOf(id))
        now = until
        assertEquals(RingOutcome.Accepted, due(key).outcome)
        coordinator.dispatch { RingEvent.UserDismiss(key, it) }
        assertTrue("then nothing", exact.registered.isEmpty())
        assertFalse(dao.row(id)!!.enabled)
    }

    // ---- A delivery later than the late window: shown as missed, never rung (owner, 25 Dec 2026) ----

    private fun startsSomething() = outputs.filter {
        it is RingEffect.StartOutput || it is RingEffect.ShowNotification || it is RingEffect.OpenScreen || it is RingEffect.ScheduleTimeout
    }

    private fun missed(key: AttemptKey) = outputs.count { it == RingEffect.PostMissed(key) }

    @Test
    fun aLateDeliveryIsOneTransactionAndADailyAlarmMovesOnToTomorrowWithItsSwitchOn() = runTest {
        val walk = stored(daily)
        scheduler.rescheduleAll()
        val key = exact.keyOf(walk)!!
        now = at(7, 50) // twenty minutes past it; the window is five
        val before = dao.committedTransactions.size
        assertEquals(RingOutcome.Late, due(key).outcome)
        assertEquals(
            "one transaction, and only the consumption in it",
            listOf(listOf("markConsumed ${uuid(walk).take(8)} 1 ${ms(at(7, 30))}")),
            dao.committedTransactions.drop(before),
        )
        val row = dao.row(walk)!!
        assertEquals("consumed through its instant", ms(at(7, 30)), row.consumedThrough)
        assertTrue("the user's switch is still on", row.enabled)
        assertTrue("and the list shows it on", row.toAlarm().enabled)
        assertTrue("nothing due", dao.attemptRows.isEmpty())
        assertEquals("tomorrow is registered", mapOf(walk to at(7, 30, d = 23)), exact.registered)
        assertEquals("and recorded", keyAt(walk, at(7, 30, d = 23)), repository.registrations()[uuid(walk)]!!.key)
        assertEquals("reported missed once", 1, missed(key))
        assertEquals("nothing sounds, shows or opens", emptyList<RingEffect>(), startsSomething())
        assertTrue("the service it started is stopped", outputs.contains(RingEffect.StopService))
    }

    @Test
    fun aOneOffDeliveredTooLateIsFinishedAndRegistersNothing() = runTest {
        val nap = stored(oneOff)
        scheduler.rescheduleAll()
        val key = exact.keyOf(nap)!!
        now = at(7, 50)
        assertEquals(RingOutcome.Late, due(key).outcome)
        val row = dao.row(nap)!!
        assertTrue("the user's switch is untouched", row.enabled)
        assertFalse("but the list shows it off: it is over", row.toAlarm().enabled)
        assertTrue("nothing registered", exact.registered.isEmpty())
        assertNull(repository.registrations()[uuid(nap)])
        assertEquals(1, missed(key))
        assertEquals(emptyList<RingEffect>(), startsSomething())
    }

    @Test
    fun aLateDeliveryDeliveredTwiceIsReportedMissedOnce() = runTest {
        val walk = stored(daily)
        scheduler.rescheduleAll()
        val key = exact.keyOf(walk)!!
        now = at(7, 50)
        assertEquals(RingOutcome.Late, due(key).outcome)
        now = at(7, 50, 1)
        assertEquals(RingOutcome.Rejected(RejectReason.CONSUMED), due(key).outcome)
        assertEquals(1, missed(key))
        assertEquals(mapOf(walk to at(7, 30, d = 23)), exact.registered)
    }

    @Test
    fun aLateDeliveryAfterTheReconcileMovedOnIsReportedMissedOnce() = runTest {
        val walk = stored(daily)
        scheduler.rescheduleAll()
        val key = exact.keyOf(walk)!!
        // The clock jumps past it, and the time-change reconcile runs before the system's delivery of it arrives.
        now = at(7, 50)
        scheduler.rescheduleAll()
        assertEquals("the reconcile moved on to tomorrow", keyAt(walk, at(7, 30, d = 23)), exact.keyOf(walk))
        assertNull("consuming nothing", dao.row(walk)!!.consumedThrough)
        assertTrue("and reporting nothing", outputs.isEmpty())
        assertEquals(RingOutcome.Late, due(key).outcome)
        assertEquals(1, missed(key))
        assertEquals("tomorrow stays registered", mapOf(walk to at(7, 30, d = 23)), exact.registered)
        assertEquals(RingOutcome.Rejected(RejectReason.CONSUMED), due(key).outcome)
        assertEquals(1, missed(key))
    }

    @Test
    fun aDatedOneOffTheReconcileExpiredStaysConsumedAndItsLateDeliveryPostsNothing() = runTest {
        // Kept as it was: the reconcile records a dated one-off older than the window as consumed and
        // reports nothing, and a delivery of a consumed occurrence is rejected. Such an occurrence is
        // never reported missed (see the README); the late rule does not change that.
        val day = LocalDate.of(2026, 12, 22).toEpochDay()
        val dentist = stored(oneOff.copy(repeat = Repeat(RepeatType.ONCE, anchorEpochDay = day)))
        scheduler.rescheduleAll()
        val key = exact.keyOf(dentist)!!
        now = at(7, 50)
        scheduler.rescheduleAll()
        assertEquals("expired by the reconcile", ms(at(7, 30)), dao.row(dentist)!!.consumedThrough)
        assertEquals(RingOutcome.Rejected(RejectReason.CONSUMED), due(key).outcome)
        assertEquals(0, missed(key))
    }

    @Test
    fun theReducersWindowIsTheSchedulersSoTheyNeverDisagree() = runTest {
        for (windowMinutes in listOf(2L, 20L)) {
            delivered.clear()
            val scheduler = AlarmScheduler(repository, exact, lateWindowMillis = { windowMinutes * 60_000L }) { now }
            // The ring length (5 minutes) differs from the scheduler's window on purpose.
            val coordinator = RingCoordinator(repository, scheduler, policy = { RingPolicy(5 * 60_000L) }, clock = { now })
            coordinator.attach { step, _ -> delivered += step }
            now = at(7, 0)
            val walk = stored(daily.copy(name = "window $windowMinutes"))
            scheduler.rescheduleAll()
            val key = exact.keyOf(walk)!!
            now = at(7, 40) // ten minutes late
            scheduler.rescheduleAll()
            val kept = exact.keyOf(walk) == key
            val outcome = coordinator.dispatch { RingEvent.Due(key, it) }.outcome
            assertEquals("window $windowMinutes min: kept $kept, outcome $outcome", kept, outcome == RingOutcome.Accepted)
            assertEquals("window $windowMinutes min", if (windowMinutes == 2L) RingOutcome.Late else RingOutcome.Accepted, outcome)
            coordinator.dispatch { RingEvent.UserDismiss(key, it) }
        }
    }
}
