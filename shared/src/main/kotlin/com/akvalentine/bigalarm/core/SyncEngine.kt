package com.akvalentine.bigalarm.core

/**
 * Every decision of the watch-phone sync (plan milestone 5), as a pure function in the style of
 * [RingReducer]: the persisted [SyncState] and one [SyncEvent] in, the new state and the
 * [SyncEffect]s to carry out. No Android, no clock of its own (every event carries its `now`), no
 * I/O: the runner (`alarm/SyncRunner.kt`) loads the state, calls this, writes the persistent
 * effects in one transaction and hands the rest out.
 *
 * The rules (plan lines 96 to 98, with the owner's transport decision: each device's own database
 * is the durable store, records travel only to a directly connected peer):
 *
 * - **Order.** Each change made here gets the next value of the logical counter and this device's
 *   origin; the counter moves past every counter seen in anything received. Two versions of one
 *   definition compare by [Rank]: a tombstone beats any snapshot (delete wins and stays), otherwise
 *   the higher (counter, origin). Never by wall-clock time. A version that loses is rejected
 *   whole, and the winner is sent back if the peer is not known to hold it.
 * - **No echo.** A received version is written as received, with its own revision; it is never
 *   stamped or queued as a change of this device.
 * - **Once.** A repeated definition or action is acknowledged again and never applied again; an
 *   action is known by its immutable event id.
 * - **Actions.** An action applies only to the definition revision it was taken under: before
 *   that revision is here it waits ([ActionState.PENDING]); once a newer revision (or a delete) is
 *   here it is obsolete, so an old Dismiss never touches a re-enabled alarm. A Dismiss closes its
 *   whole root, snoozes included, and beats any snooze of it; competing snoozes of one attempt are
 *   won by the higher stamp, then origin; a snooze of an earlier round than one already applied
 *   changes nothing. Whatever is applied is carried out through the ringing decisions
 *   ([RingCommand]), which never start a ring for an instant already past and never touch another
 *   generation or the next day's occurrence. Actions are forgotten
 *   [ACTION_RETENTION_MILLIS] after they can last matter; one older than that is not taken.
 * - **First meeting.** The first exchange with a peer merges the union of both inventories: the
 *   peer's definitions are held aside ([Staged]) until every one its inventory announced has
 *   arrived, then merged all at once, so nothing imported is registered before the merge. A
 *   device never replaces its alarms with the peer's; each uuid is decided on its own.
 * - **Peer identity.** Only the peer's records are taken. A hello from a different origin stops
 *   sync (nothing sent, nothing taken) until the user confirms the newcomer
 *   ([SyncEvent.ConfirmPeer]), which then starts a first meeting with it.
 * - **Outbox.** With a peer, each change waits in the outbox (one entry per definition, the
 *   latest replacing the earlier) until the peer's receipt names that version or a later one;
 *   every connection sends the inventory and the outbox again. With no peer nothing is queued:
 *   the first meeting's inventory carries everything.
 */
object SyncEngine {

    /** How long an action is remembered after its root (or its snooze) is over. */
    const val ACTION_RETENTION_MILLIS = 2 * 24 * 60 * 60_000L

    fun reduce(state: SyncState, event: SyncEvent): SyncStep = Builder(state, event.now).apply { handle(event) }.build()

    private class Builder(private val start: SyncState, private val now: Long) {
        private val self = start.self
        private var counter = start.counter
        private var connected = start.connected
        private var peer = start.peer
        private val definitions = start.definitions.toMutableMap()
        private val outbox = start.outbox.toMutableMap()
        private val actions = start.actions.toMutableMap()
        private val views = start.peerViews.toMutableMap()
        private val staged = start.staged.toMutableMap()
        private val effects = mutableListOf<SyncEffect>()
        private val sends = mutableListOf<SyncEffect>()
        private val applied = mutableListOf<Applied>()

