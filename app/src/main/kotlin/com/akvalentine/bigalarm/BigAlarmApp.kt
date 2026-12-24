package com.akvalentine.bigalarm

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.akvalentine.bigalarm.alarm.AlarmActions
import com.akvalentine.bigalarm.alarm.AlarmManagerExactAlarms
import com.akvalentine.bigalarm.alarm.AlarmScheduler
import com.akvalentine.bigalarm.alarm.WatchAlarmIntents
import com.akvalentine.bigalarm.data.AlarmBackupFile
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.data.AlarmRepository
import com.akvalentine.bigalarm.data.DeviceOrigin
import com.akvalentine.bigalarm.data.Settings

/** Hand-rolled dependency graph; small enough that a DI framework would be overkill. */
class AppGraph(context: Context) {
    val settings = Settings(context)
    /** This install's origin id, recorded on every change the user makes here. */
    val origin = DeviceOrigin.of(context)
    val database = AlarmDatabase.build(context, origin)
    val repository = AlarmRepository(database.alarmDao())
    val scheduler = AlarmScheduler(repository, AlarmManagerExactAlarms(context, WatchAlarmIntents(context)))
    val actions = AlarmActions(repository, scheduler, origin::id)
    /** The export file, in the app's own external files directory (looked up when used). */
    val backupFile = AlarmBackupFile { context.getExternalFilesDir(null) }
}

class BigAlarmApp : Application() {

    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java)
        // The ringing service does its own vibration and sound, so the channel itself is silent.
        val ringing = NotificationChannel(CHANNEL_RINGING, "Ringing alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Shown while an alarm is ringing"
            setSound(null, null)
            enableVibration(false)
            setBypassDnd(true)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        val missed = NotificationChannel(CHANNEL_MISSED, "Missed alarms", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "An alarm rang until it timed out"
        }
        manager.createNotificationChannel(ringing)
        manager.createNotificationChannel(missed)
    }

    companion object {
        const val CHANNEL_RINGING = "ringing"
        const val CHANNEL_MISSED = "missed"
    }
}

val Context.appGraph: AppGraph
    get() = (applicationContext as BigAlarmApp).graph
