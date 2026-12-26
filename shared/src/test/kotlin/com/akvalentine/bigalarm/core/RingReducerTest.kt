package com.akvalentine.bigalarm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [RingReducer], every event in every state an attempt can be in (plan milestone 3, item 4): not
 * due yet, active, queued behind another, over, and after a restart with only the persisted state.
 * Also rows R3 (two alarms in one minute, in both orders), R4 (dismiss against snooze, double taps,
 * competing snoozes) and R6 as far as it is local (switch-off, delete and edit while queued or
 * snoozed; a timeout is not a dismiss; ring-until-dismissed never times out), and the effects that
 * must happen exactly once. Pure: no clock but the events' own `now`.
 */
class RingReducerTest {

    private val minute = 60_000L
    private val t0 = 1_798_000_000_000L // a minute boundary in December 2026
    private val policy = RingPolicy(timeoutMillis = 5 * minute)

    private val uuidA = "aaaaaaaa-0000-4000-8000-000000000001"
    private val uuidB = "bbbbbbbb-0000-4000-8000-000000000002"

    private fun def(uuid: String, generation: Long = 3, alarm: Alarm = Alarm(repeat = Repeat(RepeatType.DAILY)), consumed: Long? = null, snooze: PendingSnooze? = null) =
        RingDefinition(id = if (uuid == uuidA) 1 else 2, uuid = uuid, generation = generation, alarm = alarm, consumedThrough = consumed, snooze = snooze)

    private fun key(uuid: String, at: Long = t0, round: Int = 0, generation: Long = 3) = AttemptKey(OccurrenceKey(uuid, generation, at), round)

    private val a = key(uuidA)
    private val b = key(uuidB)

    private fun state(vararg defs: RingDefinition, attempts: List<Attempt> = emptyList()) = RingState(defs.associateBy { it.uuid }, attempts)

    private val both = state(def(uuidA), def(uuidB))

    /** Runs [events] from [start], each step's state feeding the next; returns every step. */
    private fun run(start: RingState, vararg events: RingEvent): List<RingStep> {
        var s = start
        return events.map { e -> RingReducer.reduce(s, e, policy).also { s = it.state } }
    }

    private fun List<RingStep>.effects() = flatMap { it.effects }
    private fun List<RingStep>.last() = this[size - 1].state

    private fun count(effects: List<RingEffect>, what: (RingEffect) -> Boolean) = effects.count(what)

    // ---- Due: before the ring ----

    @Test
    fun aDueAttemptStartsRingingWithEverythingOnceAndIsConsumedAtOnce() {
        val step = RingReducer.reduce(both, RingEvent.Due(a, t0), policy)
        assertEquals(RingOutcome.Accepted, step.outcome)
        assertEquals(
            listOf(
                RingEffect.PersistConsumed(a),
                RingEffect.PersistAttempt(Attempt(a, t0, active = true, startedAt = t0, seq = 1)),
                RingEffect.StartOutput(a),
                RingEffect.ShowNotification(a),
                RingEffect.OpenScreen(a),
                RingEffect.ScheduleTimeout(a, t0 + 5 * minute),
                RingEffect.Publish(a, 0),
            ),
            step.effects,
        )
        assertEquals("consumed through its own instant", t0, step.state.definitions[uuidA]!!.consumedThrough)
        assertEquals(a, step.state.active!!.key)
    }

    @Test
    fun theKeyIsTheRegisteredOneNeverTheArrivalTime() {
        // Delivered 40 s late: the attempt and its consumption still carry the registered instant.
        val step = RingReducer.reduce(both, RingEvent.Due(a, t0 + 40_000), policy)
        assertEquals(a, step.state.active!!.key)
        assertEquals(t0, step.state.active!!.dueAt)
        assertEquals(t0, step.state.definitions[uuidA]!!.consumedThrough)
        assertEquals("but it rings its full time from when it started", t0 + 40_000 + 5 * minute, (step.effects.single { it is RingEffect.ScheduleTimeout } as RingEffect.ScheduleTimeout).at)
    }

    @Test
    fun aRedeliveredDueDoesNotRingTwiceWhileRingingQueuedOrAfterwards() {
        val ringing = run(both, RingEvent.Due(a, t0), RingEvent.Due(a, t0 + 1000))
        assertEquals(RingOutcome.Rejected(RejectReason.ALREADY_RINGING), ringing[1].outcome)
        assertEquals("nothing but the first", emptyList<RingEffect>(), ringing[1].effects)
        val queued = run(both, RingEvent.Due(a, t0), RingEvent.Due(b, t0), RingEvent.Due(b, t0 + 1000))
        assertEquals(RingOutcome.Rejected(RejectReason.ALREADY_RINGING), queued[2].outcome)
        val after = run(both, RingEvent.Due(a, t0), RingEvent.UserDismiss(a, t0 + minute), RingEvent.Due(a, t0 + 2 * minute))
        assertEquals(RingOutcome.Rejected(RejectReason.CONSUMED), after[2].outcome)
        assertEquals(1, count(after.effects()) { it is RingEffect.StartOutput })
    }