        fun build(): SyncStep {
            if (counter != start.counter) effects += SyncEffect.SetCounter(counter)
            if (peer != start.peer) effects += SyncEffect.SetPeer(peer)
            val state = SyncState(self, counter, connected, peer, definitions.toMap(), outbox.toMap(), actions.toMap(), views.toMap(), staged.toMap())
            return SyncStep(state, effects + sends, applied.toList())
        }

        fun handle(event: SyncEvent) {
            when (event) {
                is SyncEvent.LocalChange -> localChange(event.uuid, event.alarm, event.deletedAt)
                is SyncEvent.LocalAction -> localAction(event)
                is SyncEvent.Received -> received(event.message, event.inventoryId)
                is SyncEvent.PeerConnected -> connectedNow(event.inventoryId)
                is SyncEvent.PeerDisconnected -> connected = false
                is SyncEvent.ConfirmPeer -> confirm(event.origin, event.inventoryId)
                is SyncEvent.Tick -> Unit
            }
            prune()
        }

        // ---- Helpers ----

        /** A peer is known and not replaced by an unconfirmed newcomer: records go to it. */
        private val paired: Boolean get() = peer != null && peer!!.candidate == null

        private fun see(seen: Long) {
            if (seen > counter) counter = seen
        }

        private fun nextRevision(): Revision {
            counter += 1
            return Revision(counter, self)
        }

        private fun putDefinition(record: DefinitionRecord, local: Boolean) {
            definitions[record.uuid] = record
            effects += SyncEffect.PutDefinition(record, local)
        }

        private fun putAction(action: LoggedAction) {
            actions[action.record.eventId] = action
            effects += SyncEffect.PutAction(action)
        }

        private fun enqueue(entry: OutboxEntry) {
            if (!paired || outbox[entry.key] == entry) return
            outbox[entry.key] = entry
            effects += SyncEffect.Enqueue(entry)
        }

        private fun dequeue(key: String) {
            if (outbox.remove(key) != null) effects += SyncEffect.Dequeue(key)
        }

        /** Queues the definition [uuid] as held here, and sends it now if the peer is connected. */
        private fun offer(uuid: String) {
            val record = definitions[uuid] ?: return
            if (!paired) return
            enqueue(OutboxEntry.definition(uuid, record.rank))
            if (connected) sends += SyncEffect.SendDefinition(uuid)
        }

        private fun putView(uuid: String, view: PeerView) {
            if (views[uuid] == view) return
            views[uuid] = view
            effects += SyncEffect.PutPeerView(uuid, view)
        }

        /** What the peer holds of [uuid] moves only forward. */
        private fun peerHolds(uuid: String, rank: Rank, schedule: ScheduleReport?) {
            val old = views[uuid]
            if (old != null && old.rank > rank) return
            putView(uuid, PeerView(rank, schedule ?: old?.schedule?.takeIf { old.rank == rank }, now, old?.inventoryId))
        }

        private fun putStaged(entry: Staged) {
            if (staged[entry.uuid] == entry) return
            staged[entry.uuid] = entry
            effects += SyncEffect.PutStaged(entry)
        }

        private fun receipt(receipt: Receipt) {
            if (peer != null) sends += SyncEffect.SendReceipt(receipt)
        }

        private fun hello(to: String, inventoryId: String, answer: Boolean) {
            val entries = definitions.values.sortedBy { it.uuid }.map { DigestEntry(it.uuid, it.rank) }
            for (part in SyncCodec.helloParts(inventoryId, counter, entries, answer)) sends += SyncEffect.SendHello(to, part)
        }

        /** Everything queued, sent again (after a hello). */
        private fun resendOutbox() {
            for (entry in outbox.values) {
                if (entry.uuid != null && definitions.containsKey(entry.uuid)) sends += SyncEffect.SendDefinition(entry.uuid)
                if (entry.eventId != null) actions[entry.eventId]?.let { sends += SyncEffect.SendAction(it.record) }
            }
        }

