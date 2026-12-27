package com.akvalentine.bigalarm.core

/**
 * Every decision about ringing (plan milestone 3, item 4), as a pure function: the persisted
 * [RingState] and one [RingEvent] in, the new state and the [RingEffect]s to carry out. The ringing
 * service, the receiver and the ringing screen only carry out effects; the coordinator that calls
 * this runs one event at a time and persists the result before the next one is looked at.
 *
 * An attempt is in one of these states, and every event is defined for each of them:
 * - not due yet (no entry in [RingState.attempts]; registered with the system, or a pending snooze),
 * - active (ringing: output on, notification shown, screen opened, timeout running),
 * - queued behind the active one (due, consumed, waiting its turn; no output),
 * - over (removed; its occurrence consumed, or its snooze pending as the next attempt).
 * After a restart of the process the state is what was persisted; [RingEvent.ServiceRestarted]
 * resumes the active attempt or expires it, and nothing else rings again.
 *
 * A due attempt delivered later than the scheduler's late window ([RingPolicy.lateWindowMillis],
 * the same boundary as [RingPlan.next]) never becomes due: it goes straight to over, consumed and
 * reported missed ([RingOutcome.Late]).
 */
object RingReducer {

    /** How early a delivery may come and still count as due (AlarmManager is exact to the second). */
    const val EARLY_TOLERANCE_MILLIS = 60_000L

    fun reduce(state: RingState, event: RingEvent, policy: RingPolicy): RingStep {
        val b = Builder(state, policy, event)
        when (event) {
            is RingEvent.Due -> b.due(event.key)
            is RingEvent.UserDismiss -> b.dismiss(event.key)
            is RingEvent.UserSnooze -> b.snooze(event.key, event.minutes)
            is RingEvent.Timeout -> b.timeout(event.key)
            is RingEvent.Disabled -> b.withdraw(event.uuid) { true }
            is RingEvent.Deleted -> {
                b.withdraw(event.uuid) { true }
                b.definitions.remove(event.uuid)
            }
            is RingEvent.Edited -> b.withdraw(event.uuid) { it.generation < event.newGeneration }
            is RingEvent.ServiceRestarted -> b.restarted()
            is RingEvent.RemoteDismiss -> b.remoteDismiss(event.root, event.occurrence)
            is RingEvent.RemoteSnooze -> b.remoteSnooze(event.key, event.until, event.occurrence)
            // A newer version from the other device: every attempt of the alarm is of the old one,
            // whatever its generation number (a concurrent edit may have given the same number).
            is RingEvent.Replaced -> b.withdraw(event.uuid) { true }
        }
        return b.build()
    }

    private class Builder(state: RingState, val policy: RingPolicy, val event: RingEvent) {
        val now = event.now
        val definitions = state.definitions.toMutableMap()
        val attempts = state.attempts.toMutableList()
        var nextSeq = state.nextSeq
        val effects = mutableListOf<RingEffect>()
        var outcome: RingOutcome = RingOutcome.Ignored
        private val before = state

        fun build(): RingStep {
            val after = RingState(definitions.toMap(), attempts.toList(), nextSeq)
            val changed = after.active != before.active || after.queued.size != before.queued.size
            // After a restart the screen and the list hold nothing, so they are told even if nothing changed.
            if (changed || event is RingEvent.ServiceRestarted) effects += RingEffect.Publish(after.active?.key, after.queued.size)
            // The service was started for this event (a ring, a restart); with nothing due it stops again.
            if (after.attempts.isEmpty() && (changed || event is RingEvent.Due || event is RingEvent.ServiceRestarted)) {
                effects += RingEffect.StopService
            }
            return RingStep(after, effects.toList(), outcome)
        }