    @Test
    fun aDueForASupersededGenerationADeletedOrDisabledAlarmOrAConsumedOccurrenceIsRejected() {
        fun outcome(s: RingState, k: AttemptKey) = RingReducer.reduce(s, RingEvent.Due(k, t0), policy).outcome
        assertEquals(RingOutcome.Rejected(RejectReason.SUPERSEDED), outcome(state(def(uuidA, generation = 4)), a))
        assertEquals(RingOutcome.Rejected(RejectReason.DELETED), outcome(state(def(uuidB)), a))
        assertEquals(RingOutcome.Rejected(RejectReason.DISABLED), outcome(state(def(uuidA, alarm = Alarm(enabled = false, repeat = Repeat(RepeatType.DAILY)))), a))
        assertEquals(RingOutcome.Rejected(RejectReason.CONSUMED), outcome(state(def(uuidA, consumed = t0)), a))
        assertEquals("an earlier occurrence than one consumed", RingOutcome.Rejected(RejectReason.CONSUMED), outcome(state(def(uuidA, consumed = t0 + minute)), a))
        val oneOff = Alarm(repeat = Repeat(RepeatType.ONCE))
        assertEquals("a finished one-off", RingOutcome.Rejected(RejectReason.CONSUMED), outcome(state(def(uuidA, alarm = oneOff, consumed = t0 - 86_400_000)), a))
        assertEquals("a snooze that is not the pending one", RingOutcome.Rejected(RejectReason.CONSUMED), outcome(state(def(uuidA)), key(uuidA, round = 1)))
        assertEquals("an occurrence still ahead", RingOutcome.Rejected(RejectReason.NOT_DUE), outcome(state(def(uuidA)), key(uuidA, at = t0 + 2 * minute)))
        for (s in listOf(state(def(uuidA, generation = 4)), state(def(uuidA, consumed = t0)))) {
            assertEquals("a rejection writes nothing", emptyList<RingEffect>(), RingReducer.reduce(s, RingEvent.Due(a, t0), policy).effects.filter { it.persistent })
        }
    }

    @Test
    fun aRejectedDueWithNothingRingingStopsTheServiceItStarted() {
        val step = RingReducer.reduce(state(def(uuidA, consumed = t0)), RingEvent.Due(a, t0), policy)
        assertEquals(listOf(RingEffect.StopService), step.effects)
    }

    @Test
    fun aDisabledOneOffStillRingsItsPendingSnooze() {
        // Plan item 2: valid pending snoozes of switched-off one-offs are kept.
        val snooze = key(uuidA, at = t0 - 10 * minute, round = 1)
        val s = state(def(uuidA, alarm = Alarm(enabled = false, repeat = Repeat(RepeatType.ONCE)), snooze = PendingSnooze(snooze, t0)))
        val step = RingReducer.reduce(s, RingEvent.Due(snooze, t0), policy)
        assertEquals(RingOutcome.Accepted, step.outcome)
        assertNull("the snooze is consumed", step.state.definitions[uuidA]!!.snooze)
    }

    // ---- Due: delivered late (the owner's decision of 25 Dec 2026: later than the window is missed) ----

    private val window = policy.lateWindowMillis

    /** What a ring that starts sounds, shows or opens; none of it may come from a late delivery. */
    private fun startsSomething(effects: List<RingEffect>) =
        effects.filter { it is RingEffect.StartOutput || it is RingEffect.ShowNotification || it is RingEffect.OpenScreen || it is RingEffect.ScheduleTimeout }

    @Test
    fun theLateWindowIsTheRingLengthUnlessTheSchedulerSaysOtherwise() {
        assertEquals(5 * minute, RingPolicy(timeoutMillis = 5 * minute).lateWindowMillis)
        assertEquals(20 * minute, RingPolicy(timeoutMillis = 5 * minute, lateWindowMillis = 20 * minute).lateWindowMillis)
    }

    @Test
    fun aDeliveryOnTimeOrLateWithinTheWindowRingsAsToday() {
        for (late in listOf(0L, 1_000L, 59_000L, 2 * minute, window - 1)) {
            val step = RingReducer.reduce(both, RingEvent.Due(a, t0 + late), policy)
            assertEquals("$late ms late", RingOutcome.Accepted, step.outcome)
            assertEquals("$late ms late", listOf(RingEffect.StartOutput(a), RingEffect.ShowNotification(a), RingEffect.OpenScreen(a), RingEffect.ScheduleTimeout(a, t0 + late + 5 * minute)), startsSomething(step.effects))
            assertTrue("$late ms late: no missed", step.effects.none { it is RingEffect.PostMissed })
        }
    }