        private fun prune() {
            val cutoff = now - ACTION_RETENTION_MILLIS
            for (action in actions.values.toList()) {
                if (action.record.lastRelevantAt >= cutoff) continue
                actions.remove(action.record.eventId)
                effects += SyncEffect.RemoveAction(action.record.eventId)
                dequeue(OutboxEntry.actionKey(action.record.eventId))
            }
        }

        // ---- Local events ----

        private fun localChange(uuid: String, alarm: SyncedAlarm?, deletedAt: Long?) {
            val current = definitions[uuid]
            // Delete wins for a uuid: a deleted definition is never brought back, not even from here.
            if (current?.gone == true) return
            if (alarm == null && current == null) return
            putDefinition(DefinitionRecord(uuid, nextRevision(), alarm, if (alarm == null) deletedAt ?: now else null), local = true)
            offer(uuid)
        }

        private fun localAction(event: SyncEvent.LocalAction) {
            val definition = definitions[event.attempt.alarmUuid] ?: return
            if (definition.alarm?.generation != event.attempt.generation) return
            val record = ActionRecord(event.eventId, nextRevision(), event.kind, event.attempt, definition.revision, event.snoozeUntil)
            putAction(LoggedAction(record, ActionState.APPLIED, now))
            if (paired) {
                enqueue(OutboxEntry.action(record.eventId))
                if (connected) sends += SyncEffect.SendAction(record)
            }
        }

        // ---- Received ----

        private fun received(message: SyncMessage, inventoryId: String) {
            val known = peer
            when {
                known == null -> {
                    // Only a hello introduces a device.
                    if (message.record !is SyncRecord.Greeting) return
                    peer = PeerState(message.from, bootstrapped = false)
                }
                message.from != known.origin -> {
                    // Another device in the peer's place: stop until the user confirms it.
                    if (message.record is SyncRecord.Greeting && known.candidate != message.from) peer = known.copy(candidate = message.from)
                    return
                }
                known.candidate != null -> return
            }
            when (val r = message.record) {
                is SyncRecord.Definition -> receiveDefinition(r.record, r.schedule)
                is SyncRecord.Action -> receiveAction(r.record)
                is SyncRecord.Ack -> receiveReceipt(r.receipt)
                is SyncRecord.Greeting -> receiveHello(r.hello, inventoryId)
            }
        }

        private fun receiveDefinition(record: DefinitionRecord, schedule: ScheduleReport?) {
            see(record.revision.counter)
            // The peer holds what it sent, and scheduled it as it says.
            peerHolds(record.uuid, record.rank, schedule)
            if (!peer!!.bootstrapped) {
                val old = staged[record.uuid]
                val best = old?.record?.takeIf { it.rank >= record.rank } ?: record
                putStaged(Staged(record.uuid, old?.expected, best))
                completeBootstrap()
                return
            }
            val outcome = merge(record)
            receipt(Receipt.ForDefinition(record.uuid, record.revision, outcome, definitions.getValue(record.uuid).rank, null))
        }

        /** Applies [incoming] if it wins over what is held here; returns what happened. */
        private fun merge(incoming: DefinitionRecord): ReceiptOutcome {
            val local = definitions[incoming.uuid]
            if (local != null && local.rank == incoming.rank) return ReceiptOutcome.DUPLICATE
            if (local == null || incoming.rank > local.rank) {
                putDefinition(incoming, local = false)
                applied += Applied.DefinitionApplied(incoming.uuid, incoming.rank)
                if (local != null && !local.gone) {
                    effects += SyncEffect.Ring(if (incoming.gone) RingCommand.Deleted(incoming.uuid) else RingCommand.Replaced(incoming.uuid))
                }
                // What was queued of this definition here has lost: never sent as if it were news.
                dequeue(OutboxEntry.definitionKey(incoming.uuid))
                reevaluatePending(incoming.uuid)
                return ReceiptOutcome.APPLIED
            }
            // Ours wins. The peer gets it unless it is known to hold it already.
            val view = views[incoming.uuid]
            if (view == null || view.rank < local.rank) offer(incoming.uuid)
            return if (local.gone) ReceiptOutcome.DELETED else ReceiptOutcome.STALE
        }

