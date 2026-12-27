package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.PeerPhase
import com.akvalentine.bigalarm.core.ServicesState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * The link over the Wear OS clients ([SyncLink]), behind the seam ([WearApi]) with a fake of
 * Play services and a fake of the sync ([SyncEndpoint]): records go only to the one nearby node
 * that has the capability, checked again at the moment each is sent; nothing goes, and nothing
 * is taken, with the switch off; a failed send tells the sync the peer is gone (so what it sent
 * stays in its outbox) and a retry is scheduled with a bounded backoff; bytes from a node without
 * the capability are dropped; a connection and a disconnection reach the sync once each; the
 * queue and the pace of sending are bounded; a received message is handed off at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncLinkTest {

    private val near = LinkNode("node-near-0001", "Watch", nearby = true)
    private val far = LinkNode("node-far-0002", "Watch", nearby = false)
    private val other = LinkNode("node-other-0003", "Phone", nearby = true)

    class FakeWear(private val now: () -> Long) : WearApi {
        var services = Services(ServicesState.OK, 250_000L)
        var capable: List<LinkNode> = emptyList()
        var connected: List<LinkNode>? = null
        var failSends = false
        var noWearLink = false
        val sent = mutableListOf<Triple<String, String, ByteArray>>()
        val sentAt = mutableListOf<Long>()
        val advertised = mutableListOf<Boolean>()

        override fun services() = services

        override suspend fun capableNodes(): List<LinkNode> {
            if (noWearLink) throw NoWearLinkException("Wearable API not available")
            return capable
        }

        override suspend fun connectedNodes(): List<LinkNode> = connected ?: capable

        override suspend fun send(nodeId: String, path: String, data: ByteArray) {
            if (failSends) throw IOException("TARGET_NODE_NOT_CONNECTED")
            sent += Triple(nodeId, path, data)
            sentAt += now()
        }

        override suspend fun advertise(on: Boolean) {
            advertised += on
        }
    }

    class FakeEndpoint : SyncEndpoint {
        var connected = false
        var connects = 0
        var disconnects = 0
        var waiting = 0
        var phase = PeerPhase.NONE
        val received = mutableListOf<ByteArray>()
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun receive(message: ByteArray) {
            gate?.await()
            received += message
        }

        override suspend fun peerConnected() {
            connects++
            connected = true
        }

        override suspend fun peerDisconnected() {
            disconnects++
            connected = false
        }

        override suspend fun summary() = EndpointSummary(phase, null, connected, waiting)

        val confirmed = mutableListOf<String>()

        override suspend fun confirmPeer(origin: String) {
            confirmed += origin
        }
    }

    class MemoryPrefs(var on: Boolean = false) : LinkPrefs {
        var contact: Long? = null
        override fun enabled() = on
        override fun setEnabled(on: Boolean) {
            this.on = on
        }
        override fun lastContact() = contact
        override fun setLastContact(at: Long) {
            contact = at
        }
    }

    private class Rig(scope: TestScope, on: Boolean) {
        val prefs = MemoryPrefs(on)
        val wear = FakeWear { scope.testScheduler.currentTime }
        val endpoint = FakeEndpoint()
        val logs = mutableListOf<String>()

        // On the test's scheduler but not a child of the test (its sending coroutine never ends),
        // and not the background scope, whose work advanceUntilIdle does not run.
        val link = SyncLink(wear, prefs, CoroutineScope(scope.coroutineContext + Job()), clock = { scope.testScheduler.currentTime }, log = { logs += it })
            .also { it.attach(endpoint) }
    }

    private val bytes = "{}".toByteArray()

    @Test
    fun sendsOnlyToTheNearbyNodeWithTheCapability() = runTest {
        val rig = Rig(this, on = true)
        rig.wear.capable = listOf(far, near)
        rig.link.refresh()
        assertEquals("the sync is told the peer is connected", 1, rig.endpoint.connects)
        assertTrue(rig.link.send(bytes))
        advanceUntilIdle()
        assertEquals(listOf(near.id), rig.wear.sent.map { it.first })
        assertEquals(listOf(SyncLink.PATH), rig.wear.sent.map { it.second })
    }

    @Test
    fun theSendRuleTakesOnlyOneNearbyNodeWithTheCapability() {
        assertEquals(near, SendRule.target(listOf(far, near)))
        assertNull("not nearby, even when it is the only one", SendRule.target(listOf(far)))
        assertNull("none", SendRule.target(emptyList()))
        assertNull("two nearby: which one is the peer is not known, so neither", SendRule.target(listOf(near, other)))
    }

    @Test
    fun nothingIsSentWithTheSwitchOff() = runTest {
        val rig = Rig(this, on = false)
        rig.wear.capable = listOf(near)
        rig.link.start()
        advanceUntilIdle()
        rig.link.refresh()
        assertEquals("the capability is withdrawn at start", listOf(false), rig.wear.advertised)
        assertEquals(0, rig.endpoint.connects)
        assertFalse(rig.link.send(bytes))
        advanceUntilIdle()
        assertTrue(rig.wear.sent.isEmpty())
    }

    @Test
    fun nothingIsSentToANodeThatIsNotNearbyEvenIfItIsTheOnlyOne() = runTest {
        val rig = Rig(this, on = true)
        rig.wear.capable = listOf(far)
        rig.link.refresh()
        assertEquals(0, rig.endpoint.connects)
        assertFalse(rig.link.send(bytes))
        advanceUntilIdle()
        assertTrue(rig.wear.sent.isEmpty())
    }

    @Test
    fun nearbyIsCheckedAgainAtTheMomentOfSending() = runTest {
        val rig = Rig(this, on = true)
        rig.wear.capable = listOf(near)
        rig.link.refresh()
        assertTrue(rig.link.send(bytes))
        // Before the queued message goes out, the node is reachable only through another path.
        rig.wear.capable = listOf(near.copy(nearby = false))
        advanceUntilIdle()
        assertTrue("not sent", rig.wear.sent.isEmpty())
        assertEquals("the sync is told the peer is gone", 1, rig.endpoint.disconnects)
    }

    @Test
    fun aFailedSendLeavesTheOutboxAndSchedulesARetry() = runTest {
        val rig = Rig(this, on = true)
        rig.wear.capable = listOf(near)
        rig.link.refresh()
        rig.endpoint.waiting = 1
        rig.wear.failSends = true
        assertTrue("queued", rig.link.send(bytes))
        runCurrent()
        assertTrue(rig.wear.sent.isEmpty())
        assertEquals("the sync is told the peer is gone, so it keeps its outbox", 1, rig.endpoint.disconnects)
        assertNotNull("the error is shown", rig.link.report.value.lastError)
        rig.wear.failSends = false
        advanceTimeBy(SyncLink.FAILURE_BASE_MILLIS - 100)
        runCurrent()
        assertEquals("no retry before the backoff", 1, rig.endpoint.connects)
        advanceTimeBy(200)
        runCurrent()
        assertEquals("the retry connects again (hello and outbox again)", 2, rig.endpoint.connects)
    }

    @Test
    fun theBackoffIsBounded() {
        val delays = (0..20).map { SyncLink.backoff(it, SyncLink.FAILURE_BASE_MILLIS) }
        assertEquals(SyncLink.FAILURE_BASE_MILLIS, delays[0])
        assertEquals(2 * SyncLink.FAILURE_BASE_MILLIS, delays[1])
        assertTrue(delays.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(SyncLink.MAX_BACKOFF_MILLIS, delays.last())
        assertTrue(delays.all { it <= SyncLink.MAX_BACKOFF_MILLIS })
    }

    @Test
    fun retriesStopAfterTheLastAttemptUntilSomethingHappens() = runTest {
        val rig = Rig(this, on = true)
        rig.wear.capable = listOf(near)
        rig.link.refresh()
        rig.wear.failSends = true
        rig.endpoint.waiting = 1
        // Every reconnection sends again and fails again.
        repeat(SyncLink.MAX_ATTEMPTS + 5) {
            rig.link.send(bytes)
            advanceTimeBy(SyncLink.MAX_BACKOFF_MILLIS + 1)
            runCurrent()
        }
        val connects = rig.endpoint.connects
        assertTrue("bounded: $connects", connects <= SyncLink.MAX_ATTEMPTS + 1)
        advanceTimeBy(10 * SyncLink.MAX_BACKOFF_MILLIS)
        runCurrent()
        assertEquals("no more retries", connects, rig.endpoint.connects)
        rig.wear.failSends = false
        rig.link.onCapabilityChanged()
        runCurrent()
        assertEquals("an event starts again", connects + 1, rig.endpoint.connects)
    }

    @Test
    fun bytesFromAnUnexpectedNodeAreDropped() = runTest {
        val rig = Rig(this, on = true)
        rig.wear.capable = listOf(near)
        rig.link.onMessage(other.id, SyncLink.PATH, bytes)
        advanceUntilIdle()
        assertTrue("from a node without the capability: dropped", rig.endpoint.received.isEmpty())
        rig.link.onMessage(near.id, "/bigalarm/v1/other", bytes)
        advanceUntilIdle()
        assertTrue("another path: dropped", rig.endpoint.received.isEmpty())
        rig.link.onMessage(near.id, SyncLink.PATH, bytes)
        advanceUntilIdle()
        assertEquals("from the node with the capability: taken", 1, rig.endpoint.received.size)
        assertEquals("its arrival is the last contact", testScheduler.currentTime, rig.prefs.contact)
    }

    @Test
    fun receivedBytesAreIgnoredWithTheSwitchOff() = runTest {
        val rig = Rig(this, on = false)
        rig.wear.capable = listOf(near)
        rig.link.onMessage(near.id, SyncLink.PATH, bytes)
        advanceUntilIdle()
        assertTrue(rig.endpoint.received.isEmpty())
        assertEquals(0, rig.endpoint.connects)
    }

    @Test
    fun connectAndDisconnectReachTheRunnerOnceEach() = runTest {
        val rig = Rig(this, on = true)
        rig.wear.capable = listOf(near)
        repeat(3) { rig.link.onCapabilityChanged() }
        rig.link.kick()
        rig.link.refresh()
        advanceUntilIdle()
        assertEquals(1, rig.endpoint.connects)
        assertEquals(0, rig.endpoint.disconnects)
        rig.wear.capable = emptyList()
        repeat(3) { rig.link.onCapabilityChanged() }
        rig.link.refresh()
        advanceUntilIdle()
        assertEquals(1, rig.endpoint.connects)
        assertEquals(1, rig.endpoint.disconnects)
    }

    @Test
    fun theQueueIsBoundedAndMessagesAreSpaced() = runTest {
        val rig = Rig(this, on = true)
        rig.wear.capable = listOf(near)
        rig.link.refresh()
        val taken = (1..SyncLink.QUEUE + 50).count { rig.link.send(bytes) }
        assertTrue("at most the queue's size taken at once: $taken", taken <= SyncLink.QUEUE + 1)
        advanceUntilIdle()
        assertEquals(taken, rig.wear.sent.size)
        val gaps = rig.wear.sentAt.zipWithNext { a, b -> b - a }
        assertTrue("one at a time, at least ${SyncLink.GAP_MILLIS} ms apart", gaps.all { it >= SyncLink.GAP_MILLIS })
    }

    @Test
    fun theListenerReturnsQuickly() = runTest {
        val rig = Rig(this, on = true)
        rig.wear.capable = listOf(near)
        rig.endpoint.gate = CompletableDeferred()
        val started = System.nanoTime()
        rig.link.onMessage(near.id, SyncLink.PATH, bytes)
        val tookMillis = (System.nanoTime() - started) / 1_000_000
        assertTrue("returned in $tookMillis ms", tookMillis < 50)
        runCurrent()
        assertTrue("the work is still waiting", rig.endpoint.received.isEmpty())
        rig.endpoint.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, rig.endpoint.received.size)
    }

    @Test
    fun turningTheSwitchOnAdvertisesAndConnectsAndOffStopsEverything() = runTest {
        val rig = Rig(this, on = false)
        rig.wear.capable = listOf(near)
        rig.link.setEnabled(true)
        advanceUntilIdle()
        assertTrue(rig.prefs.on)
        assertEquals(listOf(true), rig.wear.advertised)
        assertEquals(1, rig.endpoint.connects)
        rig.wear.failSends = true
        rig.link.send(bytes)
        rig.link.setEnabled(false)
        rig.wear.failSends = false
        advanceUntilIdle()
        assertFalse(rig.prefs.on)
        assertEquals(listOf(true, false), rig.wear.advertised)
        assertEquals(1, rig.endpoint.disconnects)
        assertTrue("what was queued is not sent after the switch went off", rig.wear.sent.isEmpty())
        assertFalse(rig.link.send(bytes))
        advanceTimeBy(10 * SyncLink.MAX_BACKOFF_MILLIS)
        runCurrent()
        assertEquals("no retry after off", 1, rig.endpoint.connects)
    }

    @Test
    fun aMessageOfAnotherVersionMarksTheOtherAppIncompatible() = runTest {
        val rig = Rig(this, on = true)
        rig.wear.capable = listOf(near)
        rig.link.onMessage(near.id, SyncLink.PATH, "{\"p\":\"bigalarm-sync\",\"v\":2}".toByteArray())
        advanceUntilIdle()
        assertTrue(rig.link.report.value.incompatible)
    }

    @Test
    fun noWearLinkIsReportedAndNothingIsSent() = runTest {
        val rig = Rig(this, on = true)
        rig.wear.noWearLink = true
        rig.link.refresh()
        assertEquals(ServicesState.NO_WEAR_LINK, rig.link.report.value.services.state)
        assertFalse(rig.link.send(bytes))
        assertEquals(0, rig.endpoint.connects)
    }

    @Test
    fun aLocalChangeWithNoPeerConnectedLooksForOne() = runTest {
        val rig = Rig(this, on = true)
        rig.link.refresh()
        assertEquals(0, rig.endpoint.connects)
        rig.wear.capable = listOf(near)
        rig.link.afterStep(
            com.akvalentine.bigalarm.core.SyncStep(
                com.akvalentine.bigalarm.core.SyncState("self", 1),
                listOf(com.akvalentine.bigalarm.core.SyncEffect.Enqueue(com.akvalentine.bigalarm.core.OutboxEntry.action("e"))),
                emptyList(),
            ),
        )
        advanceUntilIdle()
        assertEquals(1, rig.endpoint.connects)
    }

    @Test
    fun theDiagnosticsShowEveryFactWithIdsShortened() {
        val zone = java.time.ZoneId.of("UTC")
        val report = LinkReport(
            enabled = true,
            services = Services(ServicesState.OK, 252_635_000L),
            nodes = listOf(NodeReport("abcdef0123456789", "Pixel 7", nearby = true, capable = true)),
            target = "abcdef0123456789",
            lastSentAt = 60_000L, lastSentBytes = 312, lastReceivedAt = 120_000L, lastReceivedBytes = 98,
            lastError = "Not sent (40 bytes): no nearby node with the capability", lastErrorAt = 180_000L,
            lastContact = 120_000L, waiting = 2,
        )
        val lines = LinkDiagnostics.lines(report, "12345678-aaaa-4bbb-8ccc-dddddddddddd", "watch", zone, true, 200_000L)
            .associate { it.label to it.value }
        assertEquals("on", lines["Sync"])
        assertEquals("252635000, OK", lines["Play services"])
        assertEquals("12345678", lines["This watch"])
        assertEquals("Pixel 7; nearby: yes; Big Alarm sync: yes", lines["Node abcdef01"])
        assertEquals("abcdef01", lines["Sending to"])
        assertEquals("00:01, 312 bytes", lines["Last sent"])
        assertEquals("00:02, 98 bytes", lines["Last received"])
        assertEquals("2", lines["Changes waiting"])
        assertEquals("00:03: Not sent (40 bytes): no nearby node with the capability", lines["Last error"])
        assertTrue("no full id anywhere", lines.values.none { it.contains("abcdef0123456789") || it.contains("aaaa-4bbb") })
    }

    @Test
    fun logsCarryIdsAndSizesNeverNames() = runTest {
        val rig = Rig(this, on = true)
        rig.wear.capable = listOf(near.copy(displayName = "Private Watch Name"))
        rig.link.refresh()
        rig.link.send(bytes)
        rig.link.onMessage(near.id, SyncLink.PATH, bytes)
        advanceUntilIdle()
        assertTrue(rig.logs.isNotEmpty())
        assertTrue(rig.logs.none { it.contains("Private Watch Name") })
    }
}
