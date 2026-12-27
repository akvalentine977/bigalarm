package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmSyncStatus
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Two devices, each wired as the apps wire them ([SyncDevice]) with its own [SyncLink], the two
 * links joined by an in-process pipe in place of Play services ([WearApi]): the first meeting
 * merges both lists; an edit on either reaches the other through the link alone (connect, hello,
 * outbox, receipts); with the pipe cut both take edits and converge when it is back; a Dismiss on
 * one stops the other's ring; the second device's process dying in the middle loses nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncLinkPairTest {

    private val zone: ZoneId = ZoneId.of("America/New_York")
    private var now: ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 6, 50, 0, 0, zone)
    private val clock = { now }

    private class Pipe {
        var up = true
    }

    private inner class Side(origin: String, val node: String, private val pipe: Pipe, private val test: TestScope) {
        lateinit var other: Side
        val prefs = SyncLinkTest.MemoryPrefs(on = true)
        private var job = Job()
        lateinit var link: SyncLink
        val device = SyncDevice(origin, clock, send = { link.send(it) }, random = kotlin.random.Random(origin.hashCode()), observe = { _, step -> link.afterStep(step) })
        val wear = object : WearApi {
            override fun services() = Services(com.akvalentine.bigalarm.core.ServicesState.OK, 1L)
            override suspend fun capableNodes() = if (pipe.up && other.prefs.on) listOf(LinkNode(other.node, "", nearby = true)) else emptyList()
            override suspend fun connectedNodes() = if (pipe.up) listOf(LinkNode(other.node, "", nearby = true)) else emptyList()
            override suspend fun send(nodeId: String, path: String, data: ByteArray) {
                if (!pipe.up || nodeId != other.node) throw IOException("TARGET_NODE_NOT_CONNECTED")
                other.link.onMessage(node, path, data.copyOf())
            }
            override suspend fun advertise(on: Boolean) = Unit
        }

        /** A start of the process: new objects over the same stores, and a new link. */
        suspend fun boot() {
            job.cancel()
            job = Job()
            device.boot()
            link = SyncLink(wear, prefs, CoroutineScope(test.coroutineContext + job), clock = { test.testScheduler.currentTime })
            link.attach(device.runner)
            device.start()
            link.start()
        }
    }

    private val W = "11111111-1111-4111-8111-111111111111"
    private val P = "22222222-2222-4222-8222-222222222222"

    private fun daily(hour: Int, minute: Int, name: String) = Alarm(name = name, hour = hour, minute = minute, repeat = Repeat(RepeatType.DAILY), createdAt = 1)

    private suspend fun TestScope.pair(): Triple<Side, Side, Pipe> {
        val pipe = Pipe()
        pipe.up = false
        val watch = Side(W, "node-watch", pipe, this)
        val phone = Side(P, "node-phone", pipe, this)
        watch.other = phone
        phone.other = watch
        watch.boot()
        phone.boot()
        advanceUntilIdle()
        return Triple(watch, phone, pipe)
    }

    private suspend fun TestScope.reconnect(vararg sides: Side) {
        for (s in sides) s.link.onCapabilityChanged()
        advanceUntilIdle()
    }

    private suspend fun names(s: Side) = s.device.alarms().map { it.second.name }.sorted()

    private suspend fun assertConverged(a: Side, b: Side) {
        val left = a.device.dao.getAll().map { Triple(it.uuid, it.revision, it.name) }.sortedBy { it.first }
        val right = b.device.dao.getAll().map { Triple(it.uuid, it.revision, it.name) }.sortedBy { it.first }
        assertEquals(left, right)
        assertTrue("nothing waits on ${a.device.origin.take(4)}", a.device.syncDao.outboxRows.isEmpty())
        assertTrue("nothing waits on ${b.device.origin.take(4)}", b.device.syncDao.outboxRows.isEmpty())
        for (s in listOf(a, b)) {
            assertTrue(s.device.runner.statuses().values.all { it is AlarmSyncStatus.OnBoth })
            // Each one is registered on each device.
            assertEquals(s.device.dao.getAll().count { it.enabled }, s.device.exact.byKey.size)
        }
    }

    @Test
    fun theFirstMeetingMergesBothListsAndEachEditFollows() = runTest {
        val (watch, phone, pipe) = pair()
        watch.device.actions.save(null, daily(7, 0, "w1"))
        watch.device.actions.save(null, daily(8, 0, "w2"))
        phone.device.actions.save(null, daily(9, 0, "p1"))
        advanceUntilIdle()
        assertTrue("apart: nothing queued before the first meeting", watch.device.syncDao.outboxRows.isEmpty())
        pipe.up = true
        reconnect(watch, phone)
        assertEquals(listOf("p1", "w1", "w2"), names(watch))
        assertEquals(listOf("p1", "w1", "w2"), names(phone))
        assertConverged(watch, phone)
        // An edit on the phone, with both connected: it follows at once.
        val p1 = phone.device.alarms().first { it.second.name == "p1" }
        phone.device.actions.save(p1.second, p1.second.copy(name = "p1 later", hour = 9, minute = 30))
        advanceUntilIdle()
        assertEquals(listOf("p1 later", "w1", "w2"), names(watch))
        assertConverged(watch, phone)
    }

    @Test
    fun withThePipeCutBothTakeEditsAndConvergeWhenItIsBack() = runTest {
        val (watch, phone, pipe) = pair()
        watch.device.actions.save(null, daily(7, 0, "a"))
        pipe.up = true
        reconnect(watch, phone)
        pipe.up = false
        reconnect(watch, phone)
        val a = watch.device.alarms().single()
        watch.device.actions.save(a.second, a.second.copy(minute = 15))
        phone.device.actions.save(null, daily(10, 0, "b"))
        advanceUntilIdle()
        assertEquals("the watch's edit waits", 1, watch.device.syncDao.outboxRows.size)
        assertEquals("the phone's new alarm waits", 1, phone.device.syncDao.outboxRows.size)
        pipe.up = true
        reconnect(watch, phone)
        assertEquals(listOf("a", "b"), names(phone))
        assertEquals(15, phone.device.alarms().first { it.second.name == "a" }.second.minute)
        assertConverged(watch, phone)
    }

    @Test
    fun aDismissOnOneStopsTheOthersRingAndSnoozeRingsBothOnceMore() = runTest {
        val (watch, phone, pipe) = pair()
        watch.device.actions.save(null, daily(7, 0, "x"))
        watch.device.actions.save(null, daily(7, 30, "y"))
        pipe.up = true
        reconnect(watch, phone)
        assertConverged(watch, phone)
        now = now.withHour(7).withMinute(0)
        watch.device.deliverDue()
        phone.device.deliverDue()
        assertTrue(watch.device.sounding != null && phone.device.sounding != null)
        watch.device.dismiss()
        advanceUntilIdle()
        assertNull("the phone's ring stopped by the watch's Dismiss", phone.device.sounding)
        // The next one: snoozed on the phone, both silent, both ring once more at the same instant.
        now = now.withMinute(30)
        watch.device.deliverDue()
        phone.device.deliverDue()
        phone.device.snooze(5)
        advanceUntilIdle()
        assertNull(watch.device.sounding)
        val startsBefore = watch.device.starts.size to phone.device.starts.size
        now = now.plusMinutes(5)
        watch.device.deliverDue()
        phone.device.deliverDue()
        assertEquals(startsBefore.first + 1, watch.device.starts.size)
        assertEquals(startsBefore.second + 1, phone.device.starts.size)
        assertEquals(watch.device.starts.last().second, phone.device.starts.last().second)
    }

    @Test
    fun theOthersProcessDyingMidExchangeLosesNothing() = runTest {
        val (watch, phone, pipe) = pair()
        for (i in 0 until 6) watch.device.actions.save(null, daily(6 + i, 0, "w$i"))
        pipe.up = true
        watch.link.onCapabilityChanged()
        // A few messages in, the phone's process dies: everything it had not committed is gone.
        testScheduler.advanceTimeBy(3 * SyncLink.GAP_MILLIS)
        testScheduler.runCurrent()
        pipe.up = false
        phone.boot()
        advanceUntilIdle()
        pipe.up = true
        reconnect(watch, phone)
        testScheduler.advanceTimeBy(SyncLink.MAX_BACKOFF_MILLIS)
        advanceUntilIdle()
        assertEquals((0 until 6).map { "w$it" }, names(phone))
        assertConverged(watch, phone)
    }
}