        private fun receiveAction(record: ActionRecord) {
            see(record.stamp.counter)
            val known = actions[record.eventId]
            if (known != null) {
                receipt(Receipt.ForAction(record.eventId, ReceiptOutcome.DUPLICATE))
                return
            }
            if (record.lastRelevantAt < now - ACTION_RETENTION_MILLIS) {
                receipt(Receipt.ForAction(record.eventId, ReceiptOutcome.OBSOLETE))
                return
            }
            val state = evaluate(record)
            putAction(LoggedAction(record, state, now))
            receipt(Receipt.ForAction(record.eventId, when (state) {
                ActionState.APPLIED -> ReceiptOutcome.APPLIED
                ActionState.PENDING -> ReceiptOutcome.PENDING
                ActionState.OBSOLETE -> ReceiptOutcome.OBSOLETE
            }))
        }

        /** Where an action stands against the definition held here; applies it (once) when it belongs. */
        private fun evaluate(record: ActionRecord): ActionState {
            if (peer?.bootstrapped != true) return ActionState.PENDING
            val definition = definitions[record.attempt.alarmUuid] ?: return ActionState.PENDING
            val state = when {
                definition.gone -> ActionState.OBSOLETE
                definition.revision == record.definition ->
                    if (definition.alarm!!.generation == record.attempt.generation) ActionState.APPLIED else ActionState.OBSOLETE
                definition.revision > record.definition -> ActionState.OBSOLETE
                else -> ActionState.PENDING
            }
            if (state == ActionState.APPLIED) {
                applied += Applied.ActionApplied(record.eventId)
                carryOut(record)
            }
            return state
        }

        private fun reevaluatePending(uuid: String) {
            for (action in actions.values.toList()) {
                if (action.state != ActionState.PENDING || action.record.attempt.alarmUuid != uuid) continue
                val state = evaluate(action.record)
                if (state != ActionState.PENDING) putAction(action.copy(state = state))
            }
        }

        /** The ringing decision an applied action calls for, given every other action applied to its root. */
        private fun carryOut(record: ActionRecord) {
            val others = actions.values
                .filter { it.state == ActionState.APPLIED && it.record.root == record.root && it.record.eventId != record.eventId }
                .map { it.record }
            if (others.any { it.kind == ActionKind.DISMISS }) return
            when (record.kind) {
                ActionKind.DISMISS -> effects += SyncEffect.Ring(RingCommand.Dismiss(record.root))
                ActionKind.SNOOZE -> {
                    val round = record.attempt.round
                    if (others.any { it.attempt.round > round }) return
                    if (others.any { it.kind == ActionKind.SNOOZE && it.attempt.round == round && it.stamp > record.stamp }) return
                    effects += SyncEffect.Ring(RingCommand.Snooze(record.attempt, record.snoozeUntil!!))
                }
            }
        }

        private fun receiveReceipt(receipt: Receipt) {
            when (receipt) {
                is Receipt.ForDefinition -> {
                    see(receipt.holds.revision.counter)
                    peerHolds(receipt.uuid, receipt.holds, receipt.schedule)
                    val key = OutboxEntry.definitionKey(receipt.uuid)
                    val queued = outbox[key]?.rank
                    if (queued != null && queued <= receipt.holds) dequeue(key)
                }
                is Receipt.ForAction -> dequeue(OutboxEntry.actionKey(receipt.eventId))
            }
        }

