package com.akvalentine.bigalarm.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.alarm.AlarmActions
import com.akvalentine.bigalarm.alarm.AlarmScheduler
import com.akvalentine.bigalarm.alarm.ExactAlarms
import com.akvalentine.bigalarm.alarm.RingCoordinator
import com.akvalentine.bigalarm.alarm.SyncRunner
import com.akvalentine.bigalarm.alarm.SyncTransport
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmSyncStatus
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.Attempt
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.RingPolicy
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The sync runner on real SQLite (schema version 4), wired as the apps wire it: Room's
 * transactions, the real DAOs, the scheduler and the ringing coordinator. Two devices (two
 * in-memory databases) exchange real encoded messages: a saved alarm arrives on the other with its
 * revision and is registered there; a Dismiss on one ends the ring on the other in the same
 * transaction as its log entry; and a decision whose transaction fails leaves every table as it was.
 */
@RunWith(AndroidJUnit4::class)
class SyncRoomTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 6, 59, 30, 0, zone)

    private class Registry : ExactAlarms {
        val registered = linkedMapOf<AttemptKey, Long>()
        override fun set(alarmId: Long, key: AttemptKey, at: ZonedDateTime) {
            registered[key] = at.toInstant().toEpochMilli()
        }
        override fun cancel(key: AttemptKey) {
            registered.remove(key)
        }
        override fun retireLegacy(alarmIds: Collection<Long>): Int = 0
    }

    /** A transaction that throws after its block when [fail] is set, so Room rolls everything back. */
    private class Failing(private val inner: Transactions) : Transactions {
        var fail = false
        override suspend fun <T> run(block: suspend () -> T): T = inner.run {
            val result = block()
            if (fail) throw IllegalStateException("injected")
            result
        }
    }

    private inner class Device(val origin: String, val outbox: MutableList<ByteArray>) {
        val db = Room.inMemoryDatabaseBuilder(context, AlarmDatabase::class.java).build()
        val transactions = Failing(RoomTransactions(db))
        val repository = AlarmRepository(db.alarmDao())
        val exact = Registry()
        val scheduler = AlarmScheduler(repository, exact) { now }
        val coordinator = RingCoordinator(repository, scheduler, policy = { RingPolicy(5 * 60_000L) }, clock = { now }, transactions = transactions)
        val sync = SyncRunner(
            db.alarmDao(), db.syncDao(), transactions, scheduler, coordinator, self = { origin },
            transport = object : SyncTransport {
                override fun send(message: ByteArray): Boolean = outbox.add(message)
            },
            clock = { now },
        )
        val actions = AlarmActions(repository, scheduler, origin = { origin }, rings = coordinator, writes = sync) { now }
    }

    private val toPhone = mutableListOf<ByteArray>()
    private val toWatch = mutableListOf<ByteArray>()
    private val watch = Device("11111111-1111-4111-8111-111111111111", toPhone)
    private val phone = Device("22222222-2222-4222-8222-222222222222", toWatch)

    @After
    fun close() {
        watch.db.close()
        phone.db.close()
    }

    private suspend fun deliverAll() {
        var n = 0
        while (toPhone.isNotEmpty() || toWatch.isNotEmpty()) {
            check(++n < 500)
            if (toPhone.isNotEmpty()) phone.sync.receive(toPhone.removeAt(0))
            if (toWatch.isNotEmpty()) watch.sync.receive(toWatch.removeAt(0))
        }
    }

    private val daily = Alarm(name = "Walk", hour = 7, minute = 0, repeat = Repeat(RepeatType.DAILY), createdAt = 1)

    @Test
    fun aSavedAlarmArrivesWithItsRevisionIsRegisteredAndIsOnBoth() = runBlocking {
        watch.sync.peerConnected(); phone.sync.peerConnected()
        deliverAll()
        watch.actions.save(null, daily)
        deliverAll()
        val sent = watch.db.alarmDao().getAll().single()
        val got = phone.db.alarmDao().getAll().single()
        assertEquals(sent.uuid, got.uuid)
        assertEquals("the watch's revision, not a new one", sent.revision to sent.origin, got.revision to got.origin)
        assertEquals(sent.toAlarm().copy(id = 0), got.toAlarm().copy(id = 0))
        assertEquals("registered on the phone", 1, phone.exact.registered.size)
        assertTrue(watch.sync.statusOf(sent.uuid) is AlarmSyncStatus.OnBoth)
        assertTrue("nothing left to send", watch.db.syncDao().outbox().isEmpty())
    }

    @Test
    fun aDismissOnOneEndsTheRingOnTheOther() = runBlocking {
        watch.sync.peerConnected(); phone.sync.peerConnected()
        deliverAll()
        watch.actions.save(null, daily)
        deliverAll()
        val uuid = watch.db.alarmDao().getAll().single().uuid
        val key = watch.repository.registrations().getValue(uuid).key
        for (d in listOf(watch, phone)) d.coordinator.dispatch { RingEvent.Due(key, it) }
        assertEquals(listOf(key), phone.db.alarmDao().getAttempts().map { it.toAttempt().key })
        watch.coordinator.dispatch { RingEvent.UserDismiss(key, it) }
        assertEquals("logged with the ring's end", 1, watch.db.syncDao().actions().size)
        deliverAll()
        assertTrue("the phone's ring ended", phone.db.alarmDao().getAttempts().isEmpty())
        assertEquals(1, phone.db.syncDao().actions().size)
    }

    @Test
    fun aDecisionWhoseTransactionFailsLeavesEveryTableAsItWas() = runBlocking {
        watch.actions.save(null, daily)
        val row = watch.db.alarmDao().getAll().single()
        // A ring of it that started a minute ago (an action more than two days old would be forgotten at once).
        val at = now.toInstant().toEpochMilli() - 60_000
        val key = AttemptKey(com.akvalentine.bigalarm.core.OccurrenceKey(row.uuid, row.generation, at), 0)
        watch.db.alarmDao().putAttempt(RingAttemptEntity.from(Attempt(key, at, true, at, 1)))
        val counter = watch.db.syncDao().state()!!.counter
        watch.transactions.fail = true
        try {
            watch.actions.save(row.toAlarm(), row.toAlarm().copy(minute = 5))
            fail("the injected failure")
        } catch (expected: IllegalStateException) {
            // Rolled back.
        }
        try {
            watch.coordinator.dispatch { RingEvent.UserDismiss(key, it) }
            fail("the injected failure")
        } catch (expected: IllegalStateException) {
            // Rolled back.
        }
        watch.transactions.fail = false
        assertEquals("the row as it was", row, watch.db.alarmDao().getAll().single())
        assertEquals("the counter as it was", counter, watch.db.syncDao().state()!!.counter)
        assertEquals("the ring still there", 1, watch.db.alarmDao().getAttempts().size)
        assertTrue("no action logged", watch.db.syncDao().actions().isEmpty())
        // And without the failure both are written.
        watch.coordinator.dispatch { RingEvent.UserDismiss(key, it) }
        assertTrue(watch.db.alarmDao().getAttempts().isEmpty())
        assertEquals(1, watch.db.syncDao().actions().size)
    }
}
