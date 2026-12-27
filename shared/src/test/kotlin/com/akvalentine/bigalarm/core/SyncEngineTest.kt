package com.akvalentine.bigalarm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sync rules (plan milestone 5, "Conflict policy" and "Action merge", lines 96 to 98), one
 * named test each, on the pure engine. Two [Replica]s stand for the watch (origin [W]) and the
 * phone ([P], which sorts after [W]); messages travel only when a test delivers them.
 */
class SyncEngineTest {

    private val W = "11111111-1111-4111-8111-111111111111"
    private val P = "22222222-2222-4222-8222-222222222222"
    private val X = "33333333-3333-4333-8333-333333333333"
    private fun uuid(n: Int) = "%08x-aaaa-4aaa-8aaa-aaaaaaaaaaaa".format(n)
    private fun event(n: Int) = "%08x-eeee-4eee-8eee-eeeeeeeeeeee".format(n)

    private val t0 = 1_798_000_000_000L

    private fun alarm(name: String, hour: Int = 7, generation: Long = 1, enabled: Boolean = true) = SyncedAlarm(
        name = name, hour = hour, minute = 0, enabled = enabled, repeat = Repeat(RepeatType.DAILY), vibrate = true,
        sound = false, snoozeMinutes = null, ringUntilDismissed = false, createdAt = 1, generation = generation, pinnedEpochDay = null,
    )

    /** A watch and a phone that have met once and are in sync with nothing in them. */
    private fun paired(): Pair<Replica, Replica> {
        val w = Replica(W)
        val p = Replica(P)
        meet(w, p, t0)
        assertTrue("paired", w.state.peer?.bootstrapped == true && p.state.peer?.bootstrapped == true)
        return w to p
    }

    private fun Replica.def(n: Int) = state.definitions[uuid(n)]

    private fun Replica.clear() {
        ringCommands.clear(); applied.clear(); effects.clear()
    }

    // ---- No peer ----

    @Test
    fun withNoPeerAChangeGetsARevisionButNothingIsQueued() {
        val w = Replica(W, counter = 41)
        w.change(uuid(1), alarm("a"), t0)
        assertEquals(Revision(42, W), w.def(1)!!.revision)
        assertEquals(42L, w.state.counter)
        assertTrue("no outbox without a peer", w.state.outbox.isEmpty())
        assertTrue("nothing sent", w.outgoing.isEmpty())
        assertTrue("written", w.effects.contains(SyncEffect.PutDefinition(w.def(1)!!, local = true)))
    }

    @Test
    fun withNoPeerTheLogStaysBoundedWhateverHappens() {
        val w = Replica(W)
        for (i in 1..500) {
            w.change(uuid(i % 5), alarm("a", hour = i % 24, generation = i.toLong()), t0 + i)
            val gen = w.def(i % 5)!!.alarm!!.generation
            w.step(SyncEvent.LocalAction(event(i), ActionKind.DISMISS, AttemptKey(OccurrenceKey(uuid(i % 5), gen, t0 + i * 60_000L), 0), null, t0 + i * 60_000L))
        }
        assertTrue(w.state.outbox.isEmpty())
        w.step(SyncEvent.Tick(t0 + 600 * 60_000L + SyncEngine.ACTION_RETENTION_MILLIS))
        assertTrue("actions forgotten once they cannot matter: ${w.state.actions.size}", w.state.actions.isEmpty())
    }

    // ---- Order ----

    @Test
    fun aLocalChangeIsStampedPastTheCounterAndQueuedForAKnownPeer() {
        val (w, _) = paired()
        val before = w.state.counter
        w.change(uuid(1), alarm("a"), t0)
        assertEquals(Revision(before + 1, W), w.def(1)!!.revision)
        assertEquals(setOf("d:${uuid(1)}"), w.state.outbox.keys)
        assertTrue("sent at once while connected", w.outgoing.any { (it.record as? SyncRecord.Definition)?.record?.uuid == uuid(1) })
    }

