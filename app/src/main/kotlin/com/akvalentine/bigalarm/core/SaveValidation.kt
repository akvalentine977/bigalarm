package com.akvalentine.bigalarm.core

import java.time.ZonedDateTime

/**
 * The Save-time guard: decides whether an edited alarm may be stored, so a one-off whose date has
 * already passed is never silently written and then disabled by the scheduler (or left to ring as a
 * phantom). Pure Kotlin so it can be unit-tested on the JVM and shared by every app.
 *
 * `AlarmActions` applies it to every user-facing store or switch-on (Save, Duplicate and the list's
 * switch) before anything is written. The words shown to the user are chosen by the UI.
 */
object SaveValidation {

    /** Typed outcome of [validateForSave]; the editor and list turn a rejection into a message. */
    sealed interface Result {
        /** The alarm may be saved exactly as [asStored] would store it. */
        data object Ok : Result

        /**
         * An enabled, explicitly-dated one-off alarm whose resolved time is not in the future.
         * The draft must be kept so the user can pick a later date.
         */
        data object PastOnce : Result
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
    fun validateForSave(original: Alarm?, draft: Alarm, now: ZonedDateTime): Result =
        validateStored(asStored(original, draft), now)

    /**
     * The alarm exactly as a Save of [draft] stores it: [Edits.onSave] applied (a changed
     * switched-off alarm turns on) and any pending snooze cleared, because the new settings win.
     * This is the one place that rule is applied, so what is validated and what is written are the
     * same object.
     */
    fun asStored(original: Alarm?, draft: Alarm): Alarm =
        Edits.onSave(original, draft).copy(snoozedUntil = null)

    /**
     * Validate [alarm] as it is about to be stored (already passed through [asStored], or switched
     * on by the list) at [now], by the rule [validateForSave] describes. No save rule is re-applied.
     */
    fun validateStored(alarm: Alarm, now: ZonedDateTime): Result {
        val repeat = alarm.repeat
        // Only an enabled, explicitly-dated ONCE alarm can be rejected for being in the past.
        // Undated one-offs mean the next occurrence, past EVERY_N_DAYS anchors are a phase anchor,
        // and a disabled alarm that was not changed stays off — none of these are rejected here.
        if (alarm.enabled && repeat.type == RepeatType.ONCE && repeat.anchorEpochDay != null) {
            // Any snooze is ignored: it is cleared on save, and must never stand in for the date.
            val trigger = Schedule.nextTrigger(alarm.copy(snoozedUntil = null), now)
            // nextTrigger resolves the chosen date + hour:minute in now's zone with the same DST
            // rules the scheduler uses, and returns null when that instant is not strictly after now.
            if (trigger == null || !trigger.isAfter(now)) {
                return Result.PastOnce
            }
        }
        return Result.Ok
    }
}