        fun due(key: AttemptKey) {
            val def = definitions[key.alarmUuid]
            outcome = when {
                def == null -> RingOutcome.Rejected(RejectReason.DELETED)
                key.generation != def.generation -> RingOutcome.Rejected(RejectReason.SUPERSEDED)
                attempts.any { it.key == key } -> RingOutcome.Rejected(RejectReason.ALREADY_RINGING)
                key.round == 0 && !def.enabled -> RingOutcome.Rejected(RejectReason.DISABLED)
                key.round == 0 && def.finished -> RingOutcome.Rejected(RejectReason.CONSUMED)
                key.round == 0 && def.consumedThrough != null && key.root.nominalAt <= def.consumedThrough ->
                    RingOutcome.Rejected(RejectReason.CONSUMED)
                key.round > 0 && def.snooze?.key != key -> RingOutcome.Rejected(RejectReason.CONSUMED)
                // The system delivers a registration at its time, never minutes early: a key for an
                // occurrence still ahead is not this one's, and must not consume it.
                dueAt(key, def) > now + EARLY_TOLERANCE_MILLIS -> RingOutcome.Rejected(RejectReason.NOT_DUE)
                // Later than the scheduler keeps a due registration (a clock moved forward past it, a
                // device that was off or dozing): it is over, as if it had rung unanswered. Measured
                // from this attempt's own time, so a snooze from its own due time, not the occurrence's.
                !RingPlan.inLateWindow(dueAt(key, def), now, policy.lateWindowMillis) -> RingOutcome.Late
                else -> RingOutcome.Accepted
            }
            if (outcome != RingOutcome.Accepted && outcome != RingOutcome.Late) return
            def!!
            // Consumed as soon as it is due, as markFired did: the schedule moves on at once, and a
            // second delivery of the same attempt is rejected above.
            definitions[key.alarmUuid] = if (key.round == 0) {
                def.copy(consumedThrough = maxOf(def.consumedThrough ?: Long.MIN_VALUE, key.root.nominalAt))
            } else {
                def.copy(snooze = null)
            }
            effects += RingEffect.PersistConsumed(key)
            if (outcome == RingOutcome.Late) {
                // Ends as a ring nobody answered ends, with nothing of it started: no output,
                // notification, screen or timeout, and whatever else rings or waits is left alone.
                effects += RingEffect.PostMissed(key)
                return
            }
            val dueAt = dueAt(key, def)
            if (attempts.none { it.active }) {
                val attempt = Attempt(key, dueAt, active = true, startedAt = now, seq = nextSeq++)
                attempts.add(0, attempt)
                effects += RingEffect.PersistAttempt(attempt)
                start(attempt)
            } else {
                val attempt = Attempt(key, dueAt, active = false, startedAt = null, seq = nextSeq++)
                attempts += attempt
                effects += RingEffect.PersistAttempt(attempt)
            }
        }

        /** When the attempt [key] of [def] was due: its occurrence's instant, or its pending snooze's. */
        private fun dueAt(key: AttemptKey, def: RingDefinition): Long = if (key.round == 0) key.root.nominalAt else def.snooze!!.dueAt

        /** Dismiss ends the whole occurrence [key] belongs to: its ring, wherever it is, and its pending snooze. */
        fun dismiss(key: AttemptKey) {
            var acted = false
            for (k in attempts.filter { it.key.root == key.root }.map { it.key }) {
                close(k, RingOutcome.Dismissed)
                acted = true
            }
            val def = definitions[key.alarmUuid]
            val snooze = def?.snooze
            if (snooze != null && snooze.key.root == key.root) {
                definitions[key.alarmUuid] = def.copy(snooze = null)
                effects += RingEffect.ClearSnooze(key.alarmUuid)
                effects += RingEffect.Cancel(snooze.key)
                acted = true
            }
            outcome = if (acted) RingOutcome.Dismissed else RingOutcome.Ignored
        }

        /** Snooze acts on exactly the attempt [key], active or queued, and gives it one next round. */
        fun snooze(key: AttemptKey, minutes: Int) {
            if (attempts.none { it.key == key }) return
            val def = definitions[key.alarmUuid] ?: return
            close(key, RingOutcome.Snoozed)
            val child = PendingSnooze(AttemptKey(key.root, key.round + 1), now + minutes.coerceAtLeast(1) * 60_000L)
            definitions[key.alarmUuid] = def.copy(snooze = child)
            effects += RingEffect.PersistSnooze(child.key, child.dueAt)
            effects += RingEffect.Register(child.key, child.dueAt)
            outcome = RingOutcome.Snoozed
        }

        /**
         * The other device dismissed the occurrence [root]: as a local Dismiss, its ring wherever it
         * is and its pending snooze end; and if it has not rung here yet it never will, when [root]
         * is an occurrence of this generation's schedule ([occurrence]) and not further ahead than
         * the late window (a clock a little ahead; never a day or more). Another generation, or an
         * occurrence already consumed here (yesterday's, say), is left alone.
         */
        fun remoteDismiss(root: OccurrenceKey, occurrence: Boolean) {
            val def = definitions[root.alarmUuid]
            if (def == null || def.generation != root.generation) {
                outcome = RingOutcome.Ignored
                return
            }
            dismiss(AttemptKey(root, 0))
            if (consumeRemote(root, occurrence)) outcome = RingOutcome.Dismissed
        }

