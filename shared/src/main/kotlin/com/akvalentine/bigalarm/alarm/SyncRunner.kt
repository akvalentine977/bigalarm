package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.ActionKind
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.AlarmSyncStatus
import com.akvalentine.bigalarm.core.DefinitionRecord
import com.akvalentine.bigalarm.core.PeerPhase
import com.akvalentine.bigalarm.core.Rank
import com.akvalentine.bigalarm.core.Receipt
import com.akvalentine.bigalarm.core.Revision
import com.akvalentine.bigalarm.core.RingCommand
import com.akvalentine.bigalarm.core.RingEffect
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.RingOutcome
import com.akvalentine.bigalarm.core.RingStep
import com.akvalentine.bigalarm.core.ScheduleReport
import com.akvalentine.bigalarm.core.Staged
import com.akvalentine.bigalarm.core.SyncCodec
import com.akvalentine.bigalarm.core.SyncEffect
import com.akvalentine.bigalarm.core.SyncEngine
import com.akvalentine.bigalarm.core.SyncEvent
import com.akvalentine.bigalarm.core.SyncMessage
import com.akvalentine.bigalarm.core.SyncOverview
import com.akvalentine.bigalarm.core.SyncRecord
import com.akvalentine.bigalarm.core.SyncState
import com.akvalentine.bigalarm.core.SyncStatus
import com.akvalentine.bigalarm.core.SyncStep
import com.akvalentine.bigalarm.core.SyncedAlarm
import com.akvalentine.bigalarm.data.AlarmDao
import com.akvalentine.bigalarm.data.AlarmEntity
import com.akvalentine.bigalarm.data.AlarmRepository
import com.akvalentine.bigalarm.data.DeletedAlarmEntity
import com.akvalentine.bigalarm.data.SyncActionEntity
import com.akvalentine.bigalarm.data.SyncDao
import com.akvalentine.bigalarm.data.SyncOutboxEntity
import com.akvalentine.bigalarm.data.SyncPeerViewEntity
import com.akvalentine.bigalarm.data.SyncStagedEntity
import com.akvalentine.bigalarm.data.SyncStateEntity
import com.akvalentine.bigalarm.data.Transactions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.withLock
import java.time.ZonedDateTime
import java.util.UUID

/**
 * The way out to the other device. [SyncLink] is the real one (the Wear OS MessageClient, to a
 * directly connected peer only); [NoPeer] sends nothing (tests, and what the link is while sync
 * is switched off).
 */
interface SyncTransport {
    /** Hands one encoded message to the directly connected peer, without waiting; false when there is none. */
    fun send(message: ByteArray): Boolean

    companion object {
        /** No other device: nothing is sent, nothing is ever received. */
        val NoPeer: SyncTransport = object : SyncTransport {
            override fun send(message: ByteArray): Boolean = false
        }
    }
}

/** How this device scheduled one definition, for the receipts and records it sends. */
fun interface ScheduleReporter {
    suspend fun report(record: DefinitionRecord): ScheduleReport

    companion object {
        /**
         * From what the scheduler recorded: the attempt a definition is registered for and when
         * it rings; off when it is deleted or switched off with nothing registered (a pending
         * snooze of an alarm switched off still rings, so it is reported); otherwise nothing due.
         */
        fun fromRegistrations(repository: AlarmRepository): ScheduleReporter = ScheduleReporter { record ->
            val registered = if (record.gone) null else repository.registrations()[record.uuid]
            when {
                registered != null -> ScheduleReport(ScheduleReport.State.SCHEDULED, registered.dueAt)
                record.gone || record.alarm?.enabled != true -> ScheduleReport(ScheduleReport.State.OFF)
                else -> ScheduleReport(ScheduleReport.State.NONE)
            }
        }
    }
}

/**
 * The user's writes to a definition, as [AlarmActions] makes them: storing an alarm with its
 * identity, the list's switch, a delete. [direct] writes them as the app always has; the sync
 * runner writes them through the sync engine, with a revision and an outbox entry, in one
 * transaction.
 */
