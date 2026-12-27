package com.akvalentine.bigalarm.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.akvalentine.bigalarm.core.ActionKind
import com.akvalentine.bigalarm.core.ActionRecord
import com.akvalentine.bigalarm.core.ActionState
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.LoggedAction
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.OutboxEntry
import com.akvalentine.bigalarm.core.PeerState
import com.akvalentine.bigalarm.core.PeerView
import com.akvalentine.bigalarm.core.Rank
import com.akvalentine.bigalarm.core.Revision
import com.akvalentine.bigalarm.core.ScheduleReport

/*
 * The tables of the watch-phone sync (schema version 4, plan milestone 5). What the conflict
 * policy needs that version 3 did not store. Reused, not duplicated: every definition's revision
 * is the `revision` and `origin` columns version 3 gave each alarm and each tombstone (since
 * version 4 the revision is the logical counter's value, not a count of changes; it still only
 * grows), its generation and pinned day are version 3's, and the deleted definitions are
 * version 3's `deleted_alarms`. The terminal roots are the Dismiss rows of `sync_actions`.
 */

/**
 * The one row (id 0) of this device's sync state: the logical [counter] (the highest made or
 * seen here; the migration starts it at the highest revision stored), and the peer: its origin
 * ([peerOrigin], null until one is met), whether the first exchange with it is done
 * ([peerBootstrapped]), a different origin that said hello in its place ([peerCandidate]: sync
 * is stopped until it is confirmed), and the peer inventory being received ([inventoryId], its
 * number of parts and a bit per part arrived).
 */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val id: Int = 0,
    val counter: Long,
    val peerOrigin: String? = null,
    val peerBootstrapped: Boolean = false,
    val peerCandidate: String? = null,
    val inventoryId: String? = null,
    val inventoryParts: Int = 0,
    val inventorySeen: Long = 0,
) {
    fun peer(): PeerState? = peerOrigin?.let { PeerState(it, peerBootstrapped, peerCandidate, inventoryId, inventoryParts, inventorySeen) }

    companion object {
        fun of(counter: Long, peer: PeerState?) = SyncStateEntity(
            counter = counter,
            peerOrigin = peer?.origin,
            peerBootstrapped = peer?.bootstrapped ?: false,
            peerCandidate = peer?.candidate,
            inventoryId = peer?.inventoryId,
            inventoryParts = peer?.inventoryParts ?: 0,
            inventorySeen = peer?.inventorySeen ?: 0,
        )
    }
}

/**
 * A record waiting for the peer's receipt: `d:<uuid>` (a definition; the current one is sent, and
 * [counter], [origin] and [gone] are what was queued) or `a:<eventId>` (an action).
 */
@Entity(tableName = "sync_outbox")
data class SyncOutboxEntity(
    @PrimaryKey val entryKey: String,
    val alarmUuid: String?,
    val eventId: String?,
    val counter: Long?,
    val origin: String?,
    val gone: Boolean,
) {
    fun toEntry(): OutboxEntry = OutboxEntry(entryKey, alarmUuid, eventId, counter?.let { Rank(gone, Revision(it, origin ?: "")) })

    companion object {
        fun from(entry: OutboxEntry) = SyncOutboxEntity(
            entryKey = entry.key,
            alarmUuid = entry.uuid,
            eventId = entry.eventId,
            counter = entry.rank?.revision?.counter,
            origin = entry.rank?.revision?.origin,
            gone = entry.rank?.gone ?: false,
        )
    }
}

/**
 * Every Dismiss and Snooze known here, taken here or received: the immutable event (id, stamp,
 * kind, the attempt and the definition revision it was taken under, a snooze's end) and its
 * [state] here (applied, pending: the inbox of actions that came before their definition, or
 * obsolete). Kept until it can no longer matter (two days after its root or its snooze), so a
 * repeat is recognised and never applied twice. Its Dismiss rows are the terminal roots.
 */
@Entity(tableName = "sync_actions", indices = [Index(value = ["alarmUuid"])])
data class SyncActionEntity(
    @PrimaryKey val eventId: String,
    val stampCounter: Long,
    val stampOrigin: String,
    val kind: Int,
    val alarmUuid: String,
    val generation: Long,
    val nominalAt: Long,
    val round: Int,
    val definitionCounter: Long,
    val definitionOrigin: String,
    val snoozeUntil: Long?,
    val state: Int,
    val loggedAt: Long,
) {
    fun toLogged(): LoggedAction = LoggedAction(
        ActionRecord(
            eventId = eventId,
            stamp = Revision(stampCounter, stampOrigin),
            kind = ActionKind.entries[kind],
            attempt = AttemptKey(OccurrenceKey(alarmUuid, generation, nominalAt), round),
            definition = Revision(definitionCounter, definitionOrigin),
            snoozeUntil = snoozeUntil,
        ),
        ActionState.entries[state],
        loggedAt,
    )

    companion object {
        fun from(action: LoggedAction): SyncActionEntity {
            val r = action.record
            return SyncActionEntity(
                eventId = r.eventId,
                stampCounter = r.stamp.counter,
                stampOrigin = r.stamp.origin,
                kind = r.kind.ordinal,
                alarmUuid = r.attempt.alarmUuid,
                generation = r.attempt.generation,
                nominalAt = r.attempt.root.nominalAt,
                round = r.attempt.round,
                definitionCounter = r.definition.counter,
                definitionOrigin = r.definition.origin,
                snoozeUntil = r.snoozeUntil,
                state = action.state.ordinal,
                loggedAt = action.loggedAt,
            )
        }
    }
}

/**
 * What the peer last said it holds of one definition (its rank: deleted or not, revision) and how
 * it scheduled it (state, next ring, or the reason it could not), as of [asOf]. The only source
 * of "on both devices": nothing here is written when a record is sent.
 */
@Entity(tableName = "sync_peer_views")
data class SyncPeerViewEntity(
    @PrimaryKey val alarmUuid: String,
    val counter: Long,
    val origin: String,
    val gone: Boolean,
    val scheduleState: Int?,
    val nextAt: Long?,
    val reason: String?,
    val asOf: Long,
    val inventoryId: String?,
) {
    fun toView(): PeerView = PeerView(
        Rank(gone, Revision(counter, origin)),
        scheduleState?.let { ScheduleReport(ScheduleReport.State.entries[it], nextAt, reason) },
        asOf,
        inventoryId,
    )

    companion object {
        fun from(uuid: String, view: PeerView) = SyncPeerViewEntity(
            alarmUuid = uuid,
            counter = view.rank.revision.counter,
            origin = view.rank.revision.origin,
            gone = view.rank.gone,
            scheduleState = view.schedule?.state?.ordinal,
            nextAt = view.schedule?.nextAt,
            reason = view.schedule?.reason,
            asOf = view.asOf,
            inventoryId = view.inventoryId,
        )
    }
}

/**
 * During the first exchange with a peer: a definition it holds that this device expects
 * ([expected], from its inventory) and what has arrived of it ([record], in the sync wire form of
 * a definition, `core/SyncCodec.kt`). Nothing staged is in the alarm table, so nothing staged is
 * registered with the system, until the exchange completes and all of it is merged at once.
 */
@Entity(tableName = "sync_staged")
data class SyncStagedEntity(
    @PrimaryKey val alarmUuid: String,
    val expectedCounter: Long?,
    val expectedOrigin: String?,
    val expectedGone: Boolean,
    val record: String?,
)
