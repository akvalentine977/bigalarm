package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.LinkFacts
import com.akvalentine.bigalarm.core.LinkState
import com.akvalentine.bigalarm.core.LinkStates
import com.akvalentine.bigalarm.core.PeerPhase
import com.akvalentine.bigalarm.core.ServicesState
import com.akvalentine.bigalarm.core.SyncCodec
import com.akvalentine.bigalarm.core.SyncEffect
import com.akvalentine.bigalarm.core.SyncStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/** A node of the Wear OS network as the link sees it. Its [displayName] is for the diagnostics screen only, never a log. */
data class LinkNode(val id: String, val displayName: String, val nearby: Boolean) {
    override fun toString(): String = "Node(${id.take(8)}, nearby=$nearby)"
}

/** Play services on this device: [state], and its version when it is installed. */
data class Services(val state: ServicesState, val version: Long?)

/** Thrown by [WearApi] when this device has no Wear OS link (the Wearable API is not available here). */
class NoWearLinkException(message: String) : Exception(message)

/**
 * The seam over Play services' Wearable clients (the apps' `GmsWearApi`); tests put a fake or an
 * in-process pipe in its place. Only these calls exist: no DataClient, no ChannelClient.
 */
interface WearApi {
    /** Whether Play services is there, and its version. Cheap; no IPC to the Wearable API. */
    fun services(): Services

    /** The reachable nodes that advertise [SyncLink.CAPABILITY] now, with whether each is nearby. */
    suspend fun capableNodes(): List<LinkNode>

    /** Every connected node (for the diagnostics screen and to tell a node without the app). */
    suspend fun connectedNodes(): List<LinkNode>

    /** Hands [data] to Play services for node [nodeId] on [path]; throws if it is refused. */
    suspend fun send(nodeId: String, path: String, data: ByteArray)

    /** Adds ([on]) or removes this device's [SyncLink.CAPABILITY]. */
    suspend fun advertise(on: Boolean)
}

/** What the sync tells the link: the pairing, a newcomer to confirm, whether it has the peer, its outbox size. */
data class EndpointSummary(val phase: PeerPhase, val candidate: String?, val connected: Boolean, val waiting: Int)

/** The sync as the link drives it: [SyncRunner]. */
interface SyncEndpoint {
    suspend fun receive(message: ByteArray)
    suspend fun peerConnected()
    suspend fun peerDisconnected()
    suspend fun summary(): EndpointSummary

    /** The user accepts [origin], which said hello in the peer's place, as the new peer. */
    suspend fun confirmPeer(origin: String)
}

/** Where the link keeps the switch and the time of the last contact (each app's settings). */
interface LinkPrefs {
    fun enabled(): Boolean
    fun setEnabled(on: Boolean)
    fun lastContact(): Long?
    fun setLastContact(at: Long)
}

/** One connected node on the diagnostics screen. */
data class NodeReport(val id: String, val displayName: String, val nearby: Boolean, val capable: Boolean)

/** Everything the diagnostics screen shows. Ids, sizes and times; no alarm names. */
data class LinkReport(
    val enabled: Boolean = false,
    val services: Services = Services(ServicesState.OK, null),
    val nodes: List<NodeReport> = emptyList(),
    /** The node records go to now (the send rule's choice), or null. */
    val target: String? = null,
    val lastSentAt: Long? = null,
    val lastSentBytes: Int? = null,
    val lastReceivedAt: Long? = null,
    val lastReceivedBytes: Int? = null,
    val lastError: String? = null,
    val lastErrorAt: Long? = null,
    val lastContact: Long? = null,
    val incompatible: Boolean = false,
    val waiting: Int = 0,
    val phase: PeerPhase = PeerPhase.NONE,
    val candidate: String? = null,
    val nodeWithoutApp: Boolean = false,
)

