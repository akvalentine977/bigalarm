package com.akvalentine.bigalarm.phone.alarm

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.akvalentine.bigalarm.alarm.AlarmIntents
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.RingUri
import com.akvalentine.bigalarm.phone.MainActivity
import com.akvalentine.bigalarm.phone.logic.ReceiverRules
import com.akvalentine.bigalarm.phone.logic.SystemAlarmClock

/**
 * The phone's [AlarmIntents]. Each attempt is registered as an explicit broadcast to
 * [PhoneAlarmReceiver] with the phone's own action ([ReceiverRules.ACTION_FIRE]) and the attempt's
 * key as its data URI ([RingUri]), the scheme the watch uses; request code 0 and immutable, so the
 * data alone tells two attempts apart. [MainActivity] is what the system's next-alarm indicator
 * opens.
 *
 * The phone and the watch share the application id (by the plan, for sync), but never a
 * PendingIntent: a PendingIntent belongs to the device and the package that made it, the phone's
 * receiver, service and screen are classes of the phone's own package
 * (`com.akvalentine.bigalarm.phone.*`), and its actions are named under `...phone.action.*`, so no
 * intent of one app can be taken for the other's, even in a log.
 *
 * The phone never had a release that registered alarms by row id, so there is no [legacyFire].
 */
class PhoneAlarmIntents(private val context: Context) : AlarmIntents {

    override fun fire(key: AttemptKey, alarmId: Long, create: Boolean): PendingIntent? {
        val intent = Intent(context, PhoneAlarmReceiver::class.java)
            .setAction(ReceiverRules.ACTION_FIRE)
            .setData(key.uri())
            .putExtra(PhoneAlarmReceiver.EXTRA_ALARM_ID, alarmId)
        val flags = PendingIntent.FLAG_IMMUTABLE or if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        return PendingIntent.getBroadcast(context, 0, intent, flags)
    }

    override fun legacyFire(alarmId: Long): PendingIntent? = null

    override fun show(): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}

/**
 * The system's alarm clock on the phone: `AlarmManager.setAlarmClock`, the highest-priority alarm
 * Android has (delivered at its time, idle modes exited for it, shown as the next alarm). The only
 * place the phone registers anything with AlarmManager; [com.akvalentine.bigalarm.phone.logic.ExactRegistry]
 * decides whether to call it.
 */
class AndroidAlarmClock(context: Context, private val intents: AlarmIntents) : SystemAlarmClock {

    private val alarmManager: AlarmManager = context.getSystemService(AlarmManager::class.java)

    override fun canScheduleExact(): Boolean = alarmManager.canScheduleExactAlarms()

    // Lint knows SCHEDULE_EXACT_ALARM only; USE_EXACT_ALARM (declared) gives the same on API 33+,
    // and ExactRegistry checks canScheduleExactAlarms and catches the SecurityException anyway.
    @SuppressLint("MissingPermission")
    override fun setAlarmClock(alarmId: Long, key: AttemptKey, atMillis: Long) {
        val operation = intents.fire(key, alarmId)!!
        alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(atMillis, intents.show()), operation)
    }

    override fun cancel(key: AttemptKey) {
        val operation = intents.fire(key, alarmId = 0, create = false) ?: return
        alarmManager.cancel(operation)
        operation.cancel()
    }
}

/** The data URI that carries this attempt's key in every intent of a ring ([RingUri]). */
fun AttemptKey.uri(): Uri = RingUri.of(this).toUri()
