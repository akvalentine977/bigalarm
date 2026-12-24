package com.akvalentine.bigalarm.alarm

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Context
import android.util.Log
import com.akvalentine.bigalarm.core.AttemptKey
import java.time.ZonedDateTime

/**
 * Registers alarms with [AlarmManager.setAlarmClock], which Android treats as the highest-priority
 * kind of alarm: delivery is never shifted and low-power modes are exited for it. The
 * PendingIntents come from [intents], so the app decides which receiver rings and which screen the
 * system's next-alarm indicator opens. Cancelling removes the registration and its PendingIntent,
 * so a cancelled attempt can neither fire nor be found again.
 */
class AlarmManagerExactAlarms(context: Context, private val intents: AlarmIntents) : ExactAlarms {

    private val alarmManager: AlarmManager = context.getSystemService(AlarmManager::class.java)

    // Lint only knows SCHEDULE_EXACT_ALARM; USE_EXACT_ALARM (declared by the app) grants the same capability on API 33+.
    @SuppressLint("MissingPermission")
    override fun set(alarmId: Long, key: AttemptKey, at: ZonedDateTime) {
        val triggerMillis = at.toInstant().toEpochMilli()
        val operation = intents.fire(key, alarmId)!!
        val showIntent = intents.show()
        if (alarmManager.canScheduleExactAlarms()) {
            alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerMillis, showIntent), operation)
        } else {
            // Should not happen with USE_EXACT_ALARM, but never silently drop an alarm.
            Log.w(TAG, "Exact alarms not permitted; falling back to inexact scheduling")
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, operation)
        }
        Log.i(TAG, "Alarm $alarmId attempt $key scheduled for $at")
    }

    override fun cancel(key: AttemptKey) {
        val operation = intents.fire(key, alarmId = 0, create = false) ?: return
        alarmManager.cancel(operation)
        operation.cancel()
        Log.i(TAG, "Attempt $key cancelled")
    }

    override fun retireLegacy(alarmIds: Collection<Long>): Int {
        var retired = 0
        for (id in alarmIds) {
            val operation = intents.legacyFire(id) ?: continue
            alarmManager.cancel(operation)
            operation.cancel()
            retired++
        }
        Log.i(TAG, "Retired $retired registrations of the releases before schema version 3 (checked ${alarmIds.size} row ids)")
        return retired
    }

    private companion object {
        /** The tag the scheduler has always logged under; HANDOFF tells readers of the log to look for it. */
        const val TAG = "AlarmScheduler"
    }
}