/**
 * The one rule of where a sync record may go (the owner's ruling of 26 Dec 2026: direct
 * connection only). Of the nodes that advertise the capability, only one that is nearby
 * ([LinkNode.nearby], Play services' `Node.isNearby`: directly connected, not through Google's
 * servers); and only when exactly one is, since with two the peer cannot be told apart. Nothing
 * else decides a destination: [SyncLink] asks this function again for every message, at the
 * moment it is sent.
 */
object SendRule {
    fun target(capable: List<LinkNode>): LinkNode? = capable.filter { it.nearby }.singleOrNull()
}

/**
 * The watch-phone link (plan milestone 5, part B) over the Wear OS MessageClient, as the sync's
 * [SyncTransport]: it finds the other app by its versioned capability ([CAPABILITY]), sends one
 * record per message on one path ([PATH]) to the node [SendRule] picks, hands what arrives to the
 * sync ([SyncEndpoint], the [SyncRunner]), and tells it when the peer comes and goes.
 *
 * - **The switch.** Off by default ([LinkPrefs.enabled]). Off, the link is part A's no-peer
 *   transport: [send] refuses everything, nothing received is used, and the capability is
 *   withdrawn, so the other app does not see this one. On, the capability is added and the link
 *   looks for the peer; the first meeting is the sync's union merge.
 * - **Sending.** [send] never blocks the sync's transaction: it puts the bytes on a bounded queue
 *   ([QUEUE]) and returns at once; false when sync is off, no peer is connected, or the queue is
 *   full. One coroutine sends them one at a time, at least [GAP_MILLIS] apart, each to
 *   the node [SendRule] picks at that moment. A send Play services accepted is not a delivery:
 *   only the sync's receipts count (its outbox keeps every change until one names it).
 * - **Failure and recovery.** A failed send (or no nearby peer when one is due) drops what is
 *   queued, tells the sync the peer is gone, and schedules another attempt after [backoff] (from
 *   [FAILURE_BASE_MILLIS], doubling, at most [MAX_BACKOFF_MILLIS], at most [MAX_ATTEMPTS] until
 *   something happens). Each attempt that finds the peer is a new connection: the sync sends its
 *   inventory and its whole outbox again. While the outbox is not empty after a connection, the
 *   same is done again from [PENDING_BASE_MILLIS]. The link looks again ([kick]) when Play
 *   services says the capability changed, when the process starts, when the app comes to the
 *   front, when a message arrives, and after a local change made while no peer is connected.
 * - **Receiving.** [onMessage] (the listener service's callback) returns at once and hands the
 *   work to [scope]. Only bytes on [PATH] from a node that advertises the capability are passed
 *   on; the sync then takes them only from its peer's origin (part A). A node id is Play services'
 *   id of a device on the Wear network; the origin id is this app's own id of an install
 *   (`DeviceOrigin`). The two are not tied: the node decides where bytes may come from and go to,
 *   the origin which records are taken.
 *
 * Logs carry node ids (shortened), sizes and times; never an alarm's or a device's name.
 */