    @Test
    fun theBoundaryIsTheSchedulersRingsExactlyWhatItKeepsRegistered() {
        // The scheduler keeps a due, undelivered registration exactly while RingPlan.next returns it;
        // the reducer must ring a delivery at exactly those instants and no others.
        val zone = java.time.ZoneOffset.UTC
        val registered = Registration(a, t0)
        val snoozeKey = key(uuidA, round = 1)
        val snoozed = def(uuidA, consumed = t0 - 30 * minute, snooze = PendingSnooze(snoozeKey, t0))
        val dailyDef = def(uuidA, consumed = t0 - 86_400_000)
        for (now in listOf(t0, t0 + window - 2, t0 + window - 1, t0 + window, t0 + window + 1, t0 + 2 * window)) {
            val at = java.time.Instant.ofEpochMilli(now).atZone(zone)
            val kept = RingPlan.next(dailyDef, registered, at, window) == RingPlan.Next.Register(a, t0)
            val rang = RingReducer.reduce(state(dailyDef), RingEvent.Due(a, now), policy).outcome == RingOutcome.Accepted
            assertEquals("occurrence, ${now - t0} ms late: kept $kept, rang $rang", kept, rang)
            val snoozeKept = RingPlan.next(snoozed, null, at, window) == RingPlan.Next.Register(snoozeKey, t0)
            val snoozeRang = RingReducer.reduce(state(snoozed), RingEvent.Due(snoozeKey, now), policy).outcome == RingOutcome.Accepted
            assertEquals("snooze, ${now - t0} ms late: kept $snoozeKept, rang $snoozeRang", snoozeKept, snoozeRang)
        }
        // And the boundary itself: one millisecond short of the window rings, the window itself does not.
        assertEquals(RingOutcome.Accepted, RingReducer.reduce(both, RingEvent.Due(a, t0 + window - 1), policy).outcome)
        assertEquals(RingOutcome.Late, RingReducer.reduce(both, RingEvent.Due(a, t0 + window), policy).outcome)
    }

    @Test
    fun aDeliveryLaterThanTheWindowIsMissedConsumedAndStartsNothing() {
        val step = RingReducer.reduce(both, RingEvent.Due(a, t0 + 30 * minute), policy)
        assertEquals(RingOutcome.Late, step.outcome)
        assertEquals(
            "consumed, reported missed, and the service it started stops; nothing sounds, shows or opens",
            listOf(RingEffect.PersistConsumed(a), RingEffect.PostMissed(a), RingEffect.StopService),
            step.effects,
        )
        assertEquals("consumed through its own instant", t0, step.state.definitions[uuidA]!!.consumedThrough)
        assertTrue("nothing due", step.state.attempts.isEmpty())
        assertTrue("a daily alarm's switch stays on", step.state.definitions[uuidA]!!.enabled)
        assertFalse("and it is not finished", step.state.definitions[uuidA]!!.finished)
        assertFalse("not a timeout", step.outcome == RingOutcome.Expired)
    }

    @Test
    fun aOneOffDeliveredTooLateIsFinished() {
        val oneOff = state(def(uuidA, alarm = Alarm(repeat = Repeat(RepeatType.ONCE))))
        val step = RingReducer.reduce(oneOff, RingEvent.Due(a, t0 + 2 * window), policy)
        assertEquals(RingOutcome.Late, step.outcome)
        assertTrue("finished: the list shows it off", step.state.definitions[uuidA]!!.finished)
        assertTrue("its switch is still the user's", step.state.definitions[uuidA]!!.alarm.enabled)
        assertEquals(listOf(RingEffect.PostMissed(a)), step.effects.filterIsInstance<RingEffect.PostMissed>())
        assertEquals(emptyList<RingEffect>(), startsSomething(step.effects))
    }

    @Test
    fun aSnoozeIsMeasuredFromItsOwnDueTimeAndIsMissedAndClearedPastTheWindow() {
        // The occurrence is hours old; its snooze fell due a minute ago: it rings.
        val snoozeKey = key(uuidA, at = t0 - 3 * 60 * minute, round = 2)
        val hoursAgo = state(def(uuidA, consumed = t0 - 3 * 60 * minute, snooze = PendingSnooze(snoozeKey, t0)))
        assertEquals(RingOutcome.Accepted, RingReducer.reduce(hoursAgo, RingEvent.Due(snoozeKey, t0 + minute), policy).outcome)
        // Delivered later than the window after its own due time: missed, the snooze cleared, nothing started.
        val step = RingReducer.reduce(hoursAgo, RingEvent.Due(snoozeKey, t0 + window), policy)
        assertEquals(RingOutcome.Late, step.outcome)
        assertNull("the snooze is cleared", step.state.definitions[uuidA]!!.snooze)
        assertEquals(listOf(RingEffect.PersistConsumed(snoozeKey), RingEffect.PostMissed(snoozeKey), RingEffect.StopService), step.effects)
        assertEquals("the occurrence's own consumption is untouched", t0 - 3 * 60 * minute, step.state.definitions[uuidA]!!.consumedThrough)
    }