        private fun receiveHello(hello: Hello, replyInventoryId: String) {
            see(hello.counter)
            var p = peer!!
            val fresh = p.inventoryId != hello.inventoryId
            if (fresh) p = p.copy(inventoryId = hello.inventoryId, inventoryParts = hello.parts, inventorySeen = 0)
            val bit = 1L shl (hello.part - 1)
            val newPart = (p.inventorySeen and bit) == 0L
            if (newPart) {
                for (entry in hello.entries) {
                    see(entry.rank.revision.counter)
                    val old = views[entry.uuid]
                    val same = old != null && old.rank == entry.rank
                    putView(entry.uuid, PeerView(entry.rank, if (same) old!!.schedule else null, if (same) old!!.asOf else now, hello.inventoryId))
                    val local = definitions[entry.uuid]
                    if (local != null && local.rank > entry.rank) offer(entry.uuid)
                    if (!p.bootstrapped && (local == null || entry.rank > local.rank)) {
                        val s = staged[entry.uuid]
                        putStaged(Staged(entry.uuid, entry.rank, s?.record))
                    }
                }
                p = p.copy(inventorySeen = p.inventorySeen or bit)
            }
            peer = p
            if (newPart && p.inventorySeen == fullMask(p.inventoryParts)) inventoryComplete(hello.inventoryId)
            // Answer with this device's own inventory when it has not sent one in this connection, or when asked.
            if (fresh && (!connected || hello.answer)) {
                val firstContact = !connected
                connected = true
                hello(p.origin, replyInventoryId, answer = false)
                if (firstContact) resendOutbox()
            }
        }

        private fun fullMask(parts: Int): Long = if (parts <= 0) -1L else (1L shl parts) - 1

        /** The peer's whole inventory is in: what it lacks is offered, and a first meeting may complete. */
        private fun inventoryComplete(inventoryId: String) {
            for (uuid in definitions.keys.sorted()) {
                val view = views[uuid]
                if (view?.inventoryId == inventoryId) continue
                if (view != null) {
                    views.remove(uuid)
                    effects += SyncEffect.RemovePeerView(uuid)
                }
                offer(uuid)
            }
            completeBootstrap()
        }

        /**
         * Ends a first meeting once the peer's whole inventory is in and every definition it
         * announced as newer than this device's has arrived: all of them are merged in this one
         * step, the actions waiting for them are looked at again, and every action this device
         * still remembers goes to the peer.
         */
        private fun completeBootstrap() {
            val p = peer ?: return
            if (p.bootstrapped || p.inventoryParts == 0 || p.inventorySeen != fullMask(p.inventoryParts)) return
            if (staged.values.any { s -> s.expected != null && (s.record == null || s.record.rank < s.expected) }) return
            peer = p.copy(bootstrapped = true)
            for (s in staged.values.sortedBy { it.uuid }) {
                val record = s.record ?: continue
                val outcome = merge(record)
                receipt(Receipt.ForDefinition(record.uuid, record.revision, outcome, definitions.getValue(record.uuid).rank, null))
            }
            if (staged.isNotEmpty()) {
                staged.clear()
                effects += SyncEffect.ClearStaged
            }
            for (action in actions.values.toList()) {
                if (action.state == ActionState.PENDING) {
                    val state = evaluate(action.record)
                    if (state != ActionState.PENDING) putAction(action.copy(state = state))
                }
            }
            for (action in actions.values.sortedBy { it.record.stamp }) {
                if (action.record.stamp.origin == p.origin || action.record.lastRelevantAt < now - ACTION_RETENTION_MILLIS) continue
                enqueue(OutboxEntry.action(action.record.eventId))
                if (connected) sends += SyncEffect.SendAction(action.record)
            }
        }

        // ---- Connection and peer ----

        private fun connectedNow(inventoryId: String) {
            connected = true
            val p = peer
            if (p?.candidate != null) return
            hello(p?.origin ?: "", inventoryId, answer = false)
            if (p != null) resendOutbox()
        }

        private fun confirm(origin: String, inventoryId: String) {
            val p = peer ?: return
            if (p.candidate != origin) return
            peer = PeerState(origin, bootstrapped = false)
            if (outbox.isNotEmpty()) {
                outbox.clear()
                effects += SyncEffect.ClearOutbox
            }
            if (views.isNotEmpty()) {
                views.clear()
                effects += SyncEffect.ClearPeerViews
            }
            if (staged.isNotEmpty()) {
                staged.clear()
                effects += SyncEffect.ClearStaged
            }
            if (connected) hello(origin, inventoryId, answer = true)
        }
    }
}

