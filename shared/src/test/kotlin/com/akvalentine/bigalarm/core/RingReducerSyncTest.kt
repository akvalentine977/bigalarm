package com.akvalentine.bigalarm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The ringing decisions the sync asks for (plan milestone 5, "Action merge"), in [RingReducer]
 * beside the local ones: a Dismiss from the other device stops the local ring exactly as a local
 * Dismiss does, and if the ring has not come yet, that occurrence (only that one) will not ring;
 * a Snooze from the other device ends the attempt and sets the same absolute instant here, never
 * a ring for an instant already past; a delayed action never touches another generation or the
 * next day's occurrence; a definition replaced by the other device withdraws every attempt of it.
 */
class RingReducerSyncTest {

    private val minute = 60_000L
    private val t0 = 1_798_000_000_000L
    private val day = 24 * 60 * minute
    private val policy = RingPolicy(timeoutMillis = 5 * minute)

    private val uuidA = "aaaaaaaa-0000-4000-8000-000000000001"
    private val uuidB = "bbbbbbbb-0000-4000-8000-000000000002"

    private fun def(uuid: String, generation: Long = 3, consumed: Long? = null, snooze: PendingSnooze? = null) =
        RingDefinition(id = if (uuid == uuidA) 1 else 2, uuid = uuid, generation = generation, alarm = Alarm(repeat = Repeat(RepeatType.DAILY)), consumedThrough = consumed, snooze = snooze)

    private fun root(uuid: String = uuidA, at: Long = t0, generation: Long = 3) = OccurrenceKey(uuid, generation, at)
    private fun key(uuid: String = uuidA, at: Long = t0, round: Int = 0, generation: Long = 3) = AttemptKey(root(uuid, at, generation), round)

    private fun state(vararg defs: RingDefinition) = RingState(defs.associateBy { it.uuid }, emptyList())

    private fun run(start: RingState, vararg events: RingEvent): List<RingStep> {
        var s = start
        return events.map { e -> RingReducer.reduce(s, e, policy).also { s = it.state } }
    }

    private val a = key()

    @Test
    fun aRemoteDismissStopsTheRingExactlyAsALocalDismissDoes() {
        val ringing = RingReducer.reduce(state(def(uuidA), def(uuidB)), RingEvent.Due(a, t0), policy).state
        val local = RingReducer.reduce(ringing, RingEvent.UserDismiss(a, t0 + minute), policy)
        val remote = RingReducer.reduce(ringing, RingEvent.RemoteDismiss(a.root, occurrence = true, now = t0 + minute), policy)
        assertEquals(RingOutcome.Dismissed, remote.outcome)
        assertEquals("the same effects, output stopped once", local.effects, remote.effects)
        assertEquals(local.state, remote.state)
    }

    @Test
    fun aRemoteDismissClosesTheWholeRootIncludingAQueuedSnoozeAndAPendingOne() {
        val snoozed = run(state(def(uuidA)), RingEvent.Due(a, t0), RingEvent.UserSnooze(a, 9, t0 + minute)).last().state
        assertEquals(key(round = 1), snoozed.definitions[uuidA]!!.snooze!!.key)
        val step = RingReducer.reduce(snoozed, RingEvent.RemoteDismiss(a.root, occurrence = true, now = t0 + 2 * minute), policy)
        assertNull("the pending snooze is gone", step.state.definitions[uuidA]!!.snooze)
        assertTrue(step.effects.contains(RingEffect.Cancel(key(round = 1))))
    }

    @Test
    fun aRemoteDismissBeforeTheRingMeansThatOccurrenceNeverRingsHere() {
        // The other device rang 20 s early by its clock and was dismissed; this one has not rung yet.
        val step = RingReducer.reduce(state(def(uuidA)), RingEvent.RemoteDismiss(a.root, occurrence = true, now = t0 - 20_000), policy)
        assertEquals(t0, step.state.definitions[uuidA]!!.consumedThrough)
        assertTrue(step.effects.contains(RingEffect.PersistConsumed(a)))
        val due = RingReducer.reduce(step.state, RingEvent.Due(a, t0), policy)
        assertEquals(RingOutcome.Rejected(RejectReason.CONSUMED), due.outcome)
        assertFalse(due.effects.any { it is RingEffect.StartOutput })
    }

    @Test
    fun aDelayedDismissOfYesterdayLeavesTodayAlone() {
        val today = key(at = t0 + day)
        val ringing = RingReducer.reduce(state(def(uuidA, consumed = t0)), RingEvent.Due(today, t0 + day), policy).state
        val step = RingReducer.reduce(ringing, RingEvent.RemoteDismiss(root(at = t0), occurrence = true, now = t0 + day + minute), policy)
        assertEquals(RingOutcome.Ignored, step.outcome)
        assertEquals("today's ring goes on", today, step.state.active!!.key)
        assertEquals(t0 + day, step.state.definitions[uuidA]!!.consumedThrough)
    }

    @Test
    fun aRemoteDismissForAnotherGenerationDoesNothing() {
        val ringing = RingReducer.reduce(state(def(uuidA, generation = 4)), RingEvent.Due(key(generation = 4), t0), policy).state
        val step = RingReducer.reduce(ringing, RingEvent.RemoteDismiss(root(generation = 3), occurrence = true, now = t0 + minute), policy)
        assertEquals(RingOutcome.Ignored, step.outcome)
        assertTrue(step.effects.isEmpty())
        assertEquals(key(generation = 4), step.state.active!!.key)
    }

