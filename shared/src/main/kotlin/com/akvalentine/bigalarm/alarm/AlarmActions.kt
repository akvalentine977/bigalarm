package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.ImportRule
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.SaveValidation
import com.akvalentine.bigalarm.core.Schedule
import com.akvalentine.bigalarm.data.AlarmRepository
import java.time.ZonedDateTime
import java.util.UUID

/** Outcome of a user-facing store or switch-on through [AlarmActions]. */
sealed interface WriteResult {
    /** Written and system alarms re-registered; [id] is the alarm's row id. */
    data class Saved(val id: Long) : WriteResult

    /**
     * Refused: the alarm is a one-off on a date and time that is not in the future. Nothing was
     * written, cancelled or rescheduled; the caller keeps the user's work and asks for a new date.
     */
    data object PastDate : WriteResult
}

/**
 * Outcome of [AlarmActions.importAlarms]: how many alarms were added, and how many were skipped
 * because an equivalent was already stored or came earlier in the same file.
 */
data class ImportResult(val added: Int, val alreadyPresent: Int)

/**
 * Every write to the alarm table goes through here so the system alarms always match the database.
 *
 * The user-facing writes that store or switch on an alarm ([save], [duplicate], [setEnabled] with
 * true) are checked by [SaveValidation] against [clock] sampled at the moment of the write, and a
 * refused one touches nothing. Bookkeeping after an alarm fires or is snoozed is not checked.
 * An import ([importAlarms]) only adds, and stores a past one-off switched off rather than refusing.
 *
 * This is also where an alarm's identity ([AlarmIdentity]) is kept up to date. A new alarm, a
 * Duplicate and an imported alarm without a usable uuid get a new one from [newUuid]. Every user
 * change ([save] that changes something, [setEnabled]) raises the revision, starts a new generation,
 * records [origin] (this install) and pins an undated one-off that is on to its day; a [save] that
 * changes nothing writes nothing. A [delete] leaves a tombstone. [snooze] and the bookkeeping writes
 * elsewhere (the scheduler, the ringing service) leave the identity as it is.
 *
 * After each user change is written, the ringing decisions are told ([rings]): a change or a
 * switch-on supersedes every attempt of the alarm's older generations, a switch-off or a delete
 * ends every attempt of it and cancels its pending snooze, so nothing obsolete keeps ringing.
 */