    @Test
    fun concurrentEditsAreOrderedByCounterThenOriginTheSameOnBoth() {
        val (w, p) = paired()
        w.change(uuid(1), alarm("base"), t0)
        exchange(w, p, t0)
        w.step(SyncEvent.PeerDisconnected(t0)); p.step(SyncEvent.PeerDisconnected(t0))
        w.change(uuid(1), alarm("watch's", generation = 2), t0 + 1)
        p.change(uuid(1), alarm("phone's", generation = 2), t0 + 1)
        assertEquals("the same counter on both", w.def(1)!!.revision.counter, p.def(1)!!.revision.counter)
        meet(w, p, t0 + 2, inventory = 1)
        assertEquals("the higher origin wins on the watch", "phone's", w.def(1)!!.alarm!!.name)
        assertEquals("and on the phone", "phone's", p.def(1)!!.alarm!!.name)
        assertEquals(w.state.definitions, p.state.definitions)
    }

    @Test
    fun theHigherCounterWinsWhicheverWasMadeLaterByTheClock() {
        val (w, p) = paired()
        w.change(uuid(1), alarm("base"), t0)
        exchange(w, p, t0)
        w.step(SyncEvent.PeerDisconnected(t0)); p.step(SyncEvent.PeerDisconnected(t0))
        // The watch edits twice (counter +2), the phone once, an hour LATER by its clock.
        w.change(uuid(1), alarm("watch 1", generation = 2), t0 + 1)
        w.change(uuid(1), alarm("watch 2", generation = 3), t0 + 2)
        p.change(uuid(1), alarm("phone, later", generation = 2), t0 + 3_600_000)
        meet(w, p, t0 + 3_600_001, inventory = 1)
        assertEquals("watch 2", w.def(1)!!.alarm!!.name)
        assertEquals("watch 2", p.def(1)!!.alarm!!.name)
    }

    @Test
    fun aStaleSnapshotIsRejectedAndTheNewerOneSentBack() {
        val (w, p) = paired()
        w.change(uuid(1), alarm("v1"), t0)
        val old = w.outgoing.first { it.record is SyncRecord.Definition }
        exchange(w, p, t0)
        w.change(uuid(1), alarm("v2", generation = 2), t0 + 1)
        exchange(w, p, t0 + 1)
        assertEquals("v2", p.def(1)!!.alarm!!.name)
        p.clear()
        p.receive(old, t0 + 2)
        assertEquals("the stale v1 did not overwrite", "v2", p.def(1)!!.alarm!!.name)
        assertTrue("nothing applied", p.applied.isEmpty())
        val ack = p.outgoing.last().record as SyncRecord.Ack
        assertEquals(ReceiptOutcome.STALE, ack.receipt.outcome)
    }

    @Test
    fun onReceiptTheCounterAdvancesPastWhatItSaw() {
        val (w, p) = paired()
        w.state = w.state.copy(counter = 1_000)
        w.change(uuid(1), alarm("a"), t0)
        exchange(w, p, t0)
        assertTrue("phone's counter ${p.state.counter} >= 1001", p.state.counter >= 1_001)
        p.change(uuid(2), alarm("b"), t0)
        assertTrue("its next change is stamped past what it saw", p.def(2)!!.revision.counter > 1_001)
        // A hello's counter counts too.
        val x = Replica(X, counter = 5)
        val y = Replica("44444444-4444-4444-8444-444444444444", counter = 77_000)
        meet(x, y, t0)
        assertTrue(x.state.counter >= 77_000)
    }

    // ---- Delete wins ----

    @Test
    fun deleteWinsOverAnyEditAndStaysATombstone() {
        val (w, p) = paired()
        w.change(uuid(1), alarm("a"), t0)
        exchange(w, p, t0)
        w.step(SyncEvent.PeerDisconnected(t0)); p.step(SyncEvent.PeerDisconnected(t0))
        w.change(uuid(1), null, t0 + 1)
        repeat(5) { p.change(uuid(1), alarm("edited", generation = 2L + it), t0 + 2 + it) }
        assertTrue("the phone's edits are newer", p.def(1)!!.revision > w.def(1)!!.revision)
        meet(w, p, t0 + 10, inventory = 1)
        assertTrue("deleted on the watch", w.def(1)!!.gone)
        assertTrue("deleted on the phone", p.def(1)!!.gone)
        assertTrue("the phone was told to stop it", p.ringCommands.contains(RingCommand.Deleted(uuid(1))))
        p.change(uuid(1), alarm("again"), t0 + 20)
        assertTrue("a local save of a deleted uuid stays deleted", p.def(1)!!.gone)
    }