        /**
         * The other device snoozed the attempt [key] until [until], and that snooze won: every
         * attempt of the occurrence up to it ends here (output stopped as by a local Snooze), the
         * occurrence is consumed if it has not rung here, and the next round is the pending snooze
         * at exactly [until], unless [until] has already passed: a snooze due in the past starts no
         * ring. Nothing happens when this device is already further along the same occurrence
         * (a later round ringing or pending) or the generation is another.
         */
        fun remoteSnooze(key: AttemptKey, until: Long, occurrence: Boolean) {
            val def = definitions[key.alarmUuid]
            val root = key.root
            if (def == null || def.generation != key.generation ||
                attempts.any { it.key.root == root && it.key.round > key.round } ||
                def.snooze?.let { it.key.root == root && it.key.round > key.round + 1 } == true
            ) {
                outcome = RingOutcome.Ignored
                return
            }
            for (k in attempts.filter { it.key.root == root && it.key.round <= key.round }.map { it.key }) close(k, RingOutcome.Snoozed)
            consumeRemote(root, occurrence)
            val current = definitions.getValue(key.alarmUuid)
            val pending = current.snooze
            val child = AttemptKey(root, key.round + 1)
            if (until > now) {
                definitions[key.alarmUuid] = current.copy(snooze = PendingSnooze(child, until))
                effects += RingEffect.PersistSnooze(child, until)
                effects += RingEffect.Register(child, until)
            } else if (pending != null && pending.key.root == root) {
                definitions[key.alarmUuid] = current.copy(snooze = null)
                effects += RingEffect.ClearSnooze(key.alarmUuid)
                effects += RingEffect.Cancel(pending.key)
            }
            outcome = RingOutcome.Snoozed
        }

        /** Consumes the occurrence [root] on the other device's word, within the limits [remoteDismiss] names. */
        private fun consumeRemote(root: OccurrenceKey, occurrence: Boolean): Boolean {
            val def = definitions.getValue(root.alarmUuid)
            if (!occurrence || root.nominalAt > now + policy.lateWindowMillis) return false
            if (def.consumedThrough != null && root.nominalAt <= def.consumedThrough) return false
            definitions[root.alarmUuid] = def.copy(consumedThrough = root.nominalAt)
            effects += RingEffect.PersistConsumed(AttemptKey(root, 0))
            return true
        }

        /** The active attempt [key] has rung its time: it stops and is reported missed. Never a dismiss. */
        fun timeout(key: AttemptKey) {
            if (attempts.none { it.key == key && it.active }) return
            if (definitions[key.alarmUuid]?.ringUntilDismissed == true) return
            close(key, RingOutcome.Expired)
            outcome = RingOutcome.Expired
        }

        /**
         * The user switched the definition [uuid] off, deleted it or changed it: every attempt of it
         * that [matches] stops (active or queued), and its pending snooze is cancelled.
         */
        fun withdraw(uuid: String, matches: (AttemptKey) -> Boolean) {
            // By key: closing the active one promotes the next, which may be another of these.
            for (k in attempts.filter { it.key.alarmUuid == uuid && matches(it.key) }.map { it.key }) close(k, RingOutcome.Withdrawn)
            val def = definitions[uuid]
            val snooze = def?.snooze
            if (snooze != null && matches(snooze.key)) {
                definitions[uuid] = def.copy(snooze = null)
                effects += RingEffect.ClearSnooze(uuid)
                effects += RingEffect.Cancel(snooze.key)
            }
            outcome = RingOutcome.Withdrawn
        }

        /**
         * The process (or the service) was started again with attempts persisted from before: no
         * output, notification, timeout or screen survived. Queued attempts that would have run out
         * by now and an active one past its timeout are reported missed; the active one otherwise
         * rings again for the rest of its time. Nothing that was over rings again.
         */
        fun restarted() {
            // Nothing of the old process is running, so what is over is only removed (and reported
            // missed if it ran out), never stopped. Changed or deleted while no process was there to
            // stop it: dropped. Queued past the time they would have rung, or active past its timeout:
            // missed. What is left resumes: the active attempt for the rest of its time.
            for (attempt in attempts.toList()) {
                val superseded = definitions[attempt.key.alarmUuid]?.generation != attempt.key.generation
                val expired = if (attempt.active) now >= attempt.expiresAt() else now >= attempt.dueAt + policy.timeoutMillis
                if (superseded || expired) {
                    attempts.remove(attempt)
                    effects += RingEffect.RemoveAttempt(attempt.key)
                    if (!superseded) effects += RingEffect.PostMissed(attempt.key)
                }
            }
            val active = attempts.firstOrNull { it.active }
            if (active != null) start(active) else promote()
            outcome = RingOutcome.Restarted
        }