    @Test
    fun aLateDeliveryDeliveredTwiceIsReportedMissedOnce() {
        val snoozeKey = key(uuidA, round = 1)
        for ((start, k) in listOf(both to a, state(def(uuidA, consumed = t0 - minute, snooze = PendingSnooze(snoozeKey, t0)), def(uuidB)) to snoozeKey)) {
            val steps = run(start, RingEvent.Due(k, t0 + 20 * minute), RingEvent.Due(k, t0 + 20 * minute + 500))
            assertEquals("$k", RingOutcome.Late, steps[0].outcome)
            assertEquals("$k", RingOutcome.Rejected(RejectReason.CONSUMED), steps[1].outcome)
            assertEquals("$k: one missed", 1, count(steps.effects()) { it is RingEffect.PostMissed })
        }
    }

    @Test
    fun aLateDeliveryWhileAnotherRingsLeavesThatRingAlone() {
        val ringingB = run(both, RingEvent.Due(key(uuidB, at = t0 + 20 * minute), t0 + 20 * minute)).last()
        val step = RingReducer.reduce(ringingB, RingEvent.Due(a, t0 + 21 * minute), policy)
        assertEquals(RingOutcome.Late, step.outcome)
        assertEquals("only A's consumption and its missed", listOf(RingEffect.PersistConsumed(a), RingEffect.PostMissed(a)), step.effects)
        assertEquals("B rings on", key(uuidB, at = t0 + 20 * minute), step.state.active!!.key)
        assertTrue("nothing queued", step.state.queued.isEmpty())
    }

    @Test
    fun aLateDeliveryKeepsEveryRejectionItGetsToday() {
        val late = t0 + 30 * minute
        fun outcome(s: RingState, k: AttemptKey) = RingReducer.reduce(s, RingEvent.Due(k, late), policy)
        val ringingA = run(both, RingEvent.Due(a, t0)).last()
        val queuedB = run(both, RingEvent.Due(a, t0), RingEvent.Due(b, t0)).last()
        val cases = listOf(
            Triple("already ringing", ringingA, a) to RejectReason.ALREADY_RINGING,
            Triple("queued", queuedB, b) to RejectReason.ALREADY_RINGING,
            Triple("consumed", state(def(uuidA, consumed = t0)), a) to RejectReason.CONSUMED,
            Triple("finished one-off", state(def(uuidA, alarm = Alarm(repeat = Repeat(RepeatType.ONCE)), consumed = t0 - 86_400_000)), a) to RejectReason.CONSUMED,
            Triple("superseded", state(def(uuidA, generation = 4)), a) to RejectReason.SUPERSEDED,
            Triple("disabled", state(def(uuidA, alarm = Alarm(enabled = false, repeat = Repeat(RepeatType.DAILY)))), a) to RejectReason.DISABLED,
            Triple("deleted", state(def(uuidB)), a) to RejectReason.DELETED,
            Triple("a snooze no longer pending", state(def(uuidA)), key(uuidA, round = 1)) to RejectReason.CONSUMED,
        )
        for ((case, reason) in cases) {
            val (name, s, k) = case
            val step = outcome(s, k)
            assertEquals(name, RingOutcome.Rejected(reason), step.outcome)
            assertTrue("$name: no missed", step.effects.none { it is RingEffect.PostMissed })
            assertEquals("$name: nothing written", emptyList<RingEffect>(), step.effects.filter { it.persistent })
        }
    }

    @Test
    fun aRingUntilDismissedAlarmHasTheSameWindowAndIsMissedPastIt() {
        // The scheduler's window does not depend on the alarm, so neither does the reducer's.
        val s = state(def(uuidA, alarm = Alarm(repeat = Repeat(RepeatType.DAILY), ringUntilDismissed = true)))
        assertEquals(RingOutcome.Accepted, RingReducer.reduce(s, RingEvent.Due(a, t0 + window - 1), policy).outcome)
        val step = RingReducer.reduce(s, RingEvent.Due(a, t0 + window), policy)
        assertEquals(RingOutcome.Late, step.outcome)
        assertEquals(emptyList<RingEffect>(), startsSomething(step.effects))
        assertEquals(listOf(RingEffect.PostMissed(a)), step.effects.filterIsInstance<RingEffect.PostMissed>())
    }

