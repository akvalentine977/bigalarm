package com.akvalentine.bigalarm.core

import java.time.ZonedDateTime

/**
 * What an import adds: the rule behind `AlarmActions.importAlarms` and the confirmation screen's
 * preview, so both show and do the same thing. Pure Kotlin so it can be unit-tested on the JVM.
 *
 * An import only ever adds. An incoming alarm is skipped when an [equivalent] one is already stored
 * or comes earlier in the same file, or when an alarm with its uuid is already stored; nothing
 * stored is changed or deleted.
 */
object ImportRule {

    /**
     * [toAdd] are the alarms exactly as they will be stored (id 0, so each gets a new row), in file
     * order. [alreadyPresent] counts the incoming alarms skipped: those with an equivalent or the
     * same uuid stored, and repeats of an earlier alarm in the same file. [uuids] gives, for each of
     * [toAdd], the uuid from the file it keeps, or null where it needs a new one.
     */
    data class Plan(val toAdd: List<Alarm>, val alreadyPresent: Int, val uuids: List<String?> = toAdd.map { null })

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
     *
     * [incomingUuids] are the file's uuids for [incoming] (null where it has none), [storedUuids]
     * those of the stored alarms and [deletedUuids] those of alarms deleted here. An incoming alarm
     * whose uuid is stored is the same alarm and is skipped, even if it differs, so a stored alarm
     * is never duplicated or overwritten. An added alarm keeps its uuid, except one deleted here,
     * which is never brought back: that alarm comes back as a new one.
     */
    fun plan(
        stored: List<Alarm>,
        incoming: List<Alarm>,
        now: ZonedDateTime,
        incomingUuids: List<String?> = incoming.map { null },
        storedUuids: Set<String> = emptySet(),
        deletedUuids: Set<String> = emptySet(),
    ): Plan {
        require(incomingUuids.size == incoming.size) { "${incomingUuids.size} uuids for ${incoming.size} alarms" }
        val seen = stored.mapTo(HashSet()) { key(it) }
        val toAdd = mutableListOf<Alarm>()
        val uuids = mutableListOf<String?>()
        val kept = HashSet<String>()
        for ((alarm, uuid) in incoming.zip(incomingUuids)) {
            if (uuid != null && uuid in storedUuids) continue
            if (!seen.add(key(alarm))) continue
            val fresh = alarm.copy(id = 0, snoozedUntil = null)
            toAdd += if (SaveValidation.validateStored(fresh, now) == SaveValidation.Result.Ok) fresh else fresh.copy(enabled = false)
            // A uuid can be kept once; the decoder already refuses a file that repeats one.
            uuids += uuid?.takeUnless { it in deletedUuids || !kept.add(it) }
        }
        return Plan(toAdd, alreadyPresent = incoming.size - toAdd.size, uuids = uuids)
    }
}
