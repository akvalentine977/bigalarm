package com.akvalentine.bigalarm.alarm

import android.app.PendingIntent

/**
 * The PendingIntents an app hands to [AlarmManagerExactAlarms]. Each app supplies its own, because
 * the receiver that rings and the screen that opens belong to the app, not to this module.
 *
 * Their identity is part of what an installed app has registered with the system: an update must
 * build [fire] with the same component, action and request code as the release before it, or it
 * can neither replace nor cancel the registrations already on the device.
 */
interface AlarmIntents {
    /** The broadcast the system sends when alarm [alarmId] is due. Distinct per alarm id. */
    fun fire(alarmId: Long): PendingIntent

    /** What the system opens when the user taps its next-alarm indicator. */
    fun show(): PendingIntent
}