    @Test
    fun tombstonesOfOneUuidConvergeOnTheHigherRevision() {
        val (w, p) = paired()
        w.change(uuid(1), alarm("a"), t0)
        exchange(w, p, t0)
        w.step(SyncEvent.PeerDisconnected(t0)); p.step(SyncEvent.PeerDisconnected(t0))
        w.change(uuid(1), null, t0 + 1)
        p.change(uuid(2), alarm("b"), t0 + 1)
        p.change(uuid(1), null, t0 + 2)
        meet(w, p, t0 + 3, inventory = 1)
        assertEquals(w.def(1), p.def(1))
        assertEquals(maxOf(w.def(1)!!.revision, p.def(1)!!.revision), w.def(1)!!.revision)
    }

    // ---- No echo ----

    @Test
    fun aReceivedChangeIsNeverRepublishedAsALocalEdit() {
        val (w, p) = paired()
        w.change(uuid(1), alarm("a"), t0)
        val sent = w.def(1)!!
        p.clear()
        exchange(w, p, t0)
        assertEquals("kept with the watch's revision", sent, p.def(1))
        assertTrue("not queued back", p.state.outbox.isEmpty())
        assertFalse("no counter of its own made", p.effects.any { it is SyncEffect.SetCounter && it.counter > sent.revision.counter })
        assertTrue("written as received, not as a local change", p.effects.contains(SyncEffect.PutDefinition(sent, local = false)))
        assertEquals("one message out (the definition) and one back (its receipt), then quiet", 0, exchange(w, p, t0))
    }

    // ---- Repeats ----

    @Test
    fun aRepeatedDefinitionReAcksAndIsNotAppliedAgain() {
        val (w, p) = paired()
        w.change(uuid(1), alarm("a"), t0)
        val message = w.outgoing.first { it.record is SyncRecord.Definition }
        exchange(w, p, t0)
        p.clear()
        repeat(3) { p.receive(message, t0 + it) }
        assertTrue("not applied again", p.applied.isEmpty())
        assertFalse("not written again", p.effects.any { it is SyncEffect.PutDefinition })
        val acks = p.outgoing.map { (it.record as SyncRecord.Ack).receipt.outcome }
        assertEquals(listOf(ReceiptOutcome.DUPLICATE, ReceiptOutcome.DUPLICATE, ReceiptOutcome.DUPLICATE), acks)
    }

    private fun Replica.snoozeHere(n: Int, attempt: AttemptKey, until: Long, now: Long) =
        step(SyncEvent.LocalAction(event(n), ActionKind.SNOOZE, attempt, until, now))

    private fun Replica.dismissHere(n: Int, attempt: AttemptKey, now: Long) =
        step(SyncEvent.LocalAction(event(n), ActionKind.DISMISS, attempt, null, now))

    /** A synced daily alarm and its 07:00 root, on both. */
    private fun syncedRoot(): Triple<Replica, Replica, OccurrenceKey> {
        val (w, p) = paired()
        w.change(uuid(1), alarm("a"), t0)
        exchange(w, p, t0)
        w.clear(); p.clear()
        return Triple(w, p, OccurrenceKey(uuid(1), 1, t0 + 3_600_000))
    }

    @Test
    fun aRepeatedSnoozeReAcksAndNeverSnoozesAgain() {
        val (w, p, root) = syncedRoot()
        w.snoozeHere(1, AttemptKey(root, 0), root.nominalAt + 600_000, root.nominalAt + 30_000)
        val message = w.outgoing.first { it.record is SyncRecord.Action }
        exchange(w, p, root.nominalAt + 31_000)
        assertEquals(listOf(RingCommand.Snooze(AttemptKey(root, 0), root.nominalAt + 600_000)), p.ringCommands)
        p.clear()
        repeat(3) { p.receive(message, root.nominalAt + 40_000 + it) }
        assertTrue("never snoozed again", p.ringCommands.isEmpty())
        assertTrue(p.applied.isEmpty())
        assertEquals(List(3) { ReceiptOutcome.DUPLICATE }, p.outgoing.map { (it.record as SyncRecord.Ack).receipt.outcome })
    }

    // ---- An action before its definition ----

