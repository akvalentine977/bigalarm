package com.akvalentine.bigalarm.phone.alarm

import android.Manifest
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import com.akvalentine.bigalarm.phone.logic.ChannelState
import com.akvalentine.bigalarm.phone.logic.SystemSnapshot

/** Reads what the system allows the app now, for the status screen and the list's top line. Each call asks again. */
object SystemChecks {

    fun read(context: Context): SystemSnapshot {
        val notifications = context.getSystemService(NotificationManager::class.java)
        return SystemSnapshot(
            exactAlarms = runCatching { context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() }.getOrDefault(false),
            notificationsPermission = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            notificationsEnabled = notifications.areNotificationsEnabled(),
            ringingChannel = channel(notifications, PhoneNotifications.CHANNEL_RINGING, needsPopUp = true),
            missedChannel = channel(notifications, PhoneNotifications.CHANNEL_MISSED, needsPopUp = false),
            fullScreen = notifications.canUseFullScreenIntent(),
            backgroundRestricted = context.getSystemService(ActivityManager::class.java).isBackgroundRestricted,
        )
    }

    /**
     * The owner's state of channel [id]. The ringing channel must pop up (high importance); the
     * missed one is enough when shown at all (it is made at default importance).
     */
    private fun channel(manager: NotificationManager, id: String, needsPopUp: Boolean): ChannelState {
        val channel = manager.getNotificationChannel(id) ?: return ChannelState.MISSING
        return when {
            channel.importance == NotificationManager.IMPORTANCE_NONE -> ChannelState.BLOCKED
            needsPopUp && channel.importance < NotificationManager.IMPORTANCE_HIGH -> ChannelState.LOWERED
            !needsPopUp && channel.importance < NotificationManager.IMPORTANCE_DEFAULT -> ChannelState.LOWERED
            else -> ChannelState.OK
        }
    }
}