interface DefinitionWrites {
    /** Inserts or updates [alarm] with [identity]; returns the row id. */
    suspend fun store(alarm: Alarm, identity: AlarmIdentity): Long

    suspend fun setEnabledByUser(id: Long, enabled: Boolean, origin: String, pinnedEpochDay: Long?)

    suspend fun delete(id: Long, deletedAt: Long, origin: String)

    companion object {
        fun direct(repository: AlarmRepository): DefinitionWrites = object : DefinitionWrites {
            override suspend fun store(alarm: Alarm, identity: AlarmIdentity): Long = repository.store(alarm, identity)

            override suspend fun setEnabledByUser(id: Long, enabled: Boolean, origin: String, pinnedEpochDay: Long?) =
                repository.setEnabledByUser(id, enabled, origin, pinnedEpochDay)

            override suspend fun delete(id: Long, deletedAt: Long, origin: String) = repository.delete(id, deletedAt, origin)
        }
    }
}

/**
 * Runs the sync engine ([SyncEngine]) against the database (schema version 4), one decision at a
 * time: under the scheduler's lock (the one every ringing decision and reconcile holds), it loads
 * the state, lets the engine decide, and writes everything the decision changes in ONE
 * transaction ([transactions]): the alarm row or tombstone, its revision, the counter, the
 * outbox, the action log, what the peer holds, and any ringing decision a received Dismiss or
 * Snooze calls for (made by the [RingCoordinator] inside the same transaction, so a received
 * Dismiss is persisted exactly when the ring it stops is). Only then does anything leave: the
 * registrations are reconciled, the ringing service is told, and messages go to [transport].
 * A process that dies after the commit loses nothing: the outbox is sent again at the next
 * connection, and every start reconciles the registrations.
 *
 * Both apps' writes go through it ([DefinitionWrites], used by [AlarmActions]) and every local
 * Dismiss and Snooze is recorded through it ([RingActionLog], called by the coordinator inside the
 * decision's own transaction). With no peer ([SyncTransport.NoPeer]) a change only gets its
 * revision and an action is only logged (forgotten after two days): no outbox, nothing sent, and
 * the registrations, rings and screens are what they were without sync.
 *
 * What the transport ([SyncLink], as a [SyncEndpoint]) calls: [receive] for each message,
 * [peerConnected] and [peerDisconnected] when the peer's node comes and goes, [confirmPeer] when
 * the user accepts a new peer, [summary] for the screens. [status], [statusOf] and [statuses] are
 * the honest status (see [SyncStatus]). [log] gets ids and outcomes, never a name; [observer]
 * gets every step after it committed (the link, and tests).
 */
