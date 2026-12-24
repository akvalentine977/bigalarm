package com.akvalentine.bigalarm.alarm

import java.time.ZonedDateTime

/**
 * The system's exact-alarm registry as [AlarmScheduler] sees it: one registration per alarm id,
 * replaced by the next [set] for the same id. [AlarmManagerExactAlarms] is the real one; the
 * interface exists so the scheduling rule can be tested without AlarmManager.
 */
interface ExactAlarms {
    /** Registers alarm [alarmId] to fire at [at], replacing any earlier registration for it. */
    fun set(alarmId: Long, at: ZonedDateTime)

    /** Removes the registration for [alarmId], if any. */
    fun cancel(alarmId: Long)
}