class AlarmActions(
    private val repository: AlarmRepository,
    private val scheduler: SystemAlarms,
    private val origin: () -> String,
    private val newUuid: () -> String = { UUID.randomUUID().toString() },
    private val rings: RingEvents = RingEvents.None,
    /**
     * Where the user's definition writes go: straight to [repository] as before, or, in the apps
     * since schema version 4, through the sync runner, which gives each its revision and records
     * it for the other device in the same transaction.
     */
    private val writes: DefinitionWrites = DefinitionWrites.direct(repository),
    private val clock: () -> ZonedDateTime = ZonedDateTime::now,
) {

    /**
     * Saves [edited], the editor's draft of [original] (null for a new alarm). The stored alarm is
     * [SaveValidation.asStored]: a pending snooze is cleared (the new settings win) and a changed
     * switched-off alarm turns on. A past dated one-off is refused with [WriteResult.PastDate].
     * When that is exactly the alarm as it is stored now, nothing is written or rescheduled.
     */
    suspend fun save(original: Alarm?, edited: Alarm): WriteResult =
        store(SaveValidation.asStored(original, edited))

    /** Stores a switched-on copy of [source] as a new alarm, with a new uuid, under the same rule as [save]. */
    suspend fun duplicate(source: Alarm): WriteResult =
        store(source.copy(id = 0, createdAt = 0, enabled = true, snoozedUntil = null))

    private suspend fun store(alarm: Alarm): WriteResult {
        val now = clock()
        if (SaveValidation.validateStored(alarm, now) != SaveValidation.Result.Ok) {
            return WriteResult.PastDate
        }
        val current = if (alarm.id != 0L) repository.getStored(alarm.id) else null
        // Plan milestone 3, item 2: unchanged saves are no-ops.
        if (current != null && current.alarm == alarm) return WriteResult.Saved(alarm.id)
        val pin = Schedule.pinnedDay(alarm, now)
        val identity = current?.identity?.takeIf { it.uuid.isNotEmpty() }?.changed(origin(), pin)
            ?: AlarmIdentity.first(newUuid(), origin(), pin)
        val id = writes.store(alarm, identity)
        scheduler.rescheduleAll()
        if (current != null) rings.notify { RingEvent.Edited(identity.uuid, identity.generation, it) }
        return WriteResult.Saved(id)
    }

    /**
     * Deletes alarm [id] and, in the same transaction, records its uuid as deleted. Its
     * registration is cancelled first, and any ring of it stops.
     */
    suspend fun delete(id: Long) {
        val uuid = repository.getStored(id)?.identity?.uuid
        scheduler.cancel(id)
        writes.delete(id, deletedAt = clock().toInstant().toEpochMilli(), origin = origin())
        if (!uuid.isNullOrEmpty()) rings.notify { RingEvent.Deleted(uuid, it) }
        scheduler.rescheduleAll()
    }

    /**
     * Switches alarm [id] on or off (clearing any snooze). Switching off always succeeds. Switching
     * on a one-off whose date and time have passed is refused with [WriteResult.PastDate]: the user
     * has to choose a new date in the editor first. Either way it is a user change to the identity.
     */
    suspend fun setEnabled(id: Long, enabled: Boolean): WriteResult {
        val stored = repository.get(id)
        // As the row will read after the switch: on or off, and (per AlarmDao) not snoozed.
        val switched = stored?.copy(enabled = enabled, snoozedUntil = null)
        val now = if (enabled) clock() else null
        if (now != null && switched != null && SaveValidation.validateStored(switched, now) != SaveValidation.Result.Ok) {
            return WriteResult.PastDate
        }
        val pin = if (now != null && switched != null) Schedule.pinnedDay(switched, now) else null
        writes.setEnabledByUser(id, enabled, origin(), pin)
        scheduler.rescheduleAll()
        repository.getStored(id)?.identity?.takeIf { it.uuid.isNotEmpty() }?.let { identity ->
            rings.notify { now ->
                if (enabled) RingEvent.Edited(identity.uuid, identity.generation, now) else RingEvent.Disabled(identity.uuid, now)
            }
        }
        return WriteResult.Saved(id)
    }

    /**
     * Adds the alarms of a backup that are not already stored, by [ImportRule.plan] against the
     * table as it is now and [clock] read once: never updates or deletes a stored alarm, stores a
     * past one-off switched off instead of refusing the import, and re-registers the system alarms
     * once if anything was added (none otherwise). Only called after the user confirmed on screen.
     *
     * [uuids] are the alarms' uuids from the file (null where it has none). An alarm whose uuid is
     * already stored is skipped like an equivalent one; an added alarm keeps its uuid unless that
     * uuid was deleted here, and otherwise gets a new one. Each added alarm is a new definition on
     * this install: revision 1, generation 1, this origin.
     */
    suspend fun importAlarms(incoming: List<Alarm>, uuids: List<String?> = incoming.map { null }): ImportResult {
        val stored = repository.getAllStored()
        val now = clock()
        val plan = ImportRule.plan(
            stored.map { it.alarm },
            incoming,
            now,
            incomingUuids = uuids,
            storedUuids = stored.mapTo(HashSet()) { it.identity.uuid },
            deletedUuids = repository.tombstones().mapTo(HashSet()) { it.uuid },
        )
        try {
            for ((alarm, uuid) in plan.toAdd.zip(plan.uuids)) {
                writes.store(alarm, AlarmIdentity.first(uuid ?: newUuid(), origin(), Schedule.pinnedDay(alarm, now)))
            }
        } finally {
            // Even if a write failed part-way, what was added is registered. Importing the same
            // file again adds only what is still missing.
            if (plan.toAdd.isNotEmpty()) scheduler.rescheduleAll()
        }
        return ImportResult(added = plan.toAdd.size, alreadyPresent = plan.alreadyPresent)
    }

    /**
     * Snoozes alarm [id] for [minutes] from [clock]'s now, as an occurrence of its own. Bookkeeping,
     * not a user store, so it is never refused, and the user's switch is left as it is. The ringing
     * service does not use this: a snooze of a ring is decided by [RingCoordinator], which keeps
     * the ring's own occurrence.
     */
    suspend fun snooze(id: Long, minutes: Int) {
        repository.setSnoozed(id, clock().toInstant().toEpochMilli() + minutes * 60_000L)
        scheduler.rescheduleAll()
    }
}
