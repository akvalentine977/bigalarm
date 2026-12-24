package com.akvalentine.bigalarm.data

import androidx.room.Entity
import com.akvalentine.bigalarm.core.Attempt
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.core.Registration

/**
 * A ring attempt that is due (schema version 3): ringing ([active]) or queued behind the one that
 * is. Written in the same transaction that consumes its occurrence, removed when it is over, so a
 * process that dies mid-ring finds it again (see [com.akvalentine.bigalarm.core.RingReducer]).
 * Keyed by the attempt's key: the definition's uuid, its generation, the occurrence's nominal
 * instant (UTC epoch millis) and the round (0 the ring itself, n its n-th snooze).
 */
@Entity(tableName = "ring_attempts", primaryKeys = ["alarmUuid", "generation", "nominalAt", "round"])
data class RingAttemptEntity(
    val alarmUuid: String,
    val generation: Long,
    val nominalAt: Long,
    val round: Int,
    /** When it was due: the occurrence's instant, or its snooze's. */
    val dueAt: Long,
    val active: Boolean,
    /** When it started ringing; null while queued. */
    val startedAt: Long?,
    /** Order of arrival; the queue is in this order. */
    val seq: Long,
) {
    fun toAttempt(): Attempt =
        Attempt(AttemptKey(OccurrenceKey(alarmUuid, generation, nominalAt), round), dueAt, active, startedAt, seq)

    companion object {
        fun from(attempt: Attempt): RingAttemptEntity = RingAttemptEntity(
            alarmUuid = attempt.key.root.alarmUuid,
            generation = attempt.key.root.generation,
            nominalAt = attempt.key.root.nominalAt,
            round = attempt.key.round,
            dueAt = attempt.dueAt,
            active = attempt.active,
            startedAt = attempt.startedAt,
            seq = attempt.seq,
        )
    }
}

/**
 * The attempt an alarm is registered with the system for (schema version 3), one row per
 * definition: written after the system has accepted it, so that the next reschedule can cancel
 * exactly that registration when the alarm moves on, and know an attempt that is due but not yet
 * delivered (see [com.akvalentine.bigalarm.core.RingPlan]). A row whose definition is gone is
 * cancelled and removed by the next reschedule.
 */
@Entity(tableName = "ring_registrations", primaryKeys = ["alarmUuid"])
data class RingRegistrationEntity(
    val alarmUuid: String,
    val generation: Long,
    val nominalAt: Long,
    val round: Int,
    val dueAt: Long,
) {
    fun toRegistration(): Registration = Registration(AttemptKey(OccurrenceKey(alarmUuid, generation, nominalAt), round), dueAt)

    companion object {
        fun from(registration: Registration): RingRegistrationEntity = RingRegistrationEntity(
            alarmUuid = registration.key.root.alarmUuid,
            generation = registration.key.root.generation,
            nominalAt = registration.key.root.nominalAt,
            round = registration.key.round,
            dueAt = registration.dueAt,
        )
    }
}
