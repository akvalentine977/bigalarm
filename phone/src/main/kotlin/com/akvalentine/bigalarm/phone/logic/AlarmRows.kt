package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Format
import com.akvalentine.bigalarm.core.NameFormat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.Schedule
import java.time.ZonedDateTime
import java.util.Locale

/**
 * The "next ring" text: the next time the shared schedule rules ([Schedule.nextTrigger]) give an
 * alarm, as a date and a time. Worked out from the clock, never read from the system (what the
 * system holds is the row's status line, AlarmStatuses). Pure Kotlin.
 */
object NextRing {

    fun text(alarm: Alarm, now: ZonedDateTime, is24h: Boolean, locale: Locale): String {
        val next = Schedule.nextTrigger(alarm, now)
        return when {
            next != null -> "Next ring " + Format.date(next.toLocalDate().toEpochDay(), locale) + ", " +
                Format.time(next.hour, next.minute, is24h, locale)
            !alarm.enabled -> "Off"
            alarm.repeat.type == RepeatType.ONCE && alarm.repeat.anchorEpochDay != null -> "Date has passed"
            else -> "Will not ring: no days chosen"
        }
    }

    /**
     * The short form for a row without the extra information: only the day of the next ring, or
     * the same words as [text] when there is none.
     */
    fun day(alarm: Alarm, now: ZonedDateTime, is24h: Boolean, locale: Locale): String {
        val next = Schedule.nextTrigger(alarm, now) ?: return text(alarm, now, is24h, locale)
        return Format.date(next.toLocalDate().toEpochDay(), locale)
    }

    /**
     * The editor's line under the settings, as the watch's editor words it: when the draft would
     * ring next (as if switched on, any snooze dropped, since a save clears it) and how far off
     * that is, or that saving turns a switched-off alarm on, or that any change would.
     */
    fun editorHint(draft: AlarmDraft, now: ZonedDateTime, is24h: Boolean, locale: Locale): String {
        val alarm = draft.alarm.copy(enabled = true, snoozedUntil = null)
        val next = Schedule.nextTrigger(alarm, now)
        val nextText = text(alarm, now, is24h, locale) + (next?.let { " (" + Format.untilText(it, now) + ")" } ?: "")
        return when {
            draft.turnsOnWhenSaved -> "Turns on when saved. $nextText"
            draft.wasOff -> "This alarm is off. Any change turns it on."
            else -> nextText
        }
    }
}

/** One row of the alarm list, as it is shown and read out. */
data class AlarmRow(
    val id: Long,
    /** The name as shown: the shared abbreviations, and capitals if that setting is on. */
    val name: String,
    val time: String,
    val repeat: String,
    val enabled: Boolean,
    val nextRing: String,
    /** The whole row as one sentence for a screen reader. */
    val description: String,
    /** Only the day it rings next (or why it will not), for a row without the extra information. */
    val nextDay: String = nextRing,
    /** The row without the extra information as one sentence for a screen reader. */
    val briefDescription: String = description,
)

/** The list's rows. Pure Kotlin; the screen only draws them. */
object AlarmRows {

    /**
     * One row per alarm, in the order given: the database's order (time, then name), the same
     * query the watch's list uses.
     */
    fun of(alarms: List<Alarm>, now: ZonedDateTime, is24h: Boolean, uppercase: Boolean, locale: Locale): List<AlarmRow> =
        alarms.map { alarm ->
            val name = NameFormat.display(alarm.name, uppercase, locale)
            val time = Format.time(alarm.hour, alarm.minute, is24h, locale)
            val repeat = Format.repeat(alarm.repeat, locale)
            val next = NextRing.text(alarm, now, is24h, locale)
            val day = NextRing.day(alarm, now, is24h, locale)
            AlarmRow(alarm.id, name, time, repeat, alarm.enabled, next, "$name, $time, $repeat, $next", day, "$name, $time, $day")
        }
}