    @Test
    fun anActionBeforeItsDefinitionIsKeptUntilThatRevisionArrives() {
        val (w, p) = paired()
        w.change(uuid(1), alarm("a"), t0)
        val definition = w.outgoing.removeFirst()
        val root = OccurrenceKey(uuid(1), 1, t0 + 3_600_000)
        w.dismissHere(1, AttemptKey(root, 0), root.nominalAt + 10_000)
        val action = w.outgoing.removeFirst()
        assertTrue(action.record is SyncRecord.Action)
        p.receive(action, root.nominalAt + 11_000)
        assertEquals(ActionState.PENDING, p.state.actions[event(1)]!!.state)
        assertTrue("nothing done yet", p.ringCommands.isEmpty())
        assertEquals(ReceiptOutcome.PENDING, (p.outgoing.last().record as SyncRecord.Ack).receipt.outcome)
        p.receive(definition, root.nominalAt + 12_000)
        assertEquals(ActionState.APPLIED, p.state.actions[event(1)]!!.state)
        assertEquals(listOf(RingCommand.Dismiss(root)), p.ringCommands)
    }

    @Test
    fun anActionBeforeItsDefinitionIsDroppedWhenProvenObsolete() {
        val (w, p) = paired()
        w.change(uuid(1), alarm("a"), t0)
        w.outgoing.clear()
        val root = OccurrenceKey(uuid(1), 1, t0 + 3_600_000)
        w.dismissHere(1, AttemptKey(root, 0), root.nominalAt + 10_000)
        val action = w.outgoing.removeFirst()
        w.change(uuid(1), alarm("b", generation = 2), root.nominalAt + 20_000)
        val newer = w.outgoing.removeFirst()
        p.receive(action, root.nominalAt + 30_000)
        p.receive(newer, root.nominalAt + 31_000)
        assertEquals("the action's revision was passed over", ActionState.OBSOLETE, p.state.actions[event(1)]!!.state)
        assertFalse(p.ringCommands.any { it is RingCommand.Dismiss })
    }

    @Test
    fun anOldActionNeverCancelsAReEnabledAlarm() {
        val (w, p, root) = syncedRoot()
        w.step(SyncEvent.PeerDisconnected(t0)); p.step(SyncEvent.PeerDisconnected(t0))
        w.dismissHere(1, AttemptKey(root, 0), root.nominalAt + 10_000)
        // Meanwhile the phone switches the alarm off and on again: a new revision and generation.
        p.change(uuid(1), alarm("a", generation = 2, enabled = false), root.nominalAt + 20_000)
        p.change(uuid(1), alarm("a", generation = 3), root.nominalAt + 30_000)
        p.clear()
        meet(w, p, root.nominalAt + 40_000, inventory = 1)
        assertEquals(ActionState.OBSOLETE, p.state.actions[event(1)]!!.state)
        assertFalse("the re-enabled alarm is not dismissed", p.ringCommands.any { it is RingCommand.Dismiss })
        assertEquals("both hold the re-enabled one", w.def(1), p.def(1))
        assertEquals(3L, w.def(1)!!.alarm!!.generation)
    }

    // ---- Dismiss and Snooze merge ----

    @Test
    fun dismissClosesTheWholeRootAndBeatsASnoozeInEitherOrder() {
        for (snoozeFirst in listOf(true, false)) {
            val (w, p, root) = syncedRoot()
            // Both act before either hears of the other: the test holds the messages.
            w.dismissHere(1, AttemptKey(root, 0), root.nominalAt + 10_000)
            p.snoozeHere(2, AttemptKey(root, 0), root.nominalAt + 600_000, root.nominalAt + 10_000)
            val fromW = w.outgoing.filter { it.record is SyncRecord.Action }
            val fromP = p.outgoing.filter { it.record is SyncRecord.Action }
            w.outgoing.clear(); p.outgoing.clear()
            if (snoozeFirst) fromP.forEach { w.receive(it, root.nominalAt + 20_000) }
            fromW.forEach { p.receive(it, root.nominalAt + 20_000) }
            if (!snoozeFirst) fromP.forEach { w.receive(it, root.nominalAt + 20_000) }
            assertEquals("the phone closes the root, its snooze with it", listOf(RingCommand.Dismiss(root)), p.ringCommands)
            assertTrue("the watch never snoozes a dismissed root", w.ringCommands.isEmpty())
        }
    }

