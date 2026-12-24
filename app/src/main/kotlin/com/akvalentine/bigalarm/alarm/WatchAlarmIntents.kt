package com.akvalentine.bigalarm.alarm

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.akvalentine.bigalarm.ui.MainActivity

/**
 * The watch app's [AlarmIntents]. The installed app's alarms are registered with exactly these:
 * an explicit broadcast to [AlarmReceiver] with [AlarmReceiver.ACTION_FIRE] and the alarm id as
 * request code, and [MainActivity] for the next-alarm indicator. Changing the component, the
 * action or the request code would orphan those registrations on update.
 */
class WatchAlarmIntents(private val context: Context) : AlarmIntents {

    override fun fire(alarmId: Long): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java)
            .setAction(AlarmReceiver.ACTION_FIRE)
            .putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarmId)
        // The request code makes each alarm's PendingIntent distinct (extras are not compared).
        return PendingIntent.getBroadcast(
            context,
            alarmId.toInt(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    override fun show(): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}