    @Test
    fun theWindowIsThePolicysNotTheTimeout() {
        // The coordinator puts the scheduler's window in the policy; the reducer reads that, not the ring length.
        val wide = RingPolicy(timeoutMillis = 5 * minute, lateWindowMillis = 20 * minute)
        assertEquals(RingOutcome.Accepted, RingReducer.reduce(both, RingEvent.Due(a, t0 + 10 * minute), wide).outcome)
        assertEquals(RingOutcome.Late, RingReducer.reduce(both, RingEvent.Due(a, t0 + 20 * minute), wide).outcome)
    }

    // ---- Actions before the ring ----

    @Test
    fun anActionBeforeTheRingDoesNothingButADismissEndsAPendingSnoozeOfThatOccurrence() {
        for (e in listOf(RingEvent.UserDismiss(a, t0), RingEvent.UserSnooze(a, 5, t0), RingEvent.Timeout(a, t0))) {
            val step = RingReducer.reduce(both, e, policy)
            assertEquals("$e", emptyList<RingEffect>(), step.effects)
            assertEquals("$e", both, step.state)
        }
        val pending = key(uuidA, round = 1)
        val snoozed = state(def(uuidA, snooze = PendingSnooze(pending, t0 + 5 * minute)))
        val step = RingReducer.reduce(snoozed, RingEvent.UserDismiss(a, t0 + minute), policy)
        assertEquals(listOf(RingEffect.ClearSnooze(uuidA), RingEffect.Cancel(pending)), step.effects)
        assertNull(step.state.definitions[uuidA]!!.snooze)
    }

    // ---- Active ----

    @Test
    fun dismissOfTheActiveAttemptStopsEverythingOnceAndStopsTheService() {
        val steps = run(both, RingEvent.Due(a, t0), RingEvent.UserDismiss(a, t0 + minute))
        assertEquals(
            listOf(
                RingEffect.RemoveAttempt(a),
                RingEffect.StopOutput(a),
                RingEffect.CancelTimeout(a),
                RingEffect.CancelNotification(a),
                RingEffect.CloseScreen(a),
                RingEffect.Publish(null, 0),
                RingEffect.StopService,
            ),
            steps[1].effects,
        )
        assertTrue(steps.last().attempts.isEmpty())
    }

    @Test
    fun aSnoozeKeepsTheRootAndGetsTheNextRoundAtNowPlusItsMinutes() {
        val steps = run(both, RingEvent.Due(a, t0), RingEvent.UserSnooze(a, 7, t0 + 2 * minute))
        val child = key(uuidA, round = 1)
        assertEquals(PendingSnooze(child, t0 + 9 * minute), steps.last().definitions[uuidA]!!.snooze)
        assertTrue(steps[1].effects.contains(RingEffect.PersistSnooze(child, t0 + 9 * minute)))
        assertTrue(steps[1].effects.contains(RingEffect.Register(child, t0 + 9 * minute)))
        // The snooze rings, is snoozed again: same root, round 2.
        val again = run(steps.last(), RingEvent.Due(child, t0 + 9 * minute), RingEvent.UserSnooze(child, 7, t0 + 10 * minute))
        assertEquals(key(uuidA, round = 2), again.last().definitions[uuidA]!!.snooze!!.key)
        assertEquals("the occurrence itself stays consumed", t0, again.last().definitions[uuidA]!!.consumedThrough)
    }

    @Test
    fun aTimeoutStopsAndReportsMissedAndIsNotADismiss() {
        val steps = run(both, RingEvent.Due(a, t0), RingEvent.Timeout(a, t0 + 5 * minute))
        assertEquals(RingOutcome.Expired, steps[1].outcome)
        assertEquals(1, count(steps[1].effects) { it == RingEffect.PostMissed(a) })
        assertEquals(1, count(steps[1].effects) { it == RingEffect.StopOutput(a) })
        // A dismiss reports nothing missed.
        val dismissed = run(both, RingEvent.Due(a, t0), RingEvent.UserDismiss(a, t0 + minute))
        assertEquals(0, count(dismissed.effects()) { it is RingEffect.PostMissed })
    }

    @Test
    fun ringUntilDismissedHasNoTimeoutAndIgnoresOne() {
        val s = state(def(uuidA, alarm = Alarm(repeat = Repeat(RepeatType.DAILY), ringUntilDismissed = true)))
        val steps = run(s, RingEvent.Due(a, t0), RingEvent.Timeout(a, t0 + 60 * minute))
        assertEquals(0, count(steps.effects()) { it is RingEffect.ScheduleTimeout })
        assertEquals(RingOutcome.Ignored, steps[1].outcome)
        assertEquals(a, steps.last().active!!.key)
    }