    @Test
    fun competingSnoozesOnOneAttemptHaveTheSameWinnerOnBothInEitherOrder() {
        for (order in 0..1) {
            val (w, p, root) = syncedRoot()
            val attempt = AttemptKey(root, 0)
            w.snoozeHere(1, attempt, root.nominalAt + 300_000, root.nominalAt + 10_000)
            p.snoozeHere(2, attempt, root.nominalAt + 900_000, root.nominalAt + 12_000)
            val fromW = w.outgoing.first { it.record is SyncRecord.Action }
            val fromP = p.outgoing.first { it.record is SyncRecord.Action }
            if (order == 0) {
                p.receive(fromW, root.nominalAt + 20_000); w.receive(fromP, root.nominalAt + 21_000)
            } else {
                w.receive(fromP, root.nominalAt + 20_000); p.receive(fromW, root.nominalAt + 21_000)
            }
            // Same counter on both; the phone's origin is higher, so the phone's snooze wins on both.
            assertEquals("the watch takes the phone's end", listOf(RingCommand.Snooze(attempt, root.nominalAt + 900_000)), w.ringCommands)
            assertTrue("the phone keeps its own", p.ringCommands.isEmpty())
        }
    }

    @Test
    fun aSnoozeOfAnEarlierRoundAfterALaterOneChangesNothing() {
        val (w, p, root) = syncedRoot()
        w.snoozeHere(1, AttemptKey(root, 0), root.nominalAt + 300_000, root.nominalAt + 10_000)
        val first = w.outgoing.removeLast()
        w.snoozeHere(2, AttemptKey(root, 1), root.nominalAt + 900_000, root.nominalAt + 310_000)
        val second = w.outgoing.removeLast()
        p.receive(second, root.nominalAt + 320_000)
        p.receive(first, root.nominalAt + 321_000)
        assertEquals(listOf(RingCommand.Snooze(AttemptKey(root, 1), root.nominalAt + 900_000)), p.ringCommands)
    }

    @Test
    fun anActionTooOldToMatterIsAckedObsoleteAndNotStored() {
        val (w, p, root) = syncedRoot()
        w.dismissHere(1, AttemptKey(root, 0), root.nominalAt + 10_000)
        val message = w.outgoing.removeLast()
        p.receive(message, root.nominalAt + SyncEngine.ACTION_RETENTION_MILLIS + 1)
        assertNull(p.state.actions[event(1)])
        assertTrue(p.ringCommands.isEmpty())
        assertEquals(ReceiptOutcome.OBSOLETE, (p.outgoing.last().record as SyncRecord.Ack).receipt.outcome)
    }

    // ---- First meeting ----

    @Test
    fun firstMeetingMergesTheUnionAndNeverReplacesAFullWatchWithAnEmptyPhone() {
        val w = Replica(W)
        for (i in 1..31) w.change(uuid(i), alarm("w$i", hour = i % 24), t0)
        w.change(uuid(31), null, t0)
        val p = Replica(P)
        meet(w, p, t0)
        assertEquals("the watch keeps all", 31, w.state.definitions.size)
        assertEquals("the phone has the union", w.state.definitions, p.state.definitions)
        // Both populated: the union, nothing lost, no duplicates.
        val v = Replica(X)
        for (i in 40..45) v.change(uuid(i), alarm("x$i"), t0)
        val q = Replica("44444444-4444-4444-8444-444444444444")
        for (i in 46..50) q.change(uuid(i), alarm("q$i"), t0)
        meet(v, q, t0)
        assertEquals((40..50).map(::uuid).toSet(), v.state.definitions.keys)
        assertEquals(v.state.definitions, q.state.definitions)
    }

    @Test
    fun firstMeetingStagesEverythingUntilTheInventoryIsComplete() {
        val w = Replica(W)
        for (i in 1..3) w.change(uuid(i), alarm("w$i"), t0)
        val p = Replica(P)
        w.step(SyncEvent.PeerConnected("aaaaaaaa-0000-4000-8000-00000000000a", t0))
        p.step(SyncEvent.PeerConnected("bbbbbbbb-0000-4000-8000-00000000000b", t0))
        // The watch's hello goes first; then the phone's hello; then the watch's definitions one by one.
        p.receive(w.outgoing.removeFirst(), t0)
        w.receive(p.outgoing.removeFirst(), t0)
        val definitions = w.outgoing.filter { it.record is SyncRecord.Definition }
        assertEquals(3, definitions.size)
        p.clear()
        p.receive(definitions[0], t0); p.receive(definitions[1], t0)
        assertFalse("nothing imported is written (so nothing armed) before the whole inventory is in", p.effects.any { it is SyncEffect.PutDefinition })
        assertTrue(p.state.definitions.isEmpty())
        p.receive(definitions[2], t0)
        assertEquals("all three written in the step that completed it", 3, p.effects.count { it is SyncEffect.PutDefinition })
        assertTrue(p.state.peer!!.bootstrapped)
        assertTrue("staging emptied", p.state.staged.isEmpty())
    }

