package com.akvalentine.bigalarm.alarm

import android.app.PendingIntent
import com.akvalentine.bigalarm.core.AttemptKey

/**
 * The PendingIntents an app hands to [AlarmManagerExactAlarms]. Each app supplies its own, because
 * the receiver that rings and the screen that opens belong to the app, not to this module.
 *
 * Since schema version 3 every registration is one attempt ([AttemptKey]) and its PendingIntent
 * carries the key in its data URI ([com.akvalentine.bigalarm.core.RingUri]), so each attempt has an
 * identity of its own. The releases before it registered one PendingIntent per alarm row id, with
 * no data; [legacyFire] rebuilds exactly that identity so an update can find and retire them.
 */
interface AlarmIntents {
    /** The broadcast the system sends when attempt [key] of alarm row [alarmId] is due, or null with [create] false and none exists. */
    fun fire(key: AttemptKey, alarmId: Long, create: Boolean = true): PendingIntent?

    /** The registration of the releases before version 3 for row [alarmId], if one exists; never made anew. */
    fun legacyFire(alarmId: Long): PendingIntent?

    /** What the system opens when the user taps its next-alarm indicator. */
    fun show(): PendingIntent
}