class SyncLink(
    private val api: WearApi,
    private val prefs: LinkPrefs,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    private val gapMillis: Long = GAP_MILLIS,
    private val sendTimeoutMillis: Long = SEND_TIMEOUT_MILLIS,
) : SyncTransport {
    private lateinit var endpoint: SyncEndpoint

    /** The sync this link serves; set once, right after both are made (each needs the other). */
    fun attach(endpoint: SyncEndpoint) {
        this.endpoint = endpoint
    }

    private val queue = Channel<ByteArray>(QUEUE)

    /** The node records go to, as of the last look; null when there is none. */
    @Volatile
    private var target: LinkNode? = null

    /** Serialises every look at the nodes and every connect and disconnect told to the sync. */
    private val looks = Mutex()

    private val retries = Mutex()
    private var retryJob: Job? = null
    private var retryAt = Long.MAX_VALUE
    private var attempt = 0

    private val _report = MutableStateFlow(LinkReport(enabled = prefs.enabled(), lastContact = prefs.lastContact()))

    /** What the diagnostics screen shows; updated as things happen. */
    val report: StateFlow<LinkReport> = _report

    init {
        scope.launch { sendLoop() }
    }

    // ---- Events ----

    /** Every start of the process: the capability as the switch says, and a first look. */
    fun start() {
        scope.launch {
            advertise(prefs.enabled())
            refresh()
        }
    }

    /** The switch. On: advertise, look for the peer. Off: withdraw, stop sending, tell the sync the peer is gone. */
    suspend fun setEnabled(on: Boolean) {
        prefs.setEnabled(on)
        _report.update { it.copy(enabled = on) }
        log("Sync switched ${if (on) "on" else "off"}")
        if (on) {
            advertise(true)
            resetRetries()
            refresh()
        } else {
            cancelRetry()
            drainQueue()
            advertise(false)
            looks.withLock { disconnect() }
            update()
        }
    }

    /** The switch, from a screen: done in the link's own scope, so leaving the screen does not cut it short. */
    fun turn(on: Boolean) {
        prefs.setEnabled(on)
        scope.launch { setEnabled(on) }
    }

    /** The user confirmed [candidate] as the new peer (one tap on the device that sees it): the sync starts a first meeting with it. */
    fun confirm(candidate: String) {
        scope.launch {
            log("New peer ${candidate.take(8)} confirmed")
            endpoint.confirmPeer(candidate)
            resetRetries()
            refresh()
        }
    }

    /** Looks again soon (the app came to the front, a local change, a capability change); restarts the retries. */
    fun kick() {
        scope.launch {
            resetRetries()
            refresh()
        }
    }

    /** From the listener service: Play services says the capability's nodes changed. */
    fun onCapabilityChanged() = kick()

    /** From the sync's observer: a change waits for the peer and none is connected, so look for one. */
    fun afterStep(step: SyncStep) {
        if (!step.state.connected && step.effects.any { it is SyncEffect.Enqueue }) kick()
    }

    /**
     * From the listener service: [data] arrived from node [source] on [path]. Returns at once;
     * the work runs in [scope].
     */
    fun onMessage(source: String, path: String, data: ByteArray) {
        if (path != PATH) {
            log("Dropped a message on another path (${data.size} bytes from ${source.take(8)})")
            return
        }
        scope.launch { received(source, data) }
    }

    // ---- Looking ----

    /** Looks at the nodes now and tells the sync if the peer came or went. */
    suspend fun refresh() {
        looks.withLock { look(cycle = false) }
        afterLook()
    }

    /** Reads every connected node for the diagnostics screen. */
    suspend fun diagnose() {
        refresh()
        val nodes = try {
            api.connectedNodes()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error("Could not list the connected nodes: ${e.javaClass.simpleName}")
            return
        }
        val capable = try {
            api.capableNodes().map { it.id }.toSet()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptySet()
        }
        _report.update { r -> r.copy(nodes = nodes.map { NodeReport(it.id, it.displayName, it.nearby, it.id in capable) }) }
    }

    /** The overall state, for the screens. */
    suspend fun state(): LinkState {
        update()
        val r = _report.value
        return LinkStates.of(
            LinkFacts(
                enabled = r.enabled, services = r.services.state, peer = r.phase, candidate = r.candidate, target = r.target != null,
                nodeWithoutApp = r.nodeWithoutApp, incompatible = r.incompatible, waiting = r.waiting, lastContact = r.lastContact,
            ),
        )
    }

    /**
     * Lock [looks] held: the nodes now, the send rule's choice, and the sync told of a change. With
     * [cycle], a peer still connected is disconnected and connected again (a fresh hello and the
     * whole outbox).
     */
    private suspend fun look(cycle: Boolean): LinkNode? {
        if (!prefs.enabled()) {
            disconnect()
            return null
        }
        val services = api.services()
        if (services.state != ServicesState.OK) {
            _report.update { it.copy(services = services) }
            disconnect()
            return null
        }
        val (capable, others) = try {
            val capable = api.capableNodes()
            val ids = capable.map { it.id }.toSet()
            capable to api.connectedNodes().filter { it.id !in ids }
        } catch (e: NoWearLinkException) {
            _report.update { it.copy(services = Services(ServicesState.NO_WEAR_LINK, services.version)) }
            disconnect()
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error("Could not look for the peer: ${e.javaClass.simpleName}")
            disconnect()
            return null
        }
        val chosen = SendRule.target(capable)
        _report.update { it.copy(services = services, target = chosen?.id, nodeWithoutApp = others.isNotEmpty()) }
        val connected = endpoint.summary().connected
        if (chosen == null) {
            target = null
            if (connected) {
                log("Peer gone (capable nodes: ${capable.joinToString()})")
                endpoint.peerDisconnected()
            }
            return null
        }
        val changed = target?.id != chosen.id
        target = chosen
        if (connected && (cycle || changed)) endpoint.peerDisconnected()
        if (!connected || cycle || changed) {
            log("Peer connected: $chosen")
            endpoint.peerConnected()
        }
        return chosen
    }

    /** Lock [looks] held: no target; the sync told the peer is gone if it had it. */
    private suspend fun disconnect() {
        target = null
        _report.update { it.copy(target = null) }
        if (endpoint.summary().connected) endpoint.peerDisconnected()
    }

    private suspend fun advertise(on: Boolean) {
        try {
            api.advertise(on)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error("Could not ${if (on) "add" else "remove"} the capability: ${e.javaClass.simpleName}")
        }
    }

    // ---- Sending ----

    override fun send(message: ByteArray): Boolean {
        if (!prefs.enabled() || target == null) return false
        if (queue.trySend(message).isSuccess) return true
        log("Send queue full; ${message.size} bytes left to the next connection")
        scheduleRetry(PENDING_BASE_MILLIS)
        return false
    }

    private suspend fun sendLoop() {
        for (bytes in queue) {
            if (!prefs.enabled()) continue
            val sentTo = try {
                // The rule, again, now: only a nearby node with the capability.
                val node = SendRule.target(api.capableNodes())
                if (node == null) {
                    error("Not sent (${bytes.size} bytes): no nearby node with the capability")
                    null
                } else {
                    withTimeout(sendTimeoutMillis) { api.send(node.id, PATH, bytes) }
                    node
                }
            } catch (e: TimeoutCancellationException) {
                error("Not sent (${bytes.size} bytes): no answer from Play services in $sendTimeoutMillis ms")
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error("Not sent (${bytes.size} bytes): ${e.javaClass.simpleName} ${e.message?.take(60).orEmpty()}")
                null
            }
            if (sentTo != null) {
                val at = clock()
                _report.update { it.copy(lastSentAt = at, lastSentBytes = bytes.size) }
                log("Sent ${bytes.size} bytes to ${sentTo.id.take(8)}")
                delay(gapMillis)
            } else {
                failed()
            }
        }
    }

    /** A send failed: what is queued is dropped, the sync is told the peer is gone (it keeps its outbox), and a retry is set. */
    private suspend fun failed() {
        drainQueue()
        looks.withLock { disconnect() }
        scheduleRetry(FAILURE_BASE_MILLIS)
        update()
    }

    private fun drainQueue() {
        var dropped = 0
        while (queue.tryReceive().isSuccess) dropped++
        if (dropped > 0) log("Dropped $dropped queued messages (they wait in the outbox or are made again)")
    }

    // ---- Retries ----

    private suspend fun resetRetries() = retries.withLock { attempt = 0 }

    private suspend fun cancelRetry() = retries.withLock {
        retryJob?.cancel()
        retryJob = null
        retryAt = Long.MAX_VALUE
    }

    /** Sets the next attempt [backoff] from now, unless one is due sooner; none once [MAX_ATTEMPTS] are used. */
    private fun scheduleRetry(base: Long) {
        scope.launch {
            retries.withLock {
                if (!prefs.enabled()) return@withLock
                if (attempt >= MAX_ATTEMPTS) {
                    log("No more retries until the next event")
                    return@withLock
                }
                val wait = backoff(attempt, base)
                val at = clock() + wait
                if (retryJob?.isActive == true && retryAt <= at) return@withLock
                retryJob?.cancel()
                attempt++
                retryAt = at
                log("Next attempt in ${wait / 1000} s (attempt $attempt)")
                retryJob = scope.launch {
                    delay(wait)
                    retries.withLock {
                        retryJob = null
                        retryAt = Long.MAX_VALUE
                    }
                    looks.withLock { look(cycle = true) }
                    afterLook()
                }
            }
        }
    }

    /** After a connection: while changes still wait for receipts and a peer may be there, look again later. */
    private suspend fun afterLook() {
        update()
        val r = _report.value
        if (r.waiting == 0) {
            resetRetries()
        } else if (r.target != null) {
            scheduleRetry(PENDING_BASE_MILLIS)
        }
    }

    // ---- Receiving ----

    private suspend fun received(source: String, data: ByteArray) {
        if (!prefs.enabled()) {
            log("Ignored ${data.size} bytes from ${source.take(8)}: sync is off")
            return
        }
        val capable = try {
            api.capableNodes()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error("Dropped ${data.size} bytes: could not check the sender (${e.javaClass.simpleName})")
            return
        }
        if (capable.none { it.id == source }) {
            log("Dropped ${data.size} bytes from ${source.take(8)}: not a node with the capability")
            return
        }
        val at = clock()
        val decoded = SyncCodec.decode(data)
        val incompatible = decoded is SyncCodec.Decoded.Rejected &&
            (decoded.reason == SyncCodec.Reason.UNSUPPORTED_VERSION || decoded.reason == SyncCodec.Reason.WRONG_PROTOCOL)
        prefs.setLastContact(at)
        _report.update { it.copy(lastReceivedAt = at, lastReceivedBytes = data.size, lastContact = at, incompatible = incompatible) }
        log("Received ${data.size} bytes from ${source.take(8)}")
        // The peer is there: connected first, so this device's answer can go out.
        looks.withLock { look(cycle = false) }
        endpoint.receive(data)
        afterLook()
    }

    // ---- The report ----

    private fun error(text: String) {
        val at = clock()
        log(text)
        _report.update { it.copy(lastError = text, lastErrorAt = at) }
    }

    /** The sync's side of the report: the pairing, a newcomer, the outbox. */
    private suspend fun update() {
        val s = endpoint.summary()
        _report.update {
            it.copy(enabled = prefs.enabled(), waiting = s.waiting, phase = s.phase, candidate = s.candidate, lastContact = prefs.lastContact())
        }
    }

    companion object {
        /** The capability both apps advertise while sync is on; versioned with the wire format. */
        const val CAPABILITY = "bigalarm_sync_v1"

        /** The one path every sync message travels on. */
        const val PATH = "/bigalarm/v1/sync"

        /** At most this many messages wait to be sent; more are refused (they stay in the outbox). */
        const val QUEUE = 512

        /** At least this long between two messages: at most 20 a second. */
        const val GAP_MILLIS = 50L
        const val SEND_TIMEOUT_MILLIS = 15_000L

        /** The first retry after a failed send. */
        const val FAILURE_BASE_MILLIS = 5_000L

        /** The first resend while changes still wait for the peer's receipts. */
        const val PENDING_BASE_MILLIS = 60_000L
        const val MAX_BACKOFF_MILLIS = 15 * 60_000L

        /** Retries in a row before the link waits for an event (a capability change, a message, the app opened). */
        const val MAX_ATTEMPTS = 10

        /** The wait before retry [attempt] (from 0): [base] doubled each time, at most [MAX_BACKOFF_MILLIS]. */
        fun backoff(attempt: Int, base: Long): Long {
            var wait = base
            repeat(attempt.coerceAtMost(30)) { wait = (wait * 2).coerceAtMost(MAX_BACKOFF_MILLIS) }
            return wait.coerceAtMost(MAX_BACKOFF_MILLIS)
        }
    }
}