    @Test
    fun aDoubleTapGivesOneStopAndOneSnooze() {
        val dismissTwice = run(both, RingEvent.Due(a, t0), RingEvent.UserDismiss(a, t0 + 1), RingEvent.UserDismiss(a, t0 + 2))
        assertEquals(1, count(dismissTwice.effects()) { it is RingEffect.StopOutput })
        assertEquals(RingOutcome.Ignored, dismissTwice[2].outcome)
        val snoozeTwice = run(both, RingEvent.Due(a, t0), RingEvent.UserSnooze(a, 5, t0 + 1), RingEvent.UserSnooze(a, 5, t0 + 2))
        assertEquals("competing snoozes give one child", 1, count(snoozeTwice.effects()) { it is RingEffect.PersistSnooze })
        assertEquals(key(uuidA, round = 1), snoozeTwice.last().definitions[uuidA]!!.snooze!!.key)
    }

    @Test
    fun dismissBeatsSnoozeForTheSameRootInEitherOrder() {
        val snoozeFirst = run(both, RingEvent.Due(a, t0), RingEvent.UserSnooze(a, 5, t0 + 1), RingEvent.UserDismiss(a, t0 + 2))
        assertNull("the snooze is cancelled by the later dismiss", snoozeFirst.last().definitions[uuidA]!!.snooze)
        assertTrue(snoozeFirst[2].effects.contains(RingEffect.Cancel(key(uuidA, round = 1))))
        val dismissFirst = run(both, RingEvent.Due(a, t0), RingEvent.UserDismiss(a, t0 + 1), RingEvent.UserSnooze(a, 5, t0 + 2))
        assertNull("a snooze after the dismiss does nothing", dismissFirst.last().definitions[uuidA]!!.snooze)
        assertEquals(RingOutcome.Ignored, dismissFirst[2].outcome)
    }

    // ---- Queued: row R3 ----

    private fun twoInOneMinute(first: AttemptKey, second: AttemptKey) = run(both, RingEvent.Due(first, t0), RingEvent.Due(second, t0 + 50))

    @Test
    fun twoInOneMinuteRingOneAfterTheOtherInBothOrders() {
        for ((first, second) in listOf(a to b, b to a)) {
            val steps = twoInOneMinute(first, second)
            assertEquals("the second waits: no output for it", emptyList<RingEffect>(), steps[1].effects.filter { it is RingEffect.StartOutput })
            assertEquals(RingEffect.Publish(first, 1), steps[1].effects.last())
            val next = run(steps.last(), RingEvent.UserDismiss(first, t0 + minute))
            assertTrue("dismissing the first starts the second", next[0].effects.contains(RingEffect.StartOutput(second)))
            assertEquals(second, next.last().active!!.key)
            assertEquals("its full time from when it started", t0 + minute + 5 * minute, next.last().active!!.let { it.startedAt!! + policy.timeoutMillis })
        }
    }

    @Test
    fun aStopForQueuedBNeverStopsActiveA() {
        for ((active, queued) in listOf(a to b, b to a)) {
            val start = twoInOneMinute(active, queued).last()
            for (e in listOf(RingEvent.UserDismiss(queued, t0 + 1), RingEvent.UserSnooze(queued, 5, t0 + 1), RingEvent.Timeout(queued, t0 + 1))) {
                val step = RingReducer.reduce(start, e, policy)
                assertEquals("$e: nothing of $active stops", 0, count(step.effects) { it is RingEffect.StopOutput || it is RingEffect.CancelNotification })
                assertEquals("$e", active, step.state.active!!.key)
            }
            // A dismiss of queued B takes it out of the queue; a snooze snoozes it; a timeout (only for the active) does nothing.
            assertTrue(RingReducer.reduce(start, RingEvent.UserDismiss(queued, t0 + 1), policy).state.queued.isEmpty())
            assertEquals(1, RingReducer.reduce(start, RingEvent.Timeout(queued, t0 + 1), policy).state.queued.size)
        }
    }

    @Test
    fun aStaleButtonForANeverStopsB() {
        // A rang and was dismissed; B rings; A's old notification button arrives late.
        val start = run(both, RingEvent.Due(a, t0), RingEvent.Due(b, t0), RingEvent.UserDismiss(a, t0 + minute)).last()
        assertEquals(b, start.active!!.key)
        for (e in listOf(RingEvent.UserDismiss(a, t0 + 2 * minute), RingEvent.UserSnooze(a, 5, t0 + 2 * minute), RingEvent.Timeout(a, t0 + 2 * minute))) {
            val step = RingReducer.reduce(start, e, policy)
            assertEquals("$e", emptyList<RingEffect>(), step.effects)
            assertEquals("$e", start, step.state)
        }
        // And the same before A was over, from yesterday's occurrence of A: a different root.
        val yesterday = key(uuidA, at = t0 - 86_400_000)
        val ringingA = twoInOneMinute(a, b).last()
        assertEquals(ringingA, RingReducer.reduce(ringingA, RingEvent.UserDismiss(yesterday, t0 + 1), policy).state)
    }

    // ---- Row R6, as far as it is local ----

