package com.akvalentine.bigalarm.phone.sync

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmSyncStatus
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Two complete devices in one test process (one app package per device, so a real two-app
 * loopback cannot run on one emulator): each its own Room database, scheduler, ringing
 * coordinator, sync runner and link, the two links joined by an in-process [Pipe] in place of
 * Play services. The plan's required cases this level can show (plan section 6): M2 (a full
 * device meets an empty one, both populated, reconnecting twice: the union, nothing lost or
 * doubled, the second meeting quiet), S1 (create, rename, retime, disable, enable, delete reach
 * the other device and its registrations; a deleted alarm never comes back), S2 (edits on both
 * while apart converge to one winner), S3 (the receiver's process dies mid-exchange; nothing is
 * lost or applied twice), R1 (both ring; Dismiss on one stops the other's output; the next
 * occurrence stays), R2 (Snooze on one silences both and re-rings each once at the same instant),
 * R5 (apart, each rings alone; a Dismiss taken while apart stops the other on reconnection).
 */
class TwoStacksTest {

    private val zone = ZoneId.systemDefault()

    @Volatile
    private var now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 6, 50, 0, 0, zone)
    private val pipe = Pipe()
    private val a = Stack("a", "aaaaaaaa-1111-4111-8111-111111111111", "node-a", pipe) { now }
    private val b = Stack("b", "bbbbbbbb-2222-4222-8222-222222222222", "node-b", pipe) { now }

    init {
        a.other = b
        b.other = a
        a.boot()
        b.boot()
    }

    @After
    fun close() {
        pipe.up = false
        a.close()
        b.close()
    }

    private fun daily(hour: Int, minute: Int, name: String) = Alarm(name = name, hour = hour, minute = minute, repeat = Repeat(RepeatType.DAILY), createdAt = 1)

    private fun waitFor(what: String, timeoutMillis: Long = 15_000, condition: suspend () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMillis
        while (!runBlocking { condition() }) {
            if (System.currentTimeMillis() > end) {
                throw AssertionError("timed out waiting for: $what\nA: ${a.logs.takeLast(15)}\nB: ${b.logs.takeLast(15)}")
            }
            Thread.sleep(50)
        }
    }

    private fun connect() {
        pipe.up = true
        a.link.onCapabilityChanged()
        b.link.onCapabilityChanged()
    }

    private fun cut() {
        pipe.up = false
        a.link.onCapabilityChanged()
        b.link.onCapabilityChanged()
    }

    /** Both hold the same definitions, nothing waits, every alarm is on both, and each is registered on each. */
    private suspend fun converged(): Boolean {
        if (a.definitions() != b.definitions()) return false
        if (a.db.syncDao().outbox().isNotEmpty() || b.db.syncDao().outbox().isNotEmpty()) return false
        for (s in listOf(a, b)) {
            if (!s.runner.statuses().values.all { it is AlarmSyncStatus.OnBoth }) return false
            val enabled = s.repository.getAllStored().filter { it.alarm.enabled }.map { it.identity.uuid }.toSet()
            if (s.registered().keys != enabled) return false
        }
        return true
    }

    @Test
    fun aFullDeviceMeetsAnEmptyOneThenBothPopulatedThenAgainQuietly() = runBlocking {
        a.actions.save(null, daily(7, 0, "a one"))
        a.actions.save(null, daily(8, 0, "a two"))
        connect()
        waitFor("the empty device gets the full one's alarms") { b.names() == listOf("a one", "a two") && converged() }
        // Each alarm is registered on the device that received it, at the same instant.
        assertEquals(a.registered(), b.registered())

        cut()
        b.actions.save(null, daily(9, 0, "b one"))
        a.actions.save(null, daily(10, 0, "a three"))
        connect()
        waitFor("both populated: the union") { a.names() == listOf("a one", "a three", "a two", "b one") && converged() }
        assertEquals(a.names(), b.names())

        // A second meeting with nothing new changes nothing and sends little.
        val before = a.definitions()
        cut()
        val carried = pipe.carried.get()
        connect()
        waitFor("reconnected") { a.link.report.value.target != null && b.link.report.value.target != null }
        Thread.sleep(1_500)
        assertEquals(before, a.definitions())
        assertEquals(before, b.definitions())
        val second = pipe.carried.get() - carried
        assertTrue("a quiet second meeting: hellos only, not every alarm again ($second messages)", second <= 4)
    }

    @Test
    fun everyKindOfEditReachesTheOtherDeviceAndItsRegistrations() = runBlocking {
        connect()
        a.actions.save(null, daily(7, 0, "Walk"))
        waitFor("created") { b.names() == listOf("Walk") && converged() }
        val walk = a.repository.getAll().single()
        a.actions.save(walk, walk.copy(name = "Walk the dog"))
        waitFor("renamed") { b.names() == listOf("Walk the dog") && converged() }
        val renamed = a.repository.getAll().single()
        a.actions.save(renamed, renamed.copy(hour = 7, minute = 45))
        waitFor("retimed") { b.repository.getAll().single().minute == 45 && converged() }
        assertEquals("registered at the new time on the other device", a.registered(), b.registered())
        val bId = b.repository.getAll().single().id
        b.actions.setEnabled(bId, false)
        waitFor("disabled from the other side") { !a.repository.getAll().single().enabled && converged() }
        assertTrue("nothing registered when off", a.registered().isEmpty() && b.registered().isEmpty())
        a.actions.setEnabled(a.repository.getAll().single().id, true)
        waitFor("enabled again") { b.repository.getAll().single().enabled && converged() }
        assertEquals(1, b.registered().size)
        a.actions.delete(a.repository.getAll().single().id)
        waitFor("deleted") { b.repository.getAll().isEmpty() && converged() }
        assertTrue(b.registered().isEmpty())
        cut()
        connect()
        Thread.sleep(1_500)
        assertTrue("a deleted alarm does not come back", a.repository.getAll().isEmpty() && b.repository.getAll().isEmpty())
    }

    @Test
    fun editsOnBothSidesWhileApartConvergeToOneWinner() = runBlocking {
        connect()
        a.actions.save(null, daily(7, 0, "Shared"))
        waitFor("on both") { converged() && b.names() == listOf("Shared") }
        cut()
        val onA = a.repository.getAll().single()
        a.actions.save(onA, onA.copy(name = "Shared from A", minute = 10))
        val onB = b.repository.getAll().single()
        b.actions.save(onB, onB.copy(name = "Shared from B", minute = 20))
        b.actions.save(null, daily(9, 0, "Only B"))
        assertEquals("the edit waits on A", 1, a.db.syncDao().outbox().size)
        connect()
        waitFor("converged") { converged() }
        assertEquals(a.names(), b.names())
        assertEquals(2, a.names().size)
    }

    @Test
    fun theOthersProcessDyingMidExchangeLosesNothing() = runBlocking {
        for (i in 0 until 12) a.actions.save(null, daily(6, i, "a$i"))
        connect()
        // As soon as anything of the exchange has reached B, B's process dies.
        waitFor("the exchange has started", 10_000) { pipe.carried.get() >= 3 }
        pipe.up = false
        b.boot()
        connect()
        waitFor("converged after the restart", 30_000) { b.names().size == 12 && converged() }
        assertEquals(a.definitions(), b.definitions())
    }

    @Test
    fun aDismissOnOneStopsTheOthersRingAndTheNextOccurrenceStays() = runBlocking {
        connect()
        a.actions.save(null, daily(7, 0, "Meds"))
        waitFor("on both") { converged() && b.names().size == 1 }
        now = now.withHour(7).withMinute(0)
        a.deliverDue()
        b.deliverDue()
        assertNotNull("A rings", a.sounding)
        assertNotNull("B rings", b.sounding)
        a.dismiss()
        assertNull(a.sounding)
        waitFor("B's ring stopped by A's Dismiss") { b.sounding == null }
        val tomorrow = now.plusDays(1).toInstant().toEpochMilli()
        waitFor("the next occurrence registered on both") { a.registered().values.single() == tomorrow && b.registered().values.single() == tomorrow }
    }

    @Test
    fun aSnoozeOnOneSilencesBothAndEachRingsOnceMoreAtTheSameInstant() = runBlocking {
        connect()
        b.actions.save(null, daily(7, 0, "Stretch"))
        waitFor("on both") { converged() && a.names().size == 1 }
        now = now.withHour(7).withMinute(0)
        a.deliverDue()
        b.deliverDue()
        b.snooze(5)
        waitFor("A silenced by B's Snooze") { a.sounding == null }
        val until = now.plusMinutes(5).toInstant().toEpochMilli()
        waitFor("both registered for the same instant") { a.registered().values.single() == until && b.registered().values.single() == until }
        val startsA = a.starts.size
        val startsB = b.starts.size
        now = now.plusMinutes(5)
        a.deliverDue()
        b.deliverDue()
        assertEquals("A rings once more", startsA + 1, a.starts.size)
        assertEquals("B rings once more", startsB + 1, b.starts.size)
        Thread.sleep(1_000)
        assertEquals("and only once", startsA + 1, a.starts.size)
    }

    @Test
    fun apartEachRingsAloneAndADismissTakenApartStopsTheOtherOnReconnection() = runBlocking {
        connect()
        a.actions.save(null, daily(7, 0, "Bins"))
        waitFor("on both") { converged() && b.names().size == 1 }
        cut()
        now = now.withHour(7).withMinute(0)
        a.deliverDue()
        b.deliverDue()
        assertNotNull(a.sounding)
        assertNotNull("apart, B rings on its own", b.sounding)
        a.dismiss()
        Thread.sleep(1_000)
        assertNotNull("apart, A's Dismiss cannot reach B", b.sounding)
        assertEquals("it waits in A's outbox", 1, a.db.syncDao().outbox().size)
        now = now.plusMinutes(1)
        connect()
        waitFor("B stops when the Dismiss arrives") { b.sounding == null }
        waitFor("nothing waits") { a.db.syncDao().outbox().isEmpty() }
    }
}