    @Test
    fun aSecondMeetingIsQuiet() {
        val w = Replica(W)
        for (i in 1..5) w.change(uuid(i), alarm("w$i"), t0)
        val p = Replica(P)
        meet(w, p, t0)
        w.step(SyncEvent.PeerDisconnected(t0)); p.step(SyncEvent.PeerDisconnected(t0))
        w.clear(); p.clear()
        meet(w, p, t0 + 1, inventory = 1)
        assertTrue("nothing written", (w.effects + p.effects).none { it is SyncEffect.PutDefinition })
        assertTrue("nothing rung", w.ringCommands.isEmpty() && p.ringCommands.isEmpty())
        assertTrue("no definition re-sent", (w.effects + p.effects).none { it is SyncEffect.SendDefinition })
    }

    // ---- Peer identity ----

    @Test
    fun aChangedPeerIdentityStopsSyncUntilConfirmed() {
        val (w, p) = paired()
        w.change(uuid(1), alarm("a"), t0)
        exchange(w, p, t0)
        // The phone is replaced by a new install (a new origin) that has an alarm of its own.
        val q = Replica(X)
        q.change(uuid(9), alarm("new phone's"), t0)
        w.step(SyncEvent.PeerDisconnected(t0))
        w.clear()
        meet(w, q, t0 + 1, inventory = 1)
        assertEquals(X, w.state.peer!!.candidate)
        assertEquals("still the old peer until confirmed", P, w.state.peer!!.origin)
        assertNull("nothing taken from the newcomer", w.def(9))
        assertTrue("nothing sent to it but a hello", w.effects.none { it is SyncEffect.SendDefinition })
        assertEquals(AlarmSyncStatus.Stopped, SyncStatus.of(w.state, uuid(1)))
        // The old phone's messages are not taken either while stopped.
        p.change(uuid(2), alarm("old phone's"), t0 + 2)
        p.outgoing.forEach { w.receive(it, t0 + 2) }
        assertNull(w.def(2))
        // Confirmed: a first meeting with the new peer, the union of both.
        w.step(SyncEvent.ConfirmPeer(X, "cccccccc-0000-4000-8000-00000000000c", t0 + 3))
        exchange(w, q, t0 + 3)
        assertEquals(X, w.state.peer!!.origin)
        assertNull(w.state.peer!!.candidate)
        assertEquals(setOf(uuid(1), uuid(9)), w.state.definitions.keys)
        assertEquals(w.state.definitions, q.state.definitions)
    }

    // ---- Outbox ----

    @Test
    fun theOutboxEmptiesOnlyOnAReceiptForThatRevisionOrANewerOne() {
        val (w, p) = paired()
        w.change(uuid(1), alarm("v1"), t0)
        val v1 = w.outgoing.removeFirst()
        assertEquals("sent, not acknowledged: still queued", setOf("d:${uuid(1)}"), w.state.outbox.keys)
        w.change(uuid(1), alarm("v2", generation = 2), t0 + 1)
        w.outgoing.clear()
        p.receive(v1, t0 + 2)
        w.receive(p.outgoing.removeFirst(), t0 + 2)
        assertEquals("a receipt for v1 does not clear v2", setOf("d:${uuid(1)}"), w.state.outbox.keys)
        w.step(SyncEvent.PeerDisconnected(t0 + 3)); p.step(SyncEvent.PeerDisconnected(t0 + 3))
        meet(w, p, t0 + 4, inventory = 1)
        assertTrue(w.state.outbox.isEmpty())
        assertEquals("v2", p.def(1)!!.alarm!!.name)
    }

    @Test
    fun withAPeerTheOutboxHoldsOneEntryPerAlarm() {
        val (w, _) = paired()
        w.step(SyncEvent.PeerDisconnected(t0))
        repeat(200) { w.change(uuid(it % 3), alarm("a", generation = it.toLong() + 1), t0 + it) }
        assertEquals(3, w.state.outbox.size)
    }
}
