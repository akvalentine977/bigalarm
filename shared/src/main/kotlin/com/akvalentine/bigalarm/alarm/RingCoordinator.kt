package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.RingEffect
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.RingOutcome
import com.akvalentine.bigalarm.core.RingPlan
import com.akvalentine.bigalarm.core.RingPolicy
import com.akvalentine.bigalarm.core.RingReducer
import com.akvalentine.bigalarm.core.RingStep
import com.akvalentine.bigalarm.core.OccurrenceKey
import com.akvalentine.bigalarm.data.AlarmRepository
import com.akvalentine.bigalarm.data.Transactions
import kotlinx.coroutines.sync.withLock
import java.time.ZonedDateTime

/**
 * Where an app's ringing service carries out the output effects of each decision: in the order
 * they are handed over, one decision after the other. [alarms] holds, by uuid, every alarm the
 * effects name, as the user sees it (name, time, sound and vibration).
 */
fun interface RingOutput {
    fun deliver(step: RingStep, alarms: Map<String, Alarm>)
}

/**
 * The one path through which every ringing decision is made (plan milestone 3, items 4 and 5): a
 * ring that is due, Dismiss and Snooze from the screen, the notification, the buttons and voice, a
 * timeout, a restart of the service, and the user switching off, deleting or changing an alarm.
 *
 * Decisions are serialised by the scheduler's lock, which this holds for the whole of each one:
 * the state is read from the database, [RingReducer] decides, the persistent effects are written
 * in one transaction, the registrations are reconciled ([AlarmScheduler.reconcile]) and the
 * output effects are handed to the attached [RingOutput] (the ringing service), all before the
 * next event is looked at. The service hands them on to its main thread in the same order, so the
 * outputs of two decisions never interleave.
 */