/** What the engine knows of the device it is paired with. */
data class PeerState(
    /** The peer's origin id: the only sender whose records are taken. */
    val origin: String,
    /** True once the first exchange with this peer has merged both inventories. */
    val bootstrapped: Boolean,
    /**
     * A different origin that said hello: sync is stopped (nothing sent, nothing taken) until the
     * user confirms it as the new peer ([SyncEvent.ConfirmPeer]).
     */
    val candidate: String? = null,
    /** The peer's inventory being received, how many parts it has and which have arrived (bit n-1 for part n). */
    val inventoryId: String? = null,
    val inventoryParts: Int = 0,
    val inventorySeen: Long = 0,
)

/**
 * What the peer last told this device it holds of one definition ([rank]) and how it scheduled
 * it ([schedule], null when it has not said), as of [asOf]; [inventoryId] is the inventory that
 * last listed it.
 */
data class PeerView(val rank: Rank, val schedule: ScheduleReport?, val asOf: Long, val inventoryId: String? = null)

/**
 * A record waiting for the peer's receipt. [key] is `d:<uuid>` for a definition (the current one
 * is sent; [rank] is what was queued) or `a:<eventId>` for an action.
 */
data class OutboxEntry(val key: String, val uuid: String?, val eventId: String?, val rank: Rank?) {
    companion object {
        fun definition(uuid: String, rank: Rank) = OutboxEntry("d:$uuid", uuid, null, rank)
        fun action(eventId: String) = OutboxEntry("a:$eventId", null, eventId, null)
        fun definitionKey(uuid: String) = "d:$uuid"
        fun actionKey(eventId: String) = "a:$eventId"
    }
}

enum class ActionState {
    /** Applied here (or taken here). */
    APPLIED,

    /** Waiting for the definition revision it belongs to (it arrived first). */
    PENDING,

    /** Its definition has moved on or been deleted: kept only so a repeat is recognised. */
    OBSOLETE,
}

/** An action this device knows, in the state it is in here, logged at [loggedAt]. */
data class LoggedAction(val record: ActionRecord, val state: ActionState, val loggedAt: Long)

/**
 * While the first exchange with a peer runs, its definitions are held here instead of being
 * applied: what its inventory says it holds of [uuid] ([expected]), and the [record] received so
 * far. They are merged all at once when every expected one has arrived.
 */
data class Staged(val uuid: String, val expected: Rank?, val record: DefinitionRecord?)

/** Everything the sync decisions depend on, as persisted (plus whether the peer is connected now). */
data class SyncState(
    /** This device's origin id. */
    val self: String,
    /** The logical counter: the highest counter made or seen here. */
    val counter: Long,
    /** In memory only: whether the transport has the peer now. */
    val connected: Boolean = false,
    val peer: PeerState? = null,
    /** Every definition held here, live or deleted, by uuid. */
    val definitions: Map<String, DefinitionRecord> = emptyMap(),
    val outbox: Map<String, OutboxEntry> = emptyMap(),
    val actions: Map<String, LoggedAction> = emptyMap(),
    val peerViews: Map<String, PeerView> = emptyMap(),
    val staged: Map<String, Staged> = emptyMap(),
)

sealed interface SyncEvent {
    /** When the event happens (epoch millis), from the injected clock. */
    val now: Long

    /**
     * The user saved, switched or deleted the definition [uuid] here: [alarm] is its new snapshot,
     * or null for a delete at [deletedAt]. The engine gives it its revision.
     */
    data class LocalChange(val uuid: String, val alarm: SyncedAlarm?, val deletedAt: Long?, override val now: Long) : SyncEvent

