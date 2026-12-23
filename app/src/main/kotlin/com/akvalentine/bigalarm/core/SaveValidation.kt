package com.akvalentine.bigalarm.core

import java.time.ZonedDateTime

/**
 * The Save-time guard: decides whether an edited alarm may be stored, so a one-off whose date has
 * already passed is never silently written and then disabled by the scheduler (or left to ring as a
 * phantom). Pure Kotlin so it can be unit-tested on the JVM and shared by every app.
 */
object SaveValidation {

    /** Typed outcome of [validateForSave]; the editor and list turn a rejection into a message. */
    sealed interface Result {
        /** The alarm may be saved exactly as [Edits.onSave] would store it. */
        data object Ok : Result

        /**
         * An enabled, explicitly-dated one-off alarm whose resolved time is not in the future.
         * The draft must be kept so the user can pick a later date.
         */
        data class PastOnce(val message: String = "Choose a future date and time") : Result
    }

    /**
     * Validate [draft] (the alarm being saved) against [original] (the stored alarm it edits, or
     * null for a new alarm) at [now].
     *
     * [Edits.onSave] is applied first, so a switched-off alarm that was changed turns on and is then
     * held to the same rule. Only an **enabled, explicitly-dated ONCE** alarm can be rejected: its
     * chosen date and time are resolved in [now]'s zone with the same rules as [Schedule.nextTrigger]
     * and must fall **strictly after** [now]. Any pending snooze is ignored, because saving clears
     * it. Undated one-offs (which mean the next occurrence), past EVERY_N_DAYS anchors (a phase
     * anchor, not a fire date) and disabled alarms are never rejected here.
     */
    fun validateForSave(original: Alarm?, draft: Alarm, now: ZonedDateTime): Result {
        // Apply the save rule first: a switched-off alarm that was changed turns on, and is then
        // held to the same standard as one that was already on.
        val toSave = Edits.onSave(original, draft)
        // AlarmActions.save() clears any pending snooze, so validate the alarm as it will be stored.
        val asSaved = toSave.copy(snoozedUntil = null)
        val repeat = asSaved.repeat
        // Only an enabled, explicitly-dated ONCE alarm can be rejected for being in the past.
        // Undated one-offs mean the next occurrence, past EVERY_N_DAYS anchors are a phase anchor,
        // and a disabled alarm that was not changed stays off — none of these are rejected here.
        if (asSaved.enabled && repeat.type == RepeatType.ONCE && repeat.anchorEpochDay != null) {
            val trigger = Schedule.nextTrigger(asSaved, now)
            // nextTrigger resolves the chosen date + hour:minute in now's zone with the same DST
            // rules the scheduler uses, and returns null when that instant is not strictly after now.
            if (trigger == null || !trigger.isAfter(now)) {
                return Result.PastOnce()
            }
        }
        return Result.Ok
    }
}