package com.akvalentine.bigalarm.alarm

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Context
import android.util.Log
import java.time.ZonedDateTime

/**
 * Registers alarms with [AlarmManager.setAlarmClock], which Android treats as the highest-priority
 * kind of alarm: delivery is never shifted and low-power modes are exited for it. The
 * PendingIntents come from [intents], so the app decides which receiver rings and which screen the
 * system's next-alarm indicator opens.
 */
class AlarmManagerExactAlarms(context: Context, private val intents: AlarmIntents) : ExactAlarms {

    private val alarmManager: AlarmManager = context.getSystemService(AlarmManager::class.java)

    // Lint only knows SCHEDULE_EXACT_ALARM; USE_EXACT_ALARM (declared by the app) grants the same capability on API 33+.
    @SuppressLint("MissingPermission")
    override fun set(alarmId: Long, at: ZonedDateTime) {
        val triggerMillis = at.toInstant().toEpochMilli()
        val operation = intents.fire(alarmId)
        val showIntent = intents.show()
        if (alarmManager.canScheduleExactAlarms()) {
            alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerMillis, showIntent), operation)
        } else {
            // Should not happen with USE_EXACT_ALARM, but never silently drop an alarm.
            Log.w(TAG, "Exact alarms not permitted; falling back to inexact scheduling")
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, operation)
        }
        Log.i(TAG, "Alarm $alarmId scheduled for $at")
    }

    override fun cancel(alarmId: Long) {
        alarmManager.cancel(intents.fire(alarmId))
    }

    private companion object {
        /** The tag the scheduler has always logged under; HANDOFF tells readers of the log to look for it. */
        const val TAG = "AlarmScheduler"
    }
}