    /** The user dismissed or snoozed [attempt] here (already decided and done locally). */
    data class LocalAction(
        val eventId: String,
        val kind: ActionKind,
        val attempt: AttemptKey,
        val snoozeUntil: Long?,
        override val now: Long,
    ) : SyncEvent

    /**
     * A decoded, envelope-checked message from the transport. [inventoryId] is a fresh random id
     * for the hello this device sends if the message calls for one.
     */
    data class Received(val message: SyncMessage, val inventoryId: String, override val now: Long) : SyncEvent

    /** The transport has the peer (or some device) directly connected; [inventoryId] names the hello sent now. */
    data class PeerConnected(val inventoryId: String, override val now: Long) : SyncEvent

    data class PeerDisconnected(override val now: Long) : SyncEvent

    /** The user confirmed [origin], which said hello in the peer's place, as the new peer. */
    data class ConfirmPeer(val origin: String, val inventoryId: String, override val now: Long) : SyncEvent

    /** Housekeeping only: forget actions that can no longer matter. */
    data class Tick(override val now: Long) : SyncEvent
}

/** What [SyncEngine.reduce] asks the runner to do: persistent effects first, in one transaction. */
sealed interface SyncEffect {
    data class SetCounter(val counter: Long) : SyncEffect
    data class SetPeer(val peer: PeerState?) : SyncEffect

    /** Writes [record] into the alarm table (a snapshot) or as a tombstone; [local] for a change made here. */
    data class PutDefinition(val record: DefinitionRecord, val local: Boolean) : SyncEffect
    data class PutAction(val action: LoggedAction) : SyncEffect
    data class RemoveAction(val eventId: String) : SyncEffect
    data class Enqueue(val entry: OutboxEntry) : SyncEffect
    data class Dequeue(val key: String) : SyncEffect
    data class PutPeerView(val uuid: String, val view: PeerView) : SyncEffect
    data class RemovePeerView(val uuid: String) : SyncEffect
    data object ClearPeerViews : SyncEffect
    data class PutStaged(val staged: Staged) : SyncEffect
    data object ClearStaged : SyncEffect
    data object ClearOutbox : SyncEffect

    /** A ringing decision to make in the same transaction, through the ringing coordinator. */
    data class Ring(val command: RingCommand) : SyncEffect

    // After the transaction: to the transport. Nothing is sent before what it says is stored.
    /** Send the current definition [uuid] (the runner adds this device's schedule of it). */
    data class SendDefinition(val uuid: String) : SyncEffect
    data class SendAction(val record: ActionRecord) : SyncEffect

    /** Send a receipt; for a definition the runner fills in this device's schedule after reconciling. */
    data class SendReceipt(val receipt: Receipt) : SyncEffect
    data class SendHello(val to: String, val hello: Hello) : SyncEffect

    val persistent: Boolean get() = this !is SendDefinition && this !is SendAction && this !is SendReceipt && this !is SendHello
}

/**
 * A ringing decision the sync asks for, carried out by the ringing coordinator as a local one is,
 * so a remote Dismiss stops local output exactly as a local Dismiss does.
 */
sealed interface RingCommand {
    /** The definition [uuid] was replaced by a newer one from the peer: its attempts are superseded. */
    data class Replaced(val uuid: String) : RingCommand

    /** The definition [uuid] was deleted on the peer. */
    data class Deleted(val uuid: String) : RingCommand

    /** The occurrence [root] was dismissed on the peer. */
    data class Dismiss(val root: OccurrenceKey) : RingCommand

    /** The attempt [attempt] was snoozed on the peer until [until]; this snooze is the winner. */
    data class Snooze(val attempt: AttemptKey, val until: Long) : RingCommand
}

/** A record applied by one step, for logs and for the test that nothing is applied twice. */
sealed interface Applied {
    data class DefinitionApplied(val uuid: String, val rank: Rank) : Applied
    data class ActionApplied(val eventId: String) : Applied
}

data class SyncStep(val state: SyncState, val effects: List<SyncEffect>, val applied: List<Applied>)