    @Test
    fun aRemoteDismissOfAnInstantThatIsNotAnOccurrenceOrFarAheadConsumesNothing() {
        val notAnOccurrence = RingReducer.reduce(state(def(uuidA)), RingEvent.RemoteDismiss(root(at = t0 + 7_000), occurrence = false, now = t0), policy)
        assertNull(notAnOccurrence.state.definitions[uuidA]!!.consumedThrough)
        val farAhead = RingReducer.reduce(state(def(uuidA)), RingEvent.RemoteDismiss(root(at = t0 + 3 * day), occurrence = true, now = t0), policy)
        assertNull("an occurrence days ahead is not dismissed from here", farAhead.state.definitions[uuidA]!!.consumedThrough)
    }

    @Test
    fun aRemoteSnoozeEndsTheRingAndSetsTheSameAbsoluteInstant() {
        val ringing = RingReducer.reduce(state(def(uuidA)), RingEvent.Due(a, t0), policy).state
        val until = t0 + 9 * minute + 13_000
        val step = RingReducer.reduce(ringing, RingEvent.RemoteSnooze(a, until, occurrence = true, now = t0 + 2 * minute), policy)
        assertEquals(RingOutcome.Snoozed, step.outcome)
        assertTrue(step.effects.contains(RingEffect.StopOutput(a)))
        assertEquals("the other device's instant, not now + this device's length", PendingSnooze(key(round = 1), until), step.state.definitions[uuidA]!!.snooze)
        assertTrue(step.effects.contains(RingEffect.Register(key(round = 1), until)))
    }

    @Test
    fun aRemoteSnoozeBeforeTheRingConsumesItAndWaitsForTheSnooze() {
        val until = t0 + 9 * minute
        val step = RingReducer.reduce(state(def(uuidA)), RingEvent.RemoteSnooze(a, until, occurrence = true, now = t0 - 5_000), policy)
        assertEquals(t0, step.state.definitions[uuidA]!!.consumedThrough)
        assertEquals(PendingSnooze(key(round = 1), until), step.state.definitions[uuidA]!!.snooze)
        assertEquals(RingOutcome.Rejected(RejectReason.CONSUMED), RingReducer.reduce(step.state, RingEvent.Due(a, t0), policy).outcome)
    }

    @Test
    fun aRemoteSnoozeWhoseTimeHasPassedStartsNoRing() {
        val ringing = RingReducer.reduce(state(def(uuidA)), RingEvent.Due(a, t0), policy).state
        val step = RingReducer.reduce(ringing, RingEvent.RemoteSnooze(a, t0 + 3 * minute, occurrence = true, now = t0 + 4 * minute), policy)
        assertTrue("the ring stops", step.effects.contains(RingEffect.StopOutput(a)))
        assertNull("no snooze set for an instant already past", step.state.definitions[uuidA]!!.snooze)
        assertFalse(step.effects.any { it is RingEffect.Register || it is RingEffect.StartOutput })
    }

    @Test
    fun aWinningRemoteSnoozeMovesThePendingLocalSnoozeOfThatAttempt() {
        val snoozed = run(state(def(uuidA)), RingEvent.Due(a, t0), RingEvent.UserSnooze(a, 5, t0 + minute)).last().state
        assertEquals(t0 + 6 * minute, snoozed.definitions[uuidA]!!.snooze!!.dueAt)
        val step = RingReducer.reduce(snoozed, RingEvent.RemoteSnooze(a, t0 + 10 * minute, occurrence = true, now = t0 + 2 * minute), policy)
        assertEquals(PendingSnooze(key(round = 1), t0 + 10 * minute), step.state.definitions[uuidA]!!.snooze)
    }

    @Test
    fun aRemoteSnoozeOfAnEarlierRoundOrOfAnotherGenerationIsIgnored() {
        val second = run(
            state(def(uuidA)),
            RingEvent.Due(a, t0), RingEvent.UserSnooze(a, 5, t0 + minute),
            RingEvent.Due(key(round = 1), t0 + 6 * minute), RingEvent.UserSnooze(key(round = 1), 5, t0 + 7 * minute),
        ).last().state
        assertEquals(key(round = 2), second.definitions[uuidA]!!.snooze!!.key)
        val early = RingReducer.reduce(second, RingEvent.RemoteSnooze(a, t0 + 30 * minute, occurrence = true, now = t0 + 8 * minute), policy)
        assertEquals(RingOutcome.Ignored, early.outcome)
        assertEquals(second, early.state)
        val other = RingReducer.reduce(state(def(uuidA, generation = 4)), RingEvent.RemoteSnooze(a, t0 + 30 * minute, occurrence = true, now = t0), policy)
        assertEquals(RingOutcome.Ignored, other.outcome)
    }

    @Test
    fun aDefinitionReplacedByTheOtherDeviceWithdrawsEveryAttemptOfIt() {
        val ringing = run(state(def(uuidA), def(uuidB)), RingEvent.Due(a, t0), RingEvent.Due(key(uuidB), t0)).last().state
        // The replacing record may even carry the same generation number (a concurrent edit).
        val step = RingReducer.reduce(ringing, RingEvent.Replaced(uuidA, t0 + minute), policy)
        assertEquals(RingOutcome.Withdrawn, step.outcome)
        assertTrue(step.effects.contains(RingEffect.StopOutput(a)))
        assertEquals("B takes over", key(uuidB), step.state.active!!.key)
    }
}
