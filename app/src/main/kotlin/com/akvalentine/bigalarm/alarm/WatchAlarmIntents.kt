package com.akvalentine.bigalarm.alarm

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.RingUri
import com.akvalentine.bigalarm.ui.MainActivity

/**
 * The watch app's [AlarmIntents]. Each attempt is registered with an explicit broadcast to
 * [AlarmReceiver] with [AlarmReceiver.ACTION_FIRE] (the action the app has always used, so the
 * receiver and the system's alarm log look as they did) and the attempt's key as its data URI
 * ([RingUri]); the request code is always 0, so the data alone tells two attempts apart, and the
 * PendingIntent is immutable. [MainActivity] is what the next-alarm indicator opens.
 *
 * The releases before schema version 3 registered the same broadcast without data and with the
 * alarm's row id as request code; [legacyFire] looks those up (never makes one) so they can be
 * retired on the first reschedule after the update.
 */
class WatchAlarmIntents(private val context: Context) : AlarmIntents {

    override fun fire(key: AttemptKey, alarmId: Long, create: Boolean): PendingIntent? {
        val intent = Intent(context, AlarmReceiver::class.java)
            .setAction(AlarmReceiver.ACTION_FIRE)
            .setData(key.uri())
            .putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarmId)
        val flags = PendingIntent.FLAG_IMMUTABLE or if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        return PendingIntent.getBroadcast(context, 0, intent, flags)
    }

    override fun legacyFire(alarmId: Long): PendingIntent? =
        PendingIntent.getBroadcast(
            context,
            alarmId.toInt(),
            Intent(context, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_FIRE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )

    override fun show(): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}

/** The data URI that carries this attempt's key in every intent of a ring ([RingUri]). */
fun AttemptKey.uri(): Uri = RingUri.of(this).toUri()
