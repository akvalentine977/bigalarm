package com.akvalentine.bigalarm.alarm

/**
 * What [AlarmActions] needs from the system alarm registry. [AlarmScheduler] is the only real
 * implementation; the interface exists so the action rules can be tested without AlarmManager.
 */
interface SystemAlarms {
    /** Recomputes and re-registers all alarms from the database. */
    suspend fun rescheduleAll()

    /** Removes the system alarm registered for [alarmId], if any. */
    suspend fun cancel(alarmId: Long)
}
