package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.AttemptKey
import java.time.ZonedDateTime

/**
 * The system's exact-alarm registry as [AlarmScheduler] sees it. A registration's identity is its
 * [AttemptKey]: two keys are two registrations, and [set] for a key replaces only that key's
 * registration. [AlarmManagerExactAlarms] is the real one; the interface exists so the scheduling
 * rule can be tested without AlarmManager.
 */
interface ExactAlarms {
    /** Registers [key], an attempt of alarm row [alarmId], to fire at [at], replacing an earlier registration of [key]. */
    fun set(alarmId: Long, key: AttemptKey, at: ZonedDateTime)

    /** Removes the registration of [key], if any, so that it can neither fire nor be found again. */
    fun cancel(key: AttemptKey)

    /**
     * Removes the registrations the releases before schema version 3 made, which carry no key
     * (one per alarm row id), for each of [alarmIds]; returns how many there were.
     */
    fun retireLegacy(alarmIds: Collection<Long>): Int
}
