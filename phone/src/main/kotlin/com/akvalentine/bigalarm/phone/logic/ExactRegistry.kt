package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.alarm.ExactAlarms
import com.akvalentine.bigalarm.core.AttemptKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.time.ZonedDateTime

/**
 * The system's alarm clock as the phone's registry sees it: attempt keys and instants, no Android
 * types, so the rules in [ExactRegistry] run on the JVM. The real one is
 * [com.akvalentine.bigalarm.phone.alarm.AndroidAlarmClock] over `AlarmManager`.
 */
interface SystemAlarmClock {
    /** Whether exact alarms may be registered now (`AlarmManager.canScheduleExactAlarms`). */
    fun canScheduleExact(): Boolean

    /**
     * Registers attempt [key] of alarm row [alarmId] as an alarm clock (`setAlarmClock`) at
     * [atMillis], replacing an earlier registration of [key]. May throw [SecurityException].
     */
    fun setAlarmClock(alarmId: Long, key: AttemptKey, atMillis: Long)

    /** Removes the registration of [key], if any, and its PendingIntent. */
    fun cancel(key: AttemptKey)
}

/** What the system answered to the last registration call for an alarm. */
enum class ExactOutcome { SCHEDULED, REFUSED, CANCELLED }

/** The last call for one alarm: its attempt [key], the instant asked for ([atMillis]) and the [outcome]. */
data class ExactRecord(val key: AttemptKey, val atMillis: Long?, val outcome: ExactOutcome)

/**
 * What the system was asked for each alarm (by uuid) and what it answered, in this process: the
 * source of "scheduled on this phone" and "needs permission". It is in memory: every start of the
 * process reconciles every alarm (the app, the receiver and the ringing service all do), which
 * fills it again from the system's own answers. Until then an alarm reads as "checking".
 */
class ExactLedger {
    private val _records = MutableStateFlow<Map<String, ExactRecord>>(emptyMap())
    val records: StateFlow<Map<String, ExactRecord>> = _records

    /** True while the last call for some alarm was refused. */
    val anyRefused: Boolean get() = _records.value.values.any { it.outcome == ExactOutcome.REFUSED }

    fun scheduled(key: AttemptKey, atMillis: Long) = put(ExactRecord(key, atMillis, ExactOutcome.SCHEDULED))

    fun refused(key: AttemptKey, atMillis: Long) = put(ExactRecord(key, atMillis, ExactOutcome.REFUSED))

    /**
     * [key] was cancelled. A cancel of an older attempt does not undo a newer one that is
     * scheduled (the scheduler cancels the old attempt before it registers the next).
     */
    fun cancelled(key: AttemptKey) = _records.update { all ->
        val current = all[key.alarmUuid]
        if (current != null && current.key != key && current.outcome == ExactOutcome.SCHEDULED) {
            all
        } else {
            all + (key.alarmUuid to ExactRecord(key, null, ExactOutcome.CANCELLED))
        }
    }

    private fun put(record: ExactRecord) = _records.update { it + (record.key.alarmUuid to record) }
}

/**
 * The phone's exact-alarm registry, handed to the shared AlarmScheduler (plan milestone 4, item 2).
 * It registers an attempt with `setAlarmClock` only, and only when the system allows exact alarms;
 * when it does not (or answers with a [SecurityException]) nothing at all is registered, never an
 * inexact alarm in its place, and the alarm is recorded as refused, which the app shows as "needs
 * permission". The scheduler calls [set] for every alarm on every reconcile, so once exact alarms
 * are allowed again the next reconcile (opening the app, a reboot, a time change) registers them,
 * with no reinstall.
 *
 * The shared AlarmManagerExactAlarms is not used: it falls back to an inexact alarm when exact
 * alarms are refused, which the phone must not do silently. The phone never had a release that
 * registered alarms by row id, so there is nothing to [retireLegacy].
 */
class ExactRegistry(
    private val system: SystemAlarmClock,
    val ledger: ExactLedger = ExactLedger(),
    private val log: (String) -> Unit = {},
) : ExactAlarms {

    override fun set(alarmId: Long, key: AttemptKey, at: ZonedDateTime) {
        val atMillis = at.toInstant().toEpochMilli()
        val allowed = try {
            system.canScheduleExact()
        } catch (e: RuntimeException) {
            false
        }
        if (!allowed) {
            ledger.refused(key, atMillis)
            log("Exact alarms not allowed: attempt $key NOT scheduled (needs permission)")
            return
        }
        try {
            system.setAlarmClock(alarmId, key, atMillis)
            ledger.scheduled(key, atMillis)
            log("Alarm $alarmId attempt $key scheduled for $at")
        } catch (e: SecurityException) {
            ledger.refused(key, atMillis)
            log("Exact alarm refused by the system: attempt $key NOT scheduled (needs permission)")
        }
    }

    override fun cancel(key: AttemptKey) {
        system.cancel(key)
        ledger.cancelled(key)
        log("Attempt $key cancelled")
    }

    override fun retireLegacy(alarmIds: Collection<Long>): Int = 0
}
