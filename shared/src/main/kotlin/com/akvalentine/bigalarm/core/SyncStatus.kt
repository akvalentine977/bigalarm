package com.akvalentine.bigalarm.core

/**
 * Whether an alarm is on both devices, worked out only from what the other device has said
 * (plan milestone 4, item 3, and the product contract: "Expose this limit, not a false synced
 * indicator"). A record being sent proves nothing: an alarm counts as on both devices only when
 * the peer's own receipt or record says it holds exactly this revision AND reports how it
 * scheduled it. Pure Kotlin; no UI in this part.
 */
sealed interface AlarmSyncStatus {
    /** No other device has ever been met: the alarm is only on this device. */
    data object OnlyHere : AlarmSyncStatus

    /** The other device has not confirmed this version yet (or holds a different one). */
    data object Waiting : AlarmSyncStatus

    /**
     * The other device holds this exact version and, as of [asOf] (the last contact), reported
     * its next ring at [peerNextAt], or [off] (nothing registered, as it should be), or neither
     * (on, nothing left to ring).
     */
    data class OnBoth(val peerNextAt: Long?, val off: Boolean, val asOf: Long) : AlarmSyncStatus

    /** The other device holds this version but could not schedule it: [reason], as of [asOf]. */
    data class PeerCannotSchedule(val reason: String, val asOf: Long) : AlarmSyncStatus

    /** A different device answered in the peer's place: sync is stopped until that is confirmed. */
    data object Stopped : AlarmSyncStatus
}

/** The whole picture, for a status line. */
data class SyncOverview(
    val peer: PeerPhase,
    val connected: Boolean,
    val onBoth: Int,
    val waiting: Int,
    val problems: Int,
    val onlyHere: Int,
)

enum class PeerPhase { NONE, BOOTSTRAPPING, PAIRED, STOPPED }

object SyncStatus {
    /** The status of the definition [uuid] here, from what the peer has said and nothing else. */
    fun of(state: SyncState, uuid: String): AlarmSyncStatus {
        val peer = state.peer ?: return AlarmSyncStatus.OnlyHere
        if (peer.candidate != null) return AlarmSyncStatus.Stopped
        val local = state.definitions[uuid] ?: return AlarmSyncStatus.OnlyHere
        if (state.outbox.containsKey(OutboxEntry.definitionKey(uuid)) || !peer.bootstrapped) return AlarmSyncStatus.Waiting
        val view = state.peerViews[uuid] ?: return AlarmSyncStatus.Waiting
        // Exactly this version, and a report of how the peer scheduled it; anything less is waiting.
        if (view.rank != local.rank) return AlarmSyncStatus.Waiting
        val schedule = view.schedule ?: return AlarmSyncStatus.Waiting
        return when (schedule.state) {
            ScheduleReport.State.SCHEDULED -> AlarmSyncStatus.OnBoth(schedule.nextAt, off = false, asOf = view.asOf)
            ScheduleReport.State.OFF -> AlarmSyncStatus.OnBoth(null, off = true, asOf = view.asOf)
            ScheduleReport.State.NONE -> AlarmSyncStatus.OnBoth(null, off = false, asOf = view.asOf)
            ScheduleReport.State.DENIED -> AlarmSyncStatus.PeerCannotSchedule(schedule.reason.orEmpty(), view.asOf)
        }
    }

    /** Counts over the alarms (not the deleted ones) and the phase of the pairing. */
    fun overview(state: SyncState): SyncOverview {
        val peer = state.peer
        val phase = when {
            peer == null -> PeerPhase.NONE
            peer.candidate != null -> PeerPhase.STOPPED
            !peer.bootstrapped -> PeerPhase.BOOTSTRAPPING
            else -> PeerPhase.PAIRED
        }
        val statuses = state.definitions.values.filter { !it.gone }.map { of(state, it.uuid) }
        return SyncOverview(
            peer = phase,
            connected = state.connected,
            onBoth = statuses.count { it is AlarmSyncStatus.OnBoth },
            waiting = statuses.count { it is AlarmSyncStatus.Waiting || it is AlarmSyncStatus.Stopped },
            problems = statuses.count { it is AlarmSyncStatus.PeerCannotSchedule },
            onlyHere = statuses.count { it is AlarmSyncStatus.OnlyHere },
        )
    }
}