        private fun Attempt.expiresAt(): Long {
            val started = startedAt ?: now
            val life = if (definitions[key.alarmUuid]?.ringUntilDismissed == true) policy.untilDismissedCapMillis else policy.timeoutMillis
            return started + life
        }

        private fun start(attempt: Attempt) {
            effects += RingEffect.StartOutput(attempt.key)
            effects += RingEffect.ShowNotification(attempt.key)
            effects += RingEffect.OpenScreen(attempt.key)
            if (definitions[attempt.key.alarmUuid]?.ringUntilDismissed != true) {
                effects += RingEffect.ScheduleTimeout(attempt.key, attempt.expiresAt())
            }
        }

        /** Ends the attempt [key] as it is now (active or queued), if it is still due. */
        private fun close(key: AttemptKey, how: RingOutcome) {
            val attempt = attempts.firstOrNull { it.key == key } ?: return
            attempts.remove(attempt)
            effects += RingEffect.RemoveAttempt(attempt.key)
            if (attempt.active) {
                effects += RingEffect.StopOutput(attempt.key)
                effects += RingEffect.CancelTimeout(attempt.key)
                effects += RingEffect.CancelNotification(attempt.key)
                effects += RingEffect.CloseScreen(attempt.key)
            }
            if (how == RingOutcome.Expired) effects += RingEffect.PostMissed(attempt.key)
            if (attempt.active) promote()
        }

        /** The next queued attempt, if any, becomes the active one. */
        private fun promote() {
            if (attempts.any { it.active }) return
            val next = attempts.firstOrNull() ?: return
            val promoted = next.copy(active = true, startedAt = now)
            attempts[0] = promoted
            effects += RingEffect.PersistAttempt(promoted)
            start(promoted)
        }
    }
}

/** Timeouts of a ring. [timeoutMillis] is the auto-silence setting; ring-until-dismissed has no timeout. */
data class RingPolicy(
    val timeoutMillis: Long,
    /**
     * How long a ring-until-dismissed alarm may have been ringing for it still to be resumed after
     * the process was restarted; longer ago and it is reported missed instead. While the process
     * lives it rings until dismissed.
     */
    val untilDismissedCapMillis: Long = 12 * 60 * 60_000L,
    /**
     * How late a delivery may come and still ring: the scheduler's own late window (see
     * [RingPlan.inLateWindow]), which [com.akvalentine.bigalarm.alarm.RingCoordinator] puts here
     * from the [com.akvalentine.bigalarm.alarm.AlarmScheduler] it reconciles with, so the two never
     * use different numbers. Both apps make it the ring length (the auto-silence time).
     */
    val lateWindowMillis: Long = timeoutMillis,
)

/** A ring attempt that is due: [active] (ringing) or queued behind the active one. */
data class Attempt(
    val key: AttemptKey,
    /** When it was due: the occurrence's instant, or the snooze's. */
    val dueAt: Long,
    val active: Boolean,
    /** When it started ringing; null while queued. */
    val startedAt: Long?,
    /** Order of arrival; the queue is in this order. */
    val seq: Long,
)

/** Everything the ringing decisions depend on, as persisted. */
data class RingState(
    val definitions: Map<String, RingDefinition>,
    /** Due attempts, the active one (if any) first, then the queue in order of arrival. */
    val attempts: List<Attempt>,
    val nextSeq: Long = (attempts.maxOfOrNull { it.seq } ?: 0L) + 1,
) {
    val active: Attempt? get() = attempts.firstOrNull { it.active }
    val queued: List<Attempt> get() = attempts.filter { !it.active }
}

sealed interface RingEvent {
    /** When the event happens (epoch millis), from the injected clock; never part of a key. */
    val now: Long

    /** The system delivered the registration of [key]. */
    data class Due(val key: AttemptKey, override val now: Long) : RingEvent

    /** Dismiss, from the ringing screen, the notification or voice, addressed to [key]. */
    data class UserDismiss(val key: AttemptKey, override val now: Long) : RingEvent

