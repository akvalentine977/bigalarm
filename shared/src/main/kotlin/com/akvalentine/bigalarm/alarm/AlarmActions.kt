package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.ImportRule
import com.akvalentine.bigalarm.core.SaveValidation
import com.akvalentine.bigalarm.data.AlarmRepository
import java.time.ZonedDateTime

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
 */
class AlarmActions(
    private val repository: AlarmRepository,
    private val scheduler: SystemAlarms,
    private val clock: () -> ZonedDateTime = ZonedDateTime::now,
) {

    /**
     * Saves [edited], the editor's draft of [original] (null for a new alarm). The stored alarm is
     * [SaveValidation.asStored]: a pending snooze is cleared (the new settings win) and a changed
     * switched-off alarm turns on. A past dated one-off is refused with [WriteResult.PastDate].
     */
    suspend fun save(original: Alarm?, edited: Alarm): WriteResult =
        store(SaveValidation.asStored(original, edited))

    /** Stores a switched-on copy of [source] as a new alarm, under the same rule as [save]. */
    suspend fun duplicate(source: Alarm): WriteResult =
        store(source.copy(id = 0, createdAt = 0, enabled = true, snoozedUntil = null))

    private suspend fun store(alarm: Alarm): WriteResult {
        if (SaveValidation.validateStored(alarm, clock()) != SaveValidation.Result.Ok) {
            return WriteResult.PastDate
        }
        val id = repository.upsert(alarm)
        scheduler.rescheduleAll()
        return WriteResult.Saved(id)
    }

    suspend fun delete(id: Long) {
        scheduler.cancel(id)
        repository.delete(id)
        scheduler.rescheduleAll()
    }

    /**
     * Switches alarm [id] on or off (clearing any snooze). Switching off always succeeds. Switching
     * on a one-off whose date and time have passed is refused with [WriteResult.PastDate]: the user
     * has to choose a new date in the editor first.
     */
    suspend fun setEnabled(id: Long, enabled: Boolean): WriteResult {
        if (enabled) {
            val stored = repository.get(id)
            // As the row will read after the switch: on, and (per AlarmDao.setEnabled) not snoozed.
            val switchedOn = stored?.copy(enabled = true, snoozedUntil = null)
            if (switchedOn != null && SaveValidation.validateStored(switchedOn, clock()) != SaveValidation.Result.Ok) {
                return WriteResult.PastDate
            }
        }
        repository.setEnabled(id, enabled)
        scheduler.rescheduleAll()
        return WriteResult.Saved(id)
    }

    /**
     * Adds the alarms of a backup that are not already stored, by [ImportRule.plan] against the
     * table as it is now and [clock] read once: never updates or deletes a stored alarm, stores a
     * past one-off switched off instead of refusing the import, and re-registers the system alarms
     * once if anything was added (none otherwise). Only called after the user confirmed on screen.
     */
    suspend fun importAlarms(incoming: List<Alarm>): ImportResult {
        val plan = ImportRule.plan(repository.getAll(), incoming, clock())
        try {
            for (alarm in plan.toAdd) repository.upsert(alarm)
        } finally {
            // Even if a write failed part-way, what was added is registered. Importing the same
            // file again adds only what is still missing.
            if (plan.toAdd.isNotEmpty()) scheduler.rescheduleAll()
        }
        return ImportResult(added = plan.toAdd.size, alreadyPresent = plan.alreadyPresent)
    }

    /** Snoozes a ringing alarm. Bookkeeping, not a user store, so it is never refused. */
    suspend fun snooze(id: Long, minutes: Int) {
        repository.setSnoozed(id, System.currentTimeMillis() + minutes * 60_000L)
        scheduler.rescheduleAll()
    }
}
