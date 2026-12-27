package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.ActionKind
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmSyncStatus
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.RingEffect
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.RingPolicy
import com.akvalentine.bigalarm.core.SyncCodec
import com.akvalentine.bigalarm.core.SyncMessage
import com.akvalentine.bigalarm.core.SyncRecord
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random

/**
 * The Room-backed sync runner as the apps wire it ([SyncDevice]: the real write path, scheduler,
 * ringing coordinator and runner over in-memory stores and one transaction): every local write
 * and every local Dismiss or Snooze goes through the engine in the decision's own transaction;
 * with no peer nothing changes for the user (same registrations, same rings); a remote Dismiss
 * stops the local ring through the ringing coordinator as a local one does; a receipt carries
 * the next ring the receiver actually registered; nothing malformed or from another device
 * changes anything; a decision that fails part-way writes nothing; the process dying between a
 * commit and its send loses nothing.
 */
class SyncRunnerTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")
    private var now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 6, 50, 0, 0, zone)
    private val clock = { now }
    private val W = "11111111-1111-4111-8111-111111111111"
    private val P = "22222222-2222-4222-8222-222222222222"

    private val toPhone = mutableListOf<ByteArray>()
    private val toWatch = mutableListOf<ByteArray>()
    private var up = true

    private fun device(origin: String, out: MutableList<ByteArray>?) =
        SyncDevice(origin, clock, send = { if (out == null || !up) false else out.add(it) }, random = Random(origin.hashCode())).also { it.boot() }

    private fun daily(hour: Int, minute: Int, name: String = "n") = Alarm(name = name, hour = hour, minute = minute, repeat = Repeat(RepeatType.DAILY), createdAt = 1)

    private suspend fun deliverAll(watch: SyncDevice, phone: SyncDevice) {
        var n = 0
        while (toPhone.isNotEmpty() || toWatch.isNotEmpty()) {
            check(++n < 1_000)
            if (toPhone.isNotEmpty()) phone.runner.receive(toPhone.removeAt(0))
            if (toWatch.isNotEmpty()) watch.runner.receive(toWatch.removeAt(0))
        }
    }

    private suspend fun pair(): Pair<SyncDevice, SyncDevice> {
        val watch = device(W, toPhone)
        val phone = device(P, toWatch)
        watch.start(); phone.start()
        watch.runner.peerConnected(); phone.runner.peerConnected()
        deliverAll(watch, phone)
        return watch to phone
    }

    @Test
    fun aLocalSaveGetsItsRevisionFromTheCounterInOneTransaction() = runTest {
        val watch = device(W, null)
        watch.start()
        val commits = watch.transactions.commits
        watch.actions.save(null, daily(7, 0))
        val row = watch.dao.getAll().single()
        assertEquals("the revision is the counter's value", watch.syncDao.stateRow!!.counter, row.revision)
        assertEquals(W, row.origin)
        assertEquals("one transaction for the row, the revision and the counter", commits + 1, watch.transactions.commits)
        assertTrue("no peer: no outbox", watch.syncDao.outboxRows.isEmpty())
        watch.actions.save(row.toAlarm(), row.toAlarm().copy(minute = 5))
        assertEquals(watch.syncDao.stateRow!!.counter, watch.dao.getAll().single().revision)
        assertEquals(row.revision + 1, watch.dao.getAll().single().revision)
    }

    /** The same user actions with and without the sync runner (no peer): the same registrations and the same rings. */
    @Test
    fun withNoPeerTheRegistrationsAndRingsAreThoseOfTheAppWithoutSync() = runTest {
        val synced = device(W, null)
        val dao = FakeAlarmDao()
        val repository = AlarmRepository(dao)
        val exact = FakeExactAlarms()
        val scheduler = AlarmScheduler(repository, exact, lateWindowMillis = { 5 * 60_000L }, clock = clock)
        val coordinator = RingCoordinator(repository, scheduler, policy = { RingPolicy(5 * 60_000L) }, clock = clock)
        var uuids = 0
        val plainUuid = { "%08x-0000-4000-8000-000000000000".format(++uuids) }
        val plain = AlarmActions(repository, scheduler, origin = { W }, newUuid = plainUuid, rings = coordinator, clock = clock)
        val plainOut = mutableListOf<RingEffect>()
        coordinator.attach { step, _ -> plainOut += step.effects }
        val syncedOut = mutableListOf<RingEffect>()
        synced.coordinator.attach { step, _ -> syncedOut += step.effects }
        var uuids2 = 0
        val syncedActions = AlarmActions(synced.repository, synced.scheduler, origin = { W }, newUuid = { "%08x-0000-4000-8000-000000000000".format(++uuids2) }, rings = synced.coordinator, writes = synced.runner, clock = clock)
        suspend fun both(block: suspend (AlarmActions, AlarmRepository, RingCoordinator) -> Unit) {
            block(plain, repository, coordinator)
            block(syncedActions, synced.repository, synced.coordinator)
        }
        both { a, _, _ -> a.save(null, daily(7, 0)) }
        both { a, _, _ -> a.save(null, daily(7, 0, "twin")) }
        both { a, _, _ -> a.save(null, Alarm(name = "once", hour = 7, minute = 10, createdAt = 1)) }
        both { a, r, _ -> a.setEnabled(r.getAll().first { it.name == "twin" }.id, false) }
        now = now.withHour(7).withMinute(0)
        for ((ex, c) in listOf(exact to coordinator, synced.exact to synced.coordinator)) {
            val key = ex.byKey.keys.single { it.root.nominalAt == now.toInstant().toEpochMilli() }
            ex.byKey.remove(key)
            c.dispatch { RingEvent.Due(key, it) }
            c.dispatch { RingEvent.UserSnooze(key, 3, it) }
        }
        now = now.plusMinutes(3)
        for ((ex, c) in listOf(exact to coordinator, synced.exact to synced.coordinator)) {
            val key = ex.byKey.keys.single { it.round == 1 }
            ex.byKey.remove(key)
            c.dispatch { RingEvent.Due(key, it) }
            c.dispatch { RingEvent.UserDismiss(key, it) }
        }
        both { a, r, _ -> a.delete(r.getAll().first { it.name == "once" }.id) }
        assertEquals("the same calls to AlarmManager", exact.calls, synced.exact.calls)
        assertEquals("the same ringing", plainOut, syncedOut)
        assertEquals("the same alarms", repository.getAll(), synced.repository.getAll())
        assertEquals("the same tombstones but for the revision", dao.tombstones.map { it.uuid }, synced.dao.tombstones.map { it.uuid })
        assertTrue("and no outbox", synced.syncDao.outboxRows.isEmpty())
        assertEquals("the snooze and the dismiss are logged for a first meeting", listOf(ActionKind.SNOOZE, ActionKind.DISMISS), synced.syncDao.actionRows.values.map { ActionKind.entries[it.kind] })
    }

    @Test
    fun aLocalDismissIsLoggedInTheSameTransactionAsTheRing() = runTest {
        val watch = device(W, null)
        watch.start()
        watch.actions.save(null, daily(7, 0))
        now = now.withHour(7).withMinute(0)
        watch.deliverDue()
        val ringing = watch.sounding!!
        watch.transactions.failNextCommit = ProcessDeath("injected")
        try {
            watch.dismiss()
            fail("the commit should have failed")
        } catch (expected: ProcessDeath) {
            // Neither the ring's end nor the action was written.
        }
        assertEquals("still ringing in the store", listOf(ringing), watch.dao.attemptRows.map { it.toAttempt().key })
        assertTrue("no action logged", watch.syncDao.actionRows.isEmpty())
        watch.dismiss()
        assertTrue(watch.dao.attemptRows.isEmpty())
        assertEquals(1, watch.syncDao.actionRows.size)
    }

    @Test
    fun aRemoteDismissStopsTheLocalRingThroughTheCoordinator() = runTest {
        val (watch, phone) = pair()
        watch.actions.save(null, daily(7, 0))
        deliverAll(watch, phone)
        now = now.withHour(7).withMinute(0)
        watch.deliverDue(); phone.deliverDue()
        assertTrue(watch.sounding != null && phone.sounding != null)
        assertEquals("the same ring on both", watch.sounding, phone.sounding)
        watch.dismiss()
        assertNull(watch.sounding)
        assertTrue("the phone still rings until the message arrives", phone.sounding != null)
        deliverAll(watch, phone)
        assertNull("stopped by the watch's Dismiss", phone.sounding)
        assertTrue(phone.dao.attemptRows.isEmpty())
        val tomorrow = now.plusDays(1).toInstant().toEpochMilli()
        assertEquals("and tomorrow is registered on the phone", listOf(tomorrow), phone.exact.byKey.values.map { it.second.toInstant().toEpochMilli() })
    }

    @Test
    fun aReceiptCarriesTheNextRingTheReceiverActuallyRegistered() = runTest {
        val (watch, phone) = pair()
        watch.actions.save(null, daily(7, 0))
        deliverAll(watch, phone)
        val uuid = watch.dao.getAll().single().uuid
        val phoneNext = phone.exact.byKey.values.single().second.toInstant().toEpochMilli()
        val status = watch.runner.statusOf(uuid)
        assertTrue("on both: $status", status is AlarmSyncStatus.OnBoth)
        assertEquals(phoneNext, (status as AlarmSyncStatus.OnBoth).peerNextAt)
    }

    @Test
    fun nothingMalformedOrRandomChangesAnything() = runTest {
        val (watch, phone) = pair()
        watch.actions.save(null, daily(7, 0))
        deliverAll(watch, phone)
        val good = SyncCodec.encode(SyncMessage(W, P, SyncRecord.Greeting(com.akvalentine.bigalarm.core.Hello("aaaaaaaa-0000-4000-8000-000000000000", 1, 1, 5, emptyList()))))
        val random = Random(7)
        val before = phone.dao.snapshot() to phone.syncDao.snapshot()
        repeat(3_000) { i ->
            val bytes = if (i % 2 == 0) random.nextBytes(random.nextInt(0, 300)) else good.copyOf(random.nextInt(good.size))
            phone.runner.receive(bytes)
        }
        assertEquals(before, phone.dao.snapshot() to phone.syncDao.snapshot())
        assertTrue("nothing sent", toWatch.isEmpty())
    }

    @Test
    fun aMessageFromAnyoneButThePeerChangesNothing() = runTest {
        val (watch, phone) = pair()
        val stranger = device("33333333-3333-4333-8333-333333333333", null)
        stranger.start()
        stranger.actions.save(null, daily(8, 0))
        val record = stranger.runner.state().definitions.values.single()
        val forged = SyncCodec.encode(SyncMessage(stranger.origin, P, SyncRecord.Definition(record, null)))
        val before = phone.dao.snapshot() to phone.syncDao.snapshot()
        phone.runner.receive(forged)
        assertEquals(before, phone.dao.snapshot() to phone.syncDao.snapshot())
        assertTrue(watch.runner.state().definitions.isEmpty())
    }

    @Test
    fun aDecisionThatFailsPartWayWritesNothing() = runTest {
        val (watch, phone) = pair()
        up = false
        watch.actions.save(null, daily(7, 0))
        up = true
        watch.runner.peerDisconnected(); phone.runner.peerDisconnected()
        watch.runner.peerConnected(); phone.runner.peerConnected()
        val definition = toPhone.first { (SyncCodec.decode(it) as SyncCodec.Decoded.Ok).message.record is SyncRecord.Definition }
        val before = phone.dao.snapshot() to phone.syncDao.snapshot()
        phone.transactions.failNextCommit = ProcessDeath("injected")
        try {
            phone.runner.receive(definition)
            fail("the commit should have failed")
        } catch (expected: ProcessDeath) {
            // Rolled back.
        }
        assertEquals(before, phone.dao.snapshot() to phone.syncDao.snapshot())
        phone.runner.receive(definition)
        assertEquals(1, phone.dao.getAll().size)
    }

    @Test
    fun theProcessDyingBetweenACommitAndItsSendLosesNothing() = runTest {
        val (watch, phone) = pair()
        watch.dieAtSend = { true }
        try {
            watch.actions.save(null, daily(7, 0))
            fail("should have died at the send")
        } catch (expected: ProcessDeath) {
            // The row, its revision and its outbox entry were committed before the send.
        }
        watch.dieAtSend = { false }
        assertTrue(toPhone.isEmpty())
        watch.boot()
        watch.start()
        assertEquals("still queued", 1, watch.syncDao.outboxRows.size)
        assertTrue("and registered by the restart's reconcile", watch.exact.byKey.isNotEmpty())
        watch.runner.peerDisconnected(); phone.runner.peerDisconnected()
        watch.runner.peerConnected(); phone.runner.peerConnected()
        deliverAll(watch, phone)
        assertEquals(1, phone.dao.getAll().size)
        assertTrue(watch.syncDao.outboxRows.isEmpty())
    }
}