    @Test
    fun switchOffDeleteOrEditWhileQueuedLeavesNoObsoleteOutputAndTheOtherRings() {
        val start = twoInOneMinute(a, b).last()
        for (e in listOf(RingEvent.Disabled(uuidB, t0 + 1), RingEvent.Deleted(uuidB, t0 + 1), RingEvent.Edited(uuidB, 4, t0 + 1))) {
            val step = RingReducer.reduce(start, e, policy)
            assertTrue("$e: B left the queue", step.state.queued.isEmpty())
            assertEquals("$e: A rings on", a, step.state.active!!.key)
            assertEquals("$e: nothing of A stops", 0, count(step.effects) { it is RingEffect.StopOutput })
            val later = RingReducer.reduce(step.state, RingEvent.UserDismiss(a, t0 + 2), policy)
            assertEquals("$e: B never starts", 0, count(later.effects) { it == RingEffect.StartOutput(b) })
        }
    }

    @Test
    fun switchOffDeleteOrEditWhileActiveStopsItOnceAndTheQueuedOneStarts() {
        val start = twoInOneMinute(a, b).last()
        for (e in listOf(RingEvent.Disabled(uuidA, t0 + 1), RingEvent.Deleted(uuidA, t0 + 1), RingEvent.Edited(uuidA, 4, t0 + 1))) {
            val step = RingReducer.reduce(start, e, policy)
            assertEquals("$e", 1, count(step.effects) { it == RingEffect.StopOutput(a) })
            assertEquals("$e", 1, count(step.effects) { it == RingEffect.CancelNotification(a) })
            assertEquals("$e", b, step.state.active!!.key)
        }
        // An edit that does not change the generation the attempt belongs to supersedes nothing.
        assertEquals(a, RingReducer.reduce(start, RingEvent.Edited(uuidA, 3, t0 + 1), policy).state.active!!.key)
    }

    @Test
    fun switchOffDeleteOrEditCancelsAPendingSnooze() {
        val snoozed = run(both, RingEvent.Due(a, t0), RingEvent.UserSnooze(a, 5, t0 + 1)).last()
        val child = key(uuidA, round = 1)
        for (e in listOf(RingEvent.Disabled(uuidA, t0 + 2), RingEvent.Deleted(uuidA, t0 + 2), RingEvent.Edited(uuidA, 4, t0 + 2))) {
            val step = RingReducer.reduce(snoozed, e, policy)
            assertTrue("$e", step.effects.contains(RingEffect.Cancel(child)))
            assertTrue("$e", step.effects.contains(RingEffect.ClearSnooze(uuidA)))
            // The snooze's delivery, should it still come, rings nothing.
            val due = RingReducer.reduce(step.state.copy(definitions = step.state.definitions + (e is RingEvent.Edited).let { edited ->
                if (edited) mapOf(uuidA to def(uuidA, generation = 4)) else emptyMap()
            }), RingEvent.Due(child, t0 + 5 * minute), policy)
            assertFalse("$e", due.outcome == RingOutcome.Accepted)
        }
    }

    // ---- After a restart, from the persisted state only ----

    @Test
    fun aRestartResumesTheActiveRingForTheRestOfItsTime() {
        val persisted = twoInOneMinute(a, b).last()
        val step = RingReducer.reduce(persisted, RingEvent.ServiceRestarted(t0 + 2 * minute), policy)
        assertEquals(
            listOf(
                RingEffect.StartOutput(a),
                RingEffect.ShowNotification(a),
                RingEffect.OpenScreen(a),
                RingEffect.ScheduleTimeout(a, t0 + 5 * minute),
                RingEffect.Publish(a, 1),
            ),
            step.effects,
        )
        assertEquals("nothing is consumed or queued twice", persisted, step.state)
    }

    @Test
    fun aRestartAfterTheTimeoutReportsMissedAndRingsNothingThatIsOver() {
        val persisted = twoInOneMinute(a, b).last()
        val step = RingReducer.reduce(persisted, RingEvent.ServiceRestarted(t0 + 30 * minute), policy)
        assertEquals(0, count(step.effects) { it is RingEffect.StartOutput })
        assertEquals("both missed", setOf(RingEffect.PostMissed(a), RingEffect.PostMissed(b)), step.effects.filterIsInstance<RingEffect.PostMissed>().toSet())
        assertTrue(step.state.attempts.isEmpty())
        assertEquals(RingEffect.StopService, step.effects.last())
    }

    @Test
    fun aRestartPromotesAQueuedRingThatIsStillInTimeWhenTheActiveOneIsOver() {
        // A started at t0 and ran out at t0+5; B came at t0+4 and is still within its time at t0+6.
        val persisted = run(both, RingEvent.Due(a, t0), RingEvent.Due(key(uuidB, at = t0 + 4 * minute), t0 + 4 * minute)).last()
        val step = RingReducer.reduce(persisted, RingEvent.ServiceRestarted(t0 + 6 * minute), policy)
        assertEquals(listOf(RingEffect.PostMissed(a)), step.effects.filterIsInstance<RingEffect.PostMissed>())
        assertEquals(key(uuidB, at = t0 + 4 * minute), step.state.active!!.key)
        assertEquals(1, count(step.effects) { it is RingEffect.StartOutput })
    }

