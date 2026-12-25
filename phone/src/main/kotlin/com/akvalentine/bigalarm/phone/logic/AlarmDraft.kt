package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Edits
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.StoredAlarm
import java.time.DayOfWeek
import java.time.ZonedDateTime

/** What a new alarm starts with: the phone's own defaults (Settings, "New alarm defaults"). */
data class NewAlarmDefaults(val vibrate: Boolean, val sound: Boolean, val ringUntilDismissed: Boolean)

/**
 * The repeat modes the editor offers: the watch's five ([RepeatType], with a one-off either for the
 * next time its hour comes round or on a chosen date).
 */
enum class RepeatChoice {
    ONCE,
    ONCE_ON_DATE,
    DAILY,
    WEEKLY,
    EVERY_N_DAYS,
    ;

    companion object {
        fun of(repeat: Repeat): RepeatChoice = when (repeat.type) {
            RepeatType.ONCE -> if (repeat.anchorEpochDay == null) ONCE else ONCE_ON_DATE
            RepeatType.DAILY -> DAILY
            RepeatType.WEEKLY -> WEEKLY
            RepeatType.EVERY_N_DAYS -> EVERY_N_DAYS
        }
    }
}

/**
 * The editor's draft: the alarm as edited ([alarm]), the stored alarm as it was when editing began
 * ([original], null for a new alarm) and that alarm's revision then ([baseRevision]). Nothing is
 * written until Save. Pure Kotlin: every edit the screen makes is a function here, so it is tested
 * on the JVM, and the draft goes into the activity's saved state as [toSaved] (so it outlives a
 * rotation and the process being recreated).
 *
 * The repeat edits make the same changes as the watch's repeat screens (`ui/PickerScreens.kt` in
 * the watch app, which keeps them in its UI code).
 */
data class AlarmDraft(val alarm: Alarm, val original: Alarm?, val baseRevision: Long?) {

    val isNew: Boolean get() = original == null

    /** The alarm was switched off when editing began. */
    val wasOff: Boolean get() = original != null && !original.enabled

    /** Saving turns the alarm on: it was off and something was changed ([Edits], as on the watch). */
    val turnsOnWhenSaved: Boolean get() = original != null && !original.enabled && Edits.isChanged(original, alarm)

    fun update(transform: (Alarm) -> Alarm): AlarmDraft = copy(alarm = transform(alarm))

    private fun repeat(transform: (Repeat) -> Repeat): AlarmDraft = update { it.copy(repeat = transform(it.repeat)) }

    /** Chooses a repeat mode; [today] is the day a mode that needs a date starts with when it has none. */
    fun choose(choice: RepeatChoice, today: Long): AlarmDraft = when (choice) {
        RepeatChoice.ONCE -> repeat { it.copy(type = RepeatType.ONCE, anchorEpochDay = null) }
        RepeatChoice.ONCE_ON_DATE -> repeat { it.copy(type = RepeatType.ONCE, anchorEpochDay = it.anchorEpochDay ?: today) }
        RepeatChoice.DAILY -> repeat { it.copy(type = RepeatType.DAILY) }
        RepeatChoice.WEEKLY -> repeat {
            it.copy(type = RepeatType.WEEKLY, daysMask = if (it.daysMask == 0) Repeat.MON_TO_FRI else it.daysMask)
        }
        RepeatChoice.EVERY_N_DAYS -> repeat { it.copy(type = RepeatType.EVERY_N_DAYS, anchorEpochDay = it.anchorEpochDay ?: today) }
    }

    fun toggleDay(day: DayOfWeek): AlarmDraft = repeat { it.toggled(day) }

    fun setDays(mask: Int): AlarmDraft = repeat { it.copy(daysMask = mask and Repeat.ALL_DAYS) }

    fun setInterval(days: Int): AlarmDraft = repeat { it.copy(intervalDays = days.coerceIn(INTERVAL_RANGE)) }

    /** The one-off's date or the every-N-days start date, whichever the mode has. */
    fun setDate(epochDay: Long): AlarmDraft = repeat { it.copy(anchorEpochDay = epochDay) }

