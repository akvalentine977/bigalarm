package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.alarm.SystemAlarms

/**
 * THE SEAM FOR PART B. What the phone's writes ([PhoneWrites], through the shared
 * [AlarmActions][com.akvalentine.bigalarm.alarm.AlarmActions]) are given as the system alarm
 * registry in part A: it registers nothing and cancels nothing, so this build never rings.
 *
 * It is the same interface the watch hands `AlarmActions` (where the shared scheduler fills it).
 * Part B replaces it in one place, `PhoneGraph.systemAlarms` in `PhoneApp.kt`, with a real
 * registry built from the phone's own PendingIntents, and removes the list's "does not ring yet"
 * banner (`ui/NotRingingBanner.kt`).
 */
object NotScheduling : SystemAlarms {
    override suspend fun rescheduleAll() = Unit

    override suspend fun cancel(alarmId: Long) = Unit
}