    /** Snooze for [minutes], from the screen, the notification, a physical button or voice, addressed to [key]. */
    data class UserSnooze(val key: AttemptKey, val minutes: Int, override val now: Long) : RingEvent

    /** The auto-silence time of the active attempt [key] has passed. */
    data class Timeout(val key: AttemptKey, override val now: Long) : RingEvent

    data class Disabled(val uuid: String, override val now: Long) : RingEvent

    data class Deleted(val uuid: String, override val now: Long) : RingEvent

    /** A user change gave [uuid] the generation [newGeneration]; attempts of older ones are superseded. */
    data class Edited(val uuid: String, val newGeneration: Long, override val now: Long) : RingEvent

    /** The ringing service started in a process that holds no output: resume or expire what was persisted. */
    data class ServiceRestarted(override val now: Long) : RingEvent

    /**
     * The other device dismissed the occurrence [root] (plan milestone 5, "Action merge").
     * [occurrence] is true when [root]'s instant is an occurrence of the alarm's schedule here
     * (worked out by the coordinator, which knows the zone); only then may it be consumed.
     */
    data class RemoteDismiss(val root: OccurrenceKey, val occurrence: Boolean, override val now: Long) : RingEvent

    /** The other device snoozed the attempt [key] until the absolute instant [until]; this snooze won. */
    data class RemoteSnooze(val key: AttemptKey, val until: Long, val occurrence: Boolean, override val now: Long) : RingEvent

    /** The other device's newer version of the definition [uuid] replaced this one's: every attempt of it is superseded. */
    data class Replaced(val uuid: String, override val now: Long) : RingEvent
}

sealed interface RingEffect {
    // Output, carried out by the ringing service. Each Start is followed by exactly one Stop.
    data class StartOutput(val key: AttemptKey) : RingEffect
    data class StopOutput(val key: AttemptKey) : RingEffect
    data class ShowNotification(val key: AttemptKey) : RingEffect
    data class CancelNotification(val key: AttemptKey) : RingEffect
    data class OpenScreen(val key: AttemptKey) : RingEffect
    data class CloseScreen(val key: AttemptKey) : RingEffect
    data class ScheduleTimeout(val key: AttemptKey, val at: Long) : RingEffect
    data class CancelTimeout(val key: AttemptKey) : RingEffect
    data class PostMissed(val key: AttemptKey) : RingEffect

    /** What is ringing now and how many wait behind it, for the ringing screen and the list. */
    data class Publish(val active: AttemptKey?, val queued: Int) : RingEffect

    /** Nothing is due any more: release everything and stop the service. */
    data object StopService : RingEffect

    // Persistence, carried out by the coordinator in one transaction before any output.
    data class PersistConsumed(val key: AttemptKey) : RingEffect
    data class PersistAttempt(val attempt: Attempt) : RingEffect
    data class RemoveAttempt(val key: AttemptKey) : RingEffect
    data class PersistSnooze(val key: AttemptKey, val dueAt: Long) : RingEffect
    data class ClearSnooze(val uuid: String) : RingEffect

    // Registrations with the system, carried out by the scheduler from the persisted state.
    data class Register(val key: AttemptKey, val at: Long) : RingEffect
    data class Cancel(val key: AttemptKey) : RingEffect

    val persistent: Boolean get() = this is PersistConsumed || this is PersistAttempt || this is RemoveAttempt ||
        this is PersistSnooze || this is ClearSnooze || this is Register || this is Cancel
}

/** What an event did, for logs and tests. */
sealed interface RingOutcome {
    data object Accepted : RingOutcome
    data class Rejected(val reason: RejectReason) : RingOutcome
    data object Dismissed : RingOutcome
    data object Snoozed : RingOutcome
    data object Expired : RingOutcome

    /**
     * A [RingEvent.Due] delivered later than the late window ([RingPolicy.lateWindowMillis]): it
     * ends as a ring nobody answered ends (consumed, reported missed, the schedule moves on) but
     * nothing of it is started. Not a timeout ([Expired]): it never rang.
     */
    data object Late : RingOutcome

    data object Withdrawn : RingOutcome
    data object Restarted : RingOutcome
    data object Ignored : RingOutcome
}

/** Why a [RingEvent.Due] was not rung. */
enum class RejectReason { DELETED, SUPERSEDED, DISABLED, CONSUMED, ALREADY_RINGING, NOT_DUE }

data class RingStep(val state: RingState, val effects: List<RingEffect>, val outcome: RingOutcome)