    @Test
    fun aRestartDropsARingWhoseAlarmWasChangedOrDeletedMeanwhile() {
        val persisted = run(both, RingEvent.Due(a, t0)).last()
        val changed = persisted.copy(definitions = persisted.definitions + (uuidA to def(uuidA, generation = 4)))
        val deleted = persisted.copy(definitions = persisted.definitions - uuidA)
        for (s in listOf(changed, deleted)) {
            val step = RingReducer.reduce(s, RingEvent.ServiceRestarted(t0 + minute), policy)
            assertEquals(0, count(step.effects) { it is RingEffect.StartOutput || it is RingEffect.PostMissed })
            assertTrue(step.state.attempts.isEmpty())
        }
    }

    @Test
    fun aRestartWithNothingPersistedClearsTheScreenAndStops() {
        val step = RingReducer.reduce(both, RingEvent.ServiceRestarted(t0), policy)
        assertEquals(listOf(RingEffect.Publish(null, 0), RingEffect.StopService), step.effects)
    }

    @Test
    fun aRingUntilDismissedIsResumedUnlessItHasRungLongerThanTheCap() {
        val s = state(def(uuidA, alarm = Alarm(repeat = Repeat(RepeatType.DAILY), ringUntilDismissed = true)))
        val persisted = run(s, RingEvent.Due(a, t0)).last()
        assertEquals(1, count(RingReducer.reduce(persisted, RingEvent.ServiceRestarted(t0 + 6 * 60 * minute), policy).effects) { it is RingEffect.StartOutput })
        val tooLong = RingReducer.reduce(persisted, RingEvent.ServiceRestarted(t0 + 13 * 60 * minute), policy)
        assertEquals(listOf(RingEffect.PostMissed(a)), tooLong.effects.filterIsInstance<RingEffect.PostMissed>())
    }

    // ---- After the ring is over: every event ----

    @Test
    fun afterConsumptionEveryEventForThatAttemptChangesNothing() {
        val over = run(both, RingEvent.Due(a, t0), RingEvent.UserDismiss(a, t0 + minute)).last()
        for (e in listOf(RingEvent.UserDismiss(a, t0 + 2 * minute), RingEvent.UserSnooze(a, 5, t0 + 2 * minute), RingEvent.Timeout(a, t0 + 2 * minute))) {
            assertEquals("$e", over, RingReducer.reduce(over, e, policy).state)
        }
        assertEquals(RingOutcome.Rejected(RejectReason.CONSUMED), RingReducer.reduce(over, RingEvent.Due(a, t0 + 2 * minute), policy).outcome)
        // The next day's occurrence is a different root and rings.
        val tomorrow = key(uuidA, at = t0 + 86_400_000)
        assertEquals(RingOutcome.Accepted, RingReducer.reduce(over, RingEvent.Due(tomorrow, t0 + 86_400_000), policy).outcome)
    }

    // ---- Exactly once, over many orders ----

    @Test
    fun everyStartedOutputIsStoppedExactlyOnceAndTheQueueAdvancesOnce() {
        val c = key(uuidA, at = t0 + 86_400_000)
        val steps = run(
            both,
            RingEvent.Due(a, t0),
            RingEvent.Due(b, t0),
            RingEvent.UserSnooze(a, 1, t0 + 10),
            RingEvent.UserSnooze(a, 1, t0 + 11),
            RingEvent.UserDismiss(a, t0 + 12),
            RingEvent.Timeout(b, t0 + 5 * minute + 10),
            RingEvent.Timeout(b, t0 + 5 * minute + 11),
            RingEvent.Due(c, t0 + 86_400_000),
            RingEvent.UserDismiss(c, t0 + 86_400_000 + 1),
        )
        val effects = steps.effects()
        for (k in listOf(a, b, c)) {
            assertEquals("$k start", 1, count(effects) { it == RingEffect.StartOutput(k) })
            assertEquals("$k stop", 1, count(effects) { it == RingEffect.StopOutput(k) })
            assertEquals("$k notification shown", 1, count(effects) { it == RingEffect.ShowNotification(k) })
            assertEquals("$k notification cancelled", 1, count(effects) { it == RingEffect.CancelNotification(k) })
            assertEquals("$k screen closed", 1, count(effects) { it == RingEffect.CloseScreen(k) })
            assertEquals("$k timeout cancelled", 1, count(effects) { it == RingEffect.CancelTimeout(k) })
        }
        assertEquals("B started once, when A left", 1, count(effects) { it == RingEffect.StartOutput(b) })
    }
}
