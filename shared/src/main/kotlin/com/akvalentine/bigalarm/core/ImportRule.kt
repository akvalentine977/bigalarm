package com.akvalentine.bigalarm.core

import java.time.ZonedDateTime

/**
 * What an import adds: the rule behind `AlarmActions.importAlarms` and the confirmation screen's
 * preview, so both show and do the same thing. Pure Kotlin so it can be unit-tested on the JVM.
 *
 * An import only ever adds. An incoming alarm is skipped when an [equivalent] one is already stored
 * or comes earlier in the same file; nothing stored is changed or deleted.
 */
object ImportRule {

    /**
     * [toAdd] are the alarms exactly as they will be stored (id 0, so each gets a new row), in file
     * order. [alreadyPresent] counts the incoming alarms skipped: those with an equivalent stored,
     * and repeats of an earlier alarm in the same file.
     */
    data class Plan(val toAdd: List<Alarm>, val alreadyPresent: Int)

    /**
     * True when [a] and [b] are the same alarm for an import: equal in everything except the row
     * id, [Alarm.createdAt], a pending snooze and the on/off switch. So a stored copy that was
     * switched off still counts as present and is not added a second time. A field added to
     * [Alarm] later counts automatically, which errs towards adding rather than skipping.
     */
    fun equivalent(a: Alarm, b: Alarm): Boolean = key(a) == key(b)

    private fun key(alarm: Alarm): Alarm = alarm.copy(id = 0, createdAt = 0, snoozedUntil = null, enabled = true)

    /**
     * Decides what importing [incoming] adds to [stored] at [now]. An added alarm keeps its
     * `createdAt` and its switch, loses any snooze, and gets a new id; except that an enabled
     * one-off whose date and time are not after [now] ([SaveValidation.validateStored]) is stored
     * switched off, so one stale alarm never refuses the whole import.
     */
    fun plan(stored: List<Alarm>, incoming: List<Alarm>, now: ZonedDateTime): Plan {
        val seen = stored.mapTo(HashSet()) { key(it) }
        val toAdd = mutableListOf<Alarm>()
        for (alarm in incoming) {
            if (!seen.add(key(alarm))) continue
            val fresh = alarm.copy(id = 0, snoozedUntil = null)
            toAdd += if (SaveValidation.validateStored(fresh, now) == SaveValidation.Result.Ok) fresh else fresh.copy(enabled = false)
        }
        return Plan(toAdd, alreadyPresent = incoming.size - toAdd.size)
    }
}
