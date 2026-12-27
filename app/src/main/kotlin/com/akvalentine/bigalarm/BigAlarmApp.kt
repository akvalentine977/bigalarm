package com.akvalentine.bigalarm

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.util.Log
import com.akvalentine.bigalarm.alarm.AlarmActions
import com.akvalentine.bigalarm.alarm.AlarmManagerExactAlarms
import com.akvalentine.bigalarm.alarm.AlarmScheduler
import com.akvalentine.bigalarm.alarm.GmsWearApi
import com.akvalentine.bigalarm.alarm.RingCoordinator
import com.akvalentine.bigalarm.alarm.SyncLink
import com.akvalentine.bigalarm.alarm.SyncRunner
import com.akvalentine.bigalarm.alarm.WatchAlarmIntents
import com.akvalentine.bigalarm.core.RingPolicy
import com.akvalentine.bigalarm.data.AlarmBackupFile
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.data.AlarmRepository
import com.akvalentine.bigalarm.data.DeviceOrigin
import com.akvalentine.bigalarm.data.RoomTransactions
import com.akvalentine.bigalarm.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** Hand-rolled dependency graph; small enough that a DI framework would be overkill. */
class AppGraph(context: Context) {
    val settings = Settings(context)
    /** This install's origin id, recorded on every change the user makes here. */
    val origin = DeviceOrigin.of(context)
    val database = AlarmDatabase.build(context, origin)
    val repository = AlarmRepository(database.alarmDao())

    /** The auto-silence time: how long a ring lasts, and how long a due ring not yet delivered stays due. */
    private fun ringMillis(): Long = settings.autoSilenceMinutes.value.coerceIn(1, 60) * 60_000L

    /** Serialises every ringing decision and every reschedule in this process. */
    private val decisions = Mutex()
    val scheduler = AlarmScheduler(
        repository,
        AlarmManagerExactAlarms(context, WatchAlarmIntents(context)),
        lateWindowMillis = ::ringMillis,
        lock = decisions,
    )
    /** One transaction for a decision's writes: a ring's and what the sync records of it, or an edit and its revision. */
    private val transactions = RoomTransactions(database)
    val coordinator = RingCoordinator(
        repository,
        scheduler,
        policy = { RingPolicy(timeoutMillis = ringMillis()) },
        log = { Log.i("RingCoordinator", it) },
        transactions = transactions,
    )

    /** Work of the link and the listener service that outlives the callback that started it. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The direct link to the phone ([SyncLink]); its switch is [Settings.syncEnabled]. */
    val link = SyncLink(GmsWearApi(context), settings.linkPrefs, background, log = { Log.i("SyncLink", it) })

    /**
     * The watch-phone sync (plan milestone 5). Every edit and every Dismiss and Snooze made here
     * goes through it and is recorded with its revision. Its transport is [link], the direct link
     * to the phone over the Wear OS MessageClient; with "Sync with the phone" off (the default)
     * the link sends and takes nothing, and the watch rings and lists exactly as without sync.
     */
    val sync = SyncRunner(
        database.alarmDao(),
        database.syncDao(),
        transactions,
        scheduler,
        coordinator,
        self = origin::id,
        transport = link,
        log = { Log.i("SyncRunner", it) },
        observer = { link.afterStep(it) },
    ).also { link.attach(it) }

    val actions = AlarmActions(repository, scheduler, origin::id, rings = coordinator, writes = sync)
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
        reconcileOnStart()
    }

    /**
     * Every start of the process (after a crash, a kill, an update) brings the system's
     * registrations back in line with the database, so a change whose registration a dead process
     * did not finish is registered now, once. A ring the dead process left behind is picked up by
     * the ringing service when it next starts (the system restarts it, or the next ring, a reboot,
     * an update or opening the app starts it).
     */
    private fun reconcileOnStart() {
        val graph = graph
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            runCatching { graph.scheduler.rescheduleAll() }.onFailure { Log.e(TAG, "Reconcile on start failed", it) }
            runCatching { graph.sync.tick() }.onFailure { Log.e(TAG, "Sync housekeeping on start failed", it) }
            // The capability as the switch says, and a first look for the phone (nothing when off).
            graph.link.start()
        }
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
        private const val TAG = "BigAlarmApp"
    }
}

val Context.appGraph: AppGraph
    get() = (applicationContext as BigAlarmApp).graph
