package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.alarm.AlarmActions
import com.akvalentine.bigalarm.alarm.DefinitionWrites
import com.akvalentine.bigalarm.alarm.RingEvents
import com.akvalentine.bigalarm.alarm.SystemAlarms
import com.akvalentine.bigalarm.alarm.WriteResult
import com.akvalentine.bigalarm.core.StoredAlarm
import com.akvalentine.bigalarm.data.AlarmRepository
import java.time.ZonedDateTime
import java.util.UUID

/** Outcome of a Save or Duplicate from the phone's editor. */
sealed interface SaveOutcome {
    /** Written; [id] is the alarm's row id. */
    data class Saved(val id: Long) : SaveOutcome

    /** Refused by the shared rule ([com.akvalentine.bigalarm.core.SaveValidation]): a one-off's date and time have passed. */
    data object PastDate : SaveOutcome

    /** Refused: the alarm was changed since the draft was opened. [current] is what is stored now. */
    data class Changed(val current: StoredAlarm) : SaveOutcome

    /** Refused: the alarm was deleted since the draft was opened. */
    data object Deleted : SaveOutcome
}

/**
 * Every write the phone makes. Each one goes through the shared [AlarmActions], the watch's own
 * write path, so the save rules (SaveValidation, an edited off alarm turning on, unchanged saves
 * writing nothing) and the identity bookkeeping are the shared ones, not a copy. The only rule
 * added here is the stale-draft check ([StaleCheck]) before a Save of an existing alarm; a refused
 * save writes nothing and the editor keeps the draft. Pure of Android: tested on the JVM.
 */
class PhoneWrites(private val repository: AlarmRepository, private val actions: AlarmActions) {

    /** A draft of alarm [id] as stored now, or null if there is none. */
    suspend fun open(id: Long): AlarmDraft? = repository.getStored(id)?.let(AlarmDraft::opened)

    /** Alarm [id] with its identity as stored now, or null; for "keep my changes" ([AlarmDraft.rebasedOnto]). */
    suspend fun current(id: Long): StoredAlarm? = repository.getStored(id)

    /**
     * Saves [draft]. An existing alarm is saved only if it is still at the revision the draft was
     * opened on; otherwise nothing is written and the user chooses: reload, or keep their changes
     * ([AlarmDraft.rebasedOnto] / [AlarmDraft.asNew]) and save again.
     */
    suspend fun save(draft: AlarmDraft): SaveOutcome {
        if (!draft.isNew) {
            when (val freshness = StaleCheck.of(draft, repository.getStored(draft.alarm.id))) {
                is Freshness.Changed -> return SaveOutcome.Changed(freshness.current)
                Freshness.Deleted -> return SaveOutcome.Deleted
                Freshness.Fresh -> Unit
            }
        }
        return outcome(actions.save(draft.original, draft.alarm))
    }

    /** Stores a switched-on copy of the draft as shown, as a new alarm with its own identity (as the watch's Duplicate does). */
    suspend fun duplicate(draft: AlarmDraft): SaveOutcome = outcome(actions.duplicate(draft.alarm))

    suspend fun delete(id: Long) = actions.delete(id)

    /** The list's switch; switching on a past one-off is refused by the shared rule. */
    suspend fun setEnabled(id: Long, enabled: Boolean): WriteResult = actions.setEnabled(id, enabled)

    private fun outcome(result: WriteResult): SaveOutcome = when (result) {
        is WriteResult.Saved -> SaveOutcome.Saved(result.id)
        WriteResult.PastDate -> SaveOutcome.PastDate
    }

    companion object {
        /**
         * The phone's writes over [repository]. [system] is where the shared actions register
         * alarms with the system (the shared AlarmScheduler, see [PhoneAlarms]), and [rings] the
         * ringing decisions they tell about a switch-off, a delete or a change, so nothing
         * obsolete keeps ringing (the shared RingCoordinator). [definitions] is where the
         * definition writes go: the sync runner in the app, straight to [repository] in tests.
         */
        fun create(
            repository: AlarmRepository,
            origin: () -> String,
            newUuid: () -> String = { UUID.randomUUID().toString() },
            clock: () -> ZonedDateTime = ZonedDateTime::now,
            system: SystemAlarms,
            rings: RingEvents,
            definitions: DefinitionWrites = DefinitionWrites.direct(repository),
        ): PhoneWrites = PhoneWrites(
            repository,
            AlarmActions(repository, system, origin, newUuid, rings = rings, writes = definitions, clock = clock),
        )
    }
}