    /**
     * "Keep my changes": the draft's edits, now based on [current], what is stored now. Saving it is
     * checked against [current]'s revision, so a further change meanwhile is caught again.
     */
    fun rebasedOnto(current: StoredAlarm): AlarmDraft =
        copy(alarm = alarm.copy(id = current.alarm.id, createdAt = current.alarm.createdAt), original = current.alarm, baseRevision = current.identity.revision)

    /**
     * "Save as a new alarm", for a draft whose alarm was deleted meanwhile: the same settings as a
     * new alarm (a new row and, when saved, a new uuid), switched on as a changed alarm is.
     */
    fun asNew(): AlarmDraft =
        AlarmDraft(alarm.copy(id = 0, createdAt = 0, enabled = true, snoozedUntil = null), original = null, baseRevision = null)

    /** The draft as values a Bundle can hold, for the saved state; read back with [fromSaved]. */
    fun toSaved(): List<Any?> = listOf(SAVED_FORM, baseRevision) + flatten(alarm) + listOf(original != null) +
        flatten(original ?: alarm)

    companion object {
        /** Every-N-days interval, as on the watch. */
        val INTERVAL_RANGE = 1..90

        private const val SAVED_FORM = "bigalarm-draft-1"
        private const val ALARM_FIELDS = 15

        /** A draft of the stored alarm [stored], as it is now. */
        fun opened(stored: StoredAlarm): AlarmDraft = AlarmDraft(stored.alarm, stored.alarm, stored.identity.revision)

        /** A new alarm an hour from [now], on a five-minute step, with [defaults], as the watch starts one. */
        fun new(now: ZonedDateTime, defaults: NewAlarmDefaults): AlarmDraft {
            val start = now.toLocalTime().plusHours(1)
            return AlarmDraft(
                Alarm(
                    hour = start.hour,
                    minute = (start.minute / 5) * 5,
                    vibrate = defaults.vibrate,
                    sound = defaults.sound,
                    ringUntilDismissed = defaults.ringUntilDismissed,
                ),
                original = null,
                baseRevision = null,
            )
        }

        /** The draft [toSaved] made, or null for anything that is not one. */
        fun fromSaved(saved: List<Any?>): AlarmDraft? {
            if (saved.size != 3 + 2 * ALARM_FIELDS || saved[0] != SAVED_FORM) return null
            return try {
                val alarm = unflatten(saved.subList(2, 2 + ALARM_FIELDS))
                val hasOriginal = saved[2 + ALARM_FIELDS] as Boolean
                val original = if (hasOriginal) unflatten(saved.subList(3 + ALARM_FIELDS, saved.size)) else null
                AlarmDraft(alarm, original, saved[1] as Long?)
            } catch (e: ClassCastException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            } catch (e: NullPointerException) {
                null
            }
        }

        private fun flatten(a: Alarm): List<Any?> = listOf(
            a.id, a.name, a.hour, a.minute, a.enabled,
            a.repeat.type.name, a.repeat.daysMask, a.repeat.intervalDays, a.repeat.anchorEpochDay,
            a.vibrate, a.sound, a.snoozedUntil, a.createdAt, a.snoozeMinutes, a.ringUntilDismissed,
        )

        private fun unflatten(v: List<Any?>): Alarm = Alarm(
            id = v[0] as Long,
            name = v[1] as String,
            hour = v[2] as Int,
            minute = v[3] as Int,
            enabled = v[4] as Boolean,
            repeat = Repeat(
                type = RepeatType.valueOf(v[5] as String),
                daysMask = v[6] as Int,
                intervalDays = v[7] as Int,
                anchorEpochDay = v[8] as Long?,
            ),
            vibrate = v[9] as Boolean,
            sound = v[10] as Boolean,
            snoozedUntil = v[11] as Long?,
            createdAt = v[12] as Long,
            snoozeMinutes = v[13] as Int?,
            ringUntilDismissed = v[14] as Boolean,
        )
    }
}
