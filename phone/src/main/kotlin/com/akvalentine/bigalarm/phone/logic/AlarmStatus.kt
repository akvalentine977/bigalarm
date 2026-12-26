package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Format
import com.akvalentine.bigalarm.core.Registration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Where one alarm stands on this phone (plan milestone 4, item 3). Every alarm in the list is
 * saved; beyond that it is one of these. Milestone 5 (sync) adds the peer's states here, received
 * and scheduled on the watch, from the watch's receipts; until then the phone shows nothing about
 * the watch, and nothing here claims anything about it.
 */
enum class ScheduleState {
    /** The system took the registration the database wants: an exact alarm clock at [AlarmStatus.atMillis]. */
    SCHEDULED,

    /** The system refused exact alarms: nothing is registered for it; the status screen has the remedy. */
    NEEDS_PERMISSION,

    /** Registered by an earlier run of the app; this run has not asked the system yet (it does on every start). */
    CHECKING,

    /** Switched off (or a one-off that has rung): no registration. */
    OFF,

    /** On, but there is nothing to ring (no next time, such as a week with no day chosen). */
    NOT_SCHEDULED,
}

data class AlarmStatus(val state: ScheduleState, val atMillis: Long? = null)

/** Works out an alarm's [AlarmStatus] from what the database wants and what the system answered. Pure Kotlin. */
object AlarmStatuses {

    /**
     * [alarm] as the list shows it, the [registration] the scheduler recorded for it (null: none
     * wanted) and the [record] of the last call to the system for it in this process.
     */
    fun of(alarm: Alarm, registration: Registration?, record: ExactRecord?): AlarmStatus {
        if (registration == null) return AlarmStatus(if (alarm.enabled) ScheduleState.NOT_SCHEDULED else ScheduleState.OFF)
        if (record == null || record.key != registration.key) return AlarmStatus(ScheduleState.CHECKING)
        return when (record.outcome) {
            ExactOutcome.SCHEDULED -> AlarmStatus(ScheduleState.SCHEDULED, record.atMillis)
            ExactOutcome.REFUSED -> AlarmStatus(ScheduleState.NEEDS_PERMISSION)
            ExactOutcome.CANCELLED -> AlarmStatus(ScheduleState.CHECKING)
        }
    }

    /** The status line under an alarm in the list. */
    fun text(status: AlarmStatus, zone: ZoneId, is24h: Boolean, locale: Locale): String = when (status.state) {
        ScheduleState.SCHEDULED -> {
            val at = Instant.ofEpochMilli(status.atMillis!!).atZone(zone)
            "$SCHEDULED for " + Format.date(at.toLocalDate().toEpochDay(), locale) + ", " + Format.time(at.hour, at.minute, is24h, locale)
        }
        ScheduleState.NEEDS_PERMISSION -> NEEDS_PERMISSION + ". See Status."
        ScheduleState.CHECKING -> "Saved. Checking with the phone..."
        ScheduleState.OFF -> "Saved. Off: nothing registered."
        ScheduleState.NOT_SCHEDULED -> "Saved. Nothing to ring."
    }

    const val SCHEDULED = "Scheduled on this phone"
    const val NEEDS_PERMISSION = "Needs permission: not scheduled"
}