class SyncRunner(
    private val alarms: AlarmDao,
    private val sync: SyncDao,
    private val transactions: Transactions,
    private val scheduler: AlarmScheduler,
    private val coordinator: RingCoordinator,
    private val self: () -> String,
    private val transport: SyncTransport = SyncTransport.NoPeer,
    schedules: ScheduleReporter? = null,
    private val clock: () -> ZonedDateTime = ZonedDateTime::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val log: (String) -> Unit = {},
    private val observer: (SyncStep) -> Unit = {},
) : DefinitionWrites, RingActionLog, SyncEndpoint {
    private val repository = AlarmRepository(alarms)
    private val schedules: ScheduleReporter = schedules ?: ScheduleReporter.fromRegistrations(repository)

    /** In memory only: whether the transport has the peer now. A new process starts without it. */
    @Volatile
    private var connected = false

    init {
        coordinator.attachActionLog(this)
    }

    private val _status = MutableStateFlow(SyncOverview(PeerPhase.NONE, false, 0, 0, 0, 0))

    /** The whole picture after the last decision: whether there is a peer, how many alarms are on both. */
    val status: StateFlow<SyncOverview> = _status

    private fun now(): Long = clock().toInstant().toEpochMilli()

    // ---- The state ----

    /** Everything the engine decides on, as stored now. */
    suspend fun state(): SyncState {
        val row = sync.state()
        val counter = row?.counter ?: (sync.highestRevision() ?: 0L)
        val definitions = HashMap<String, DefinitionRecord>()
        for (e in alarms.getAll()) {
            if (e.uuid.isEmpty()) continue
            val pinned = e.pinnedEpochDay
            definitions[e.uuid] = DefinitionRecord(e.uuid, Revision(e.revision, e.origin), SyncedAlarm.of(e.toIntendedAlarm(), e.generation, pinned))
        }
        // A tombstone wins over a row of the same uuid (delete wins).
        for (t in alarms.getTombstones()) definitions[t.uuid] = DefinitionRecord(t.uuid, Revision(t.revision, t.origin), null, t.deletedAt)
        return SyncState(
            self = self(),
            counter = counter,
            connected = connected,
            peer = row?.peer(),
            definitions = definitions,
            outbox = sync.outbox().associate { it.entryKey to it.toEntry() },
            actions = sync.actions().associate { it.eventId to it.toLogged() },
            peerViews = sync.peerViews().associate { it.alarmUuid to it.toView() },
            staged = sync.staged().associate {
                val expected = it.expectedCounter?.let { c -> Rank(it.expectedGone, Revision(c, it.expectedOrigin ?: "")) }
                it.alarmUuid to Staged(it.alarmUuid, expected, it.record?.let(SyncCodec::decodeDefinition))
            },
        )
    }

    suspend fun statusOf(uuid: String): AlarmSyncStatus = scheduler.lock.withLock { SyncStatus.of(state(), uuid) }

    // ---- Local writes (AlarmActions) ----

    override suspend fun store(alarm: Alarm, identity: AlarmIdentity): Long {
        val stamped = if (alarm.createdAt == 0L) alarm.copy(createdAt = System.currentTimeMillis()) else alarm
        val synced = SyncedAlarm.of(stamped, identity.generation, identity.pinnedEpochDay)
        step { SyncEvent.LocalChange(identity.uuid, synced, null, it) }
        return alarms.getAll().firstOrNull { it.uuid == identity.uuid }?.id ?: 0L
    }

    override suspend fun setEnabledByUser(id: Long, enabled: Boolean, origin: String, pinnedEpochDay: Long?) {
        val row = alarms.get(id) ?: return
        if (row.uuid.isEmpty()) return repository.setEnabledByUser(id, enabled, origin, pinnedEpochDay)
        // As the switch always was: on or off, a new generation, nothing consumed, no snooze.
        val synced = SyncedAlarm.of(row.toIntendedAlarm().copy(enabled = enabled), row.generation + 1, pinnedEpochDay)
        step { SyncEvent.LocalChange(row.uuid, synced, null, it) }
    }

    override suspend fun delete(id: Long, deletedAt: Long, origin: String) {
        val row = alarms.get(id) ?: return
        if (row.uuid.isEmpty()) return repository.delete(id, deletedAt, origin)
        step { SyncEvent.LocalChange(row.uuid, null, deletedAt, it) }
    }

    // ---- Local Dismiss and Snooze (called by the coordinator inside its transaction, lock held) ----

    override suspend fun recorded(event: RingEvent, step: RingStep): (suspend () -> Unit)? {
        val local = when {
            event is RingEvent.UserDismiss && step.outcome == RingOutcome.Dismissed ->
                SyncEvent.LocalAction(newId(), ActionKind.DISMISS, event.key, null, event.now)
            event is RingEvent.UserSnooze && step.outcome == RingOutcome.Snoozed -> {
                val until = step.effects.filterIsInstance<RingEffect.PersistSnooze>().firstOrNull()?.dueAt ?: return null
                SyncEvent.LocalAction(newId(), ActionKind.SNOOZE, event.key, until, event.now)
            }
            else -> return null
        }
        val decided = decide(local)
        return { finish(decided, reconcile = false) }
    }

    // ---- From the transport ----

    /** Every alarm's status (by uuid, deleted ones left out), from one reading of the state. */
    suspend fun statuses(): Map<String, AlarmSyncStatus> = scheduler.lock.withLock {
        val s = state()
        s.definitions.values.filter { !it.gone }.associate { it.uuid to SyncStatus.of(s, it.uuid) }
    }

    /** For the link ([SyncLink]): the pairing, a newcomer waiting to be confirmed, whether the peer is connected, the outbox size. */
    override suspend fun summary(): EndpointSummary = scheduler.lock.withLock {
        val s = state()
        EndpointSummary(SyncStatus.overview(s).peer, s.peer?.candidate, connected, s.outbox.size)
    }

    /** One message from the transport. Anything that does not decode, or is not from the peer to this device, changes nothing. */
    override suspend fun receive(message: ByteArray) {
        scheduler.lock.withLock {
            val peer = sync.state()?.peerOrigin
            when (val decoded = SyncCodec.decodeFor(message, self(), peer)) {
                is SyncCodec.Decoded.Rejected -> log("Rejected a message: ${decoded.reason} (${decoded.detail.take(80)})")
                is SyncCodec.Decoded.Ok -> run(SyncEvent.Received(decoded.message, newId(), now()), reconcile = true)
            }
        }
    }

    override suspend fun peerConnected() = step(reconcile = false) { SyncEvent.PeerConnected(newId(), it) }

    override suspend fun peerDisconnected() = step(reconcile = false) { SyncEvent.PeerDisconnected(it) }

    /** The user accepts [origin], which said hello in the peer's place, as the new peer. */
    override suspend fun confirmPeer(origin: String) = step(reconcile = false) { SyncEvent.ConfirmPeer(origin, newId(), it) }

    /** Housekeeping (forgets actions that can no longer matter); every start of the process. */
    suspend fun tick() = step(reconcile = false) { SyncEvent.Tick(it) }

    // ---- One decision ----

    private class Decided(val step: SyncStep, val rings: List<RingCoordinator.Decided>)

    private suspend fun step(reconcile: Boolean = false, event: (now: Long) -> SyncEvent) {
        scheduler.lock.withLock { run(event(now()), reconcile) }
    }

    /** Lock held: decides [event] in one transaction, then carries it out. */
    private suspend fun run(event: SyncEvent, reconcile: Boolean) {
        val decided = transactions.run { decide(event) }
        finish(decided, reconcile)
    }

    /** Inside a transaction: the engine's decision on the state as stored, and every write of it. */
    private suspend fun decide(event: SyncEvent): Decided {
        val step = SyncEngine.reduce(state(), event)
        val rings = mutableListOf<RingCoordinator.Decided>()
        var meta = false
        for (effect in step.effects) {
            when (effect) {
                is SyncEffect.SetCounter, is SyncEffect.SetPeer -> meta = true
                is SyncEffect.PutDefinition -> write(effect.record)
                is SyncEffect.PutAction -> sync.putAction(SyncActionEntity.from(effect.action))
                is SyncEffect.RemoveAction -> sync.removeAction(effect.eventId)
                is SyncEffect.Enqueue -> sync.enqueue(SyncOutboxEntity.from(effect.entry))
                is SyncEffect.Dequeue -> sync.dequeue(effect.key)
                SyncEffect.ClearOutbox -> sync.clearOutbox()
                is SyncEffect.PutPeerView -> sync.putPeerView(SyncPeerViewEntity.from(effect.uuid, effect.view))
                is SyncEffect.RemovePeerView -> sync.removePeerView(effect.uuid)
                SyncEffect.ClearPeerViews -> sync.clearPeerViews()
                is SyncEffect.PutStaged -> sync.putStaged(
                    SyncStagedEntity(
                        effect.staged.uuid, effect.staged.expected?.revision?.counter, effect.staged.expected?.revision?.origin,
                        effect.staged.expected?.gone ?: false, effect.staged.record?.let(SyncCodec::encodeDefinition),
                    ),
                )
                SyncEffect.ClearStaged -> sync.clearStaged()
                is SyncEffect.Ring -> rings += ring(effect.command)
                else -> Unit
            }
        }
        if (meta || sync.state() == null) sync.putState(SyncStateEntity.of(step.state.counter, step.state.peer))
        return Decided(step, rings)
    }

    /** Writes a definition the engine decided on: the row (kept by its id) or its delete and tombstone. */
    private suspend fun write(record: DefinitionRecord) {
        val row = alarms.getAll().firstOrNull { it.uuid == record.uuid }
        val synced = record.alarm
        if (synced == null) {
            if (row != null) alarms.delete(row.id)
            sync.putTombstone(DeletedAlarmEntity(record.uuid, record.deletedAt ?: now(), record.revision.counter, record.revision.origin))
            return
        }
        // A new version is a user change: nothing consumed in it and no snooze, as every user write.
        val identity = AlarmIdentity(record.uuid, record.revision.counter, synced.generation, record.revision.origin, synced.pinnedEpochDay)
        alarms.upsert(AlarmEntity.from(synced.toAlarm(row?.id ?: 0L), identity))
    }

    /** A ringing decision the sync calls for, made now inside the sync's transaction. */
    private suspend fun ring(command: RingCommand): RingCoordinator.Decided = when (command) {
        is RingCommand.Replaced -> coordinator.decideLocked { RingEvent.Replaced(command.uuid, it) }
        is RingCommand.Deleted -> coordinator.decideLocked { RingEvent.Deleted(command.uuid, it) }
        is RingCommand.Dismiss -> {
            val occurrence = coordinator.isOccurrence(command.root)
            coordinator.decideLocked { RingEvent.RemoteDismiss(command.root, occurrence, it) }
        }
        is RingCommand.Snooze -> {
            val occurrence = coordinator.isOccurrence(command.attempt.root)
            coordinator.decideLocked { RingEvent.RemoteSnooze(command.attempt, command.until, occurrence, it) }
        }
    }

    /**
     * After the commit (lock held): the ringing decisions carried out, the registrations reconciled
     * when anything received may have changed them or anything is to be sent (so a receipt reports
     * what is really registered), then the messages.
     */
    private suspend fun finish(decided: Decided, reconcile: Boolean) {
        val step = decided.step
        connected = step.state.connected
        for (ring in decided.rings) coordinator.finishLocked(ring)
        val sends = step.effects.filterNot { it.persistent }
        if (decided.rings.isEmpty() && (reconcile || sends.isNotEmpty()) && step.effects.any { it is SyncEffect.PutDefinition || it is SyncEffect.SendReceipt || it is SyncEffect.SendDefinition }) {
            scheduler.reconcile()
        }
        for (a in step.applied) log("Applied $a")
        observer(step)
        _status.value = SyncStatus.overview(step.state)
        val to = step.state.peer?.origin
        for (effect in sends) {
            val record: SyncRecord = when (effect) {
                is SyncEffect.SendDefinition -> {
                    val definition = step.state.definitions[effect.uuid] ?: continue
                    SyncRecord.Definition(definition, schedules.report(definition))
                }
                is SyncEffect.SendAction -> SyncRecord.Action(effect.record)
                is SyncEffect.SendReceipt -> SyncRecord.Ack(
                    when (val r = effect.receipt) {
                        is Receipt.ForDefinition -> r.copy(schedule = step.state.definitions[r.uuid]?.let { schedules.report(it) })
                        is Receipt.ForAction -> r
                    },
                )
                is SyncEffect.SendHello -> SyncRecord.Greeting(effect.hello)
                else -> continue
            }
            // A hello names its own recipient (none yet before a first meeting); everything else goes to the peer.
            val target = (effect as? SyncEffect.SendHello)?.to ?: to ?: continue
            val bytes = try {
                SyncCodec.encode(SyncMessage(self(), target, record))
            } catch (e: IllegalArgumentException) {
                log("Not sent (cannot be encoded): ${e.message?.take(80)}")
                continue
            }
            transport.send(bytes)
        }
    }
}
