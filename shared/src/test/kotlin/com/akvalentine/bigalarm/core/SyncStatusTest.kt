package com.akvalentine.bigalarm.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Status that cannot lie (plan milestone 4, item 3, and milestone 5): an alarm is "on both
 * devices" only when the other device's own receipt (or its own record) says it holds exactly
 * this revision AND reports how it scheduled it; sending proves nothing; a refusal is shown with
 * its reason; a changed peer stops everything.
 */
class SyncStatusTest {

    private val W = "11111111-1111-4111-8111-111111111111"
    private val P = "22222222-2222-4222-8222-222222222222"
    private val X = "33333333-3333-4333-8333-333333333333"
    private val a = "0000000a-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val t0 = 1_798_000_000_000L

    private fun alarm(enabled: Boolean = true, generation: Long = 1) = SyncedAlarm(
        name = "n", hour = 7, minute = 0, enabled = enabled, repeat = Repeat(RepeatType.DAILY), vibrate = true, sound = false,
        snoozeMinutes = null, ringUntilDismissed = false, createdAt = 1, generation = generation, pinnedEpochDay = null,
    )

    private fun paired(): Pair<Replica, Replica> {
        val w = Replica(W)
        val p = Replica(P)
        meet(w, p, t0)
        return w to p
    }

    @Test
    fun onlyHereWithoutAPeer() {
        val w = Replica(W)
        w.change(a, alarm(), t0)
        assertEquals(AlarmSyncStatus.OnlyHere, SyncStatus.of(w.state, a))
        assertEquals(PeerPhase.NONE, SyncStatus.overview(w.state).peer)
        assertEquals(1, SyncStatus.overview(w.state).onlyHere)
    }

    @Test
    fun sentButNotAcknowledgedIsWaitingNeverOnBoth() {
        val (w, _) = paired()
        w.change(a, alarm(), t0)
        assertEquals("sent", 1, w.outgoing.count { it.record is SyncRecord.Definition })
        assertEquals(AlarmSyncStatus.Waiting, SyncStatus.of(w.state, a))
        assertEquals(1, SyncStatus.overview(w.state).waiting)
    }

    @Test
    fun onBothOnlyWhenThePeersReceiptNamesThisRevisionAndItsNextRing() {
        val (w, p) = paired()
        p.schedule = { ScheduleReport(ScheduleReport.State.SCHEDULED, t0 + 3_600_000) }
        w.change(a, alarm(), t0)
        exchange(w, p, t0 + 5)
        assertEquals(AlarmSyncStatus.OnBoth(t0 + 3_600_000, off = false, asOf = t0 + 5), SyncStatus.of(w.state, a))
        // The phone has the watch's own report from the record itself.
        assertEquals(AlarmSyncStatus.OnBoth(1_000L + w.state.definitions.getValue(a).revision.counter, off = false, asOf = t0 + 5), SyncStatus.of(p.state, a))
        assertEquals(1, SyncStatus.overview(w.state).onBoth)
    }

    @Test
    fun aReceiptForAnOlderRevisionIsNotOnBoth() {
        val (w, p) = paired()
        w.change(a, alarm(), t0)
        val first = w.outgoing.removeFirst()
        w.change(a, alarm(generation = 2), t0 + 1)
        w.outgoing.clear()
        p.receive(first, t0 + 2)
        w.receive(p.outgoing.removeFirst(), t0 + 2)
        assertEquals(AlarmSyncStatus.Waiting, SyncStatus.of(w.state, a))
    }

    @Test
    fun anAlarmSwitchedOffIsOnBothOnlyWithACancellationReceipt() {
        val (w, p) = paired()
        w.change(a, alarm(enabled = false), t0)
        exchange(w, p, t0)
        assertEquals(AlarmSyncStatus.OnBoth(null, off = true, asOf = t0), SyncStatus.of(w.state, a))
    }

    @Test
    fun aPeerThatCannotScheduleItIsShownWithItsReason() {
        val (w, p) = paired()
        p.schedule = { ScheduleReport(ScheduleReport.State.DENIED, reason = "exact alarms not allowed") }
        w.change(a, alarm(), t0)
        exchange(w, p, t0 + 9)
        assertEquals(AlarmSyncStatus.PeerCannotSchedule("exact alarms not allowed", t0 + 9), SyncStatus.of(w.state, a))
        assertEquals(1, SyncStatus.overview(w.state).problems)
    }

    @Test
    fun aChangedPeerStopsEverything() {
        val (w, p) = paired()
        w.change(a, alarm(), t0)
        exchange(w, p, t0)
        val q = Replica(X)
        w.step(SyncEvent.PeerDisconnected(t0))
        meet(w, q, t0 + 1, inventory = 1)
        assertEquals(AlarmSyncStatus.Stopped, SyncStatus.of(w.state, a))
        assertEquals(PeerPhase.STOPPED, SyncStatus.overview(w.state).peer)
    }

    @Test
    fun anInventoryListingThisRevisionWithoutASchedulingReportIsNotOnBoth() {
        val (w, _) = paired()
        w.change(a, alarm(), t0)
        val rank = w.state.definitions.getValue(a).rank
        // The peer's inventory lists the revision but has not reported scheduling it.
        w.state = w.state.copy(outbox = emptyMap(), peerViews = mapOf(a to PeerView(rank, schedule = null, asOf = t0)))
        assertEquals(AlarmSyncStatus.Waiting, SyncStatus.of(w.state, a))
    }

    @Test
    fun theFirstExchangeIsBootstrappingUntilBothInventoriesAreMerged() {
        val w = Replica(W)
        w.change(a, alarm(), t0)
        val p = Replica(P)
        w.step(SyncEvent.PeerConnected("aaaaaaaa-0000-4000-8000-00000000000a", t0))
        p.step(SyncEvent.PeerConnected("bbbbbbbb-0000-4000-8000-00000000000b", t0))
        p.receive(w.outgoing.removeFirst(), t0)
        assertEquals(PeerPhase.BOOTSTRAPPING, SyncStatus.overview(p.state).peer)
        exchange(w, p, t0)
        assertEquals(PeerPhase.PAIRED, SyncStatus.overview(p.state).peer)
        assertEquals(PeerPhase.PAIRED, SyncStatus.overview(w.state).peer)
    }
}