class RingCoordinator(
    private val repository: AlarmRepository,
    private val scheduler: AlarmScheduler,
    private val policy: () -> RingPolicy,
    private val clock: () -> ZonedDateTime = ZonedDateTime::now,
    /** Where each decision is logged (the app's log; ids and times only, never names). */
    private val log: (String) -> Unit = {},
    /**
     * The transaction a decision's writes are made in, with what the sync records of it
     * ([attachActionLog]); Room's in the apps. Without sync, [RingEffect]s are already written in
     * one transaction of their own ([AlarmRepository.applyRing]).
     */
    private val transactions: Transactions = Transactions.None,
) : RingEvents {

    @Volatile
    private var output: RingOutput? = null

    @Volatile
    private var actionLog: RingActionLog = RingActionLog.None

    /** The sync attaches itself here to record each local Dismiss and Snooze in the decision's own transaction. */
    fun attachActionLog(log: RingActionLog) {
        actionLog = log
    }

    /** The ringing service attaches itself while it runs; output effects of decisions made meanwhile go to it. */
    fun attach(sink: RingOutput) {
        output = sink
    }

    fun detach(sink: RingOutput) {
        if (output === sink) output = null
    }

    /** Makes the decision for the event [of] builds from the injected clock's now (epoch millis). */
    suspend fun dispatch(of: (now: Long) -> RingEvent): RingStep = scheduler.lock.withLock {
        val decided = transactions.run { decideLocked(of) }
        decided.afterCommit?.invoke()
        finishLocked(decided)
        decided.step
    }

    /** A decision made and written, not yet reconciled or carried out. */
    class Decided(val event: RingEvent, val step: RingStep, val afterCommit: (suspend () -> Unit)?)

    /**
     * For a caller that holds [AlarmScheduler.lock] and runs a transaction: decides the event and
     * writes its persistent effects, and what the sync records of it, inside that transaction.
     * [finishLocked] carries it out once the transaction has committed.
     */
    suspend fun decideLocked(of: (now: Long) -> RingEvent): Decided {
        val event = of(clock().toInstant().toEpochMilli())
        // The reducer's late window is the scheduler's own, so a registration the reconcile keeps is
        // one this rings when it is delivered, and one it has moved on from is reported missed.
        val step = RingReducer.reduce(repository.ringState(), event, policy().copy(lateWindowMillis = scheduler.lateWindowMillis()))
        repository.applyRing(step.effects)
        val after = actionLog.recorded(event, step)
        return Decided(event, step, after)
    }

    /**
     * True when [root]'s instant is an occurrence of its alarm's schedule (its current settings,
     * in this device's zone now): only such an instant may be consumed by the other device's
     * Dismiss or Snooze, so a wrong or hostile instant can never swallow a real ring.
     */
    suspend fun isOccurrence(root: OccurrenceKey): Boolean {
        val alarm = repository.ringDefinitions().firstOrNull { it.uuid == root.alarmUuid && it.generation == root.generation }?.alarm ?: return false
        return RingPlan.isOccurrence(alarm, root.nominalAt, clock().zone)
    }

    /** Reconciles the registrations and hands the output effects of [decided] to the ringing service. */
    suspend fun finishLocked(decided: Decided) {
        val event = decided.event
        val step = decided.step
        scheduler.reconcile()
        val outputEffects = step.effects.filterNot { it.persistent }
        log("$event -> ${step.outcome}, ${outputEffects.size} output effects")
        if (outputEffects.isNotEmpty()) {
            val uuids = outputEffects.mapNotNullTo(HashSet()) { keyOf(it)?.alarmUuid }
            val alarms = uuids.mapNotNull { uuid -> repository.byUuid(uuid)?.let { uuid to it } }.toMap()
            val sink = output
            if (sink != null) sink.deliver(step, alarms) else if (step.outcome != RingOutcome.Withdrawn) {
                log("No ringing service attached for $event")
            }
        }
    }

    override suspend fun notify(event: (now: Long) -> RingEvent) {
        dispatch(event)
    }

    /**
     * The attempt a registration of the releases before schema version 3 for alarm row [alarmId]
     * was made for, now; see [RingPlan.legacy]. Null when nothing of that alarm is due.
     */
    suspend fun legacyAttempt(alarmId: Long): AttemptKey? = scheduler.lock.withLock {
        val def = repository.ringDefinitions().firstOrNull { it.id == alarmId } ?: return@withLock null
        RingPlan.legacy(def, clock(), scheduler.lateWindowMillis())
    }

    /** True while an attempt is due (ringing or queued), also one a process that died left behind. */
    suspend fun hasAttempts(): Boolean = scheduler.lock.withLock { repository.hasAttempts() }

    private fun keyOf(effect: RingEffect): AttemptKey? = when (effect) {
        is RingEffect.StartOutput -> effect.key
        is RingEffect.StopOutput -> effect.key
        is RingEffect.ShowNotification -> effect.key
        is RingEffect.CancelNotification -> effect.key
        is RingEffect.OpenScreen -> effect.key
        is RingEffect.CloseScreen -> effect.key
        is RingEffect.ScheduleTimeout -> effect.key
        is RingEffect.CancelTimeout -> effect.key
        is RingEffect.PostMissed -> effect.key
        is RingEffect.Publish -> effect.active
        else -> null
    }
}

/**
 * Where the sync records a ringing decision the user made here (a Dismiss or a Snooze that acted),
 * called inside the decision's own transaction; returns what to do once it has committed (send it
 * to the other device), or null.
 */
fun interface RingActionLog {
    suspend fun recorded(event: RingEvent, step: RingStep): (suspend () -> Unit)?

    companion object {
        val None = RingActionLog { _, _ -> null }
    }
}

/** How [AlarmActions] tells the ringing decisions about a user change it has just written. */
fun interface RingEvents {
    suspend fun notify(event: (now: Long) -> RingEvent)

    companion object {
        /** For callers that have no ringing (tests of the write rules). */
        val None = RingEvents { }
    }
}
