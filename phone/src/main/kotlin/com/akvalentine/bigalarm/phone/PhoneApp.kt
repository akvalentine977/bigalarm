package com.akvalentine.bigalarm.phone

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.akvalentine.bigalarm.alarm.GmsWearApi
import com.akvalentine.bigalarm.alarm.SyncLink
import com.akvalentine.bigalarm.alarm.SystemAlarms
import com.akvalentine.bigalarm.alarm.WearApi
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.data.AlarmRepository
import com.akvalentine.bigalarm.data.DeviceOrigin
import com.akvalentine.bigalarm.data.RoomTransactions
import com.akvalentine.bigalarm.phone.alarm.AndroidAlarmClock
import com.akvalentine.bigalarm.phone.alarm.PhoneAlarmIntents
import com.akvalentine.bigalarm.phone.alarm.PhoneNotifications
import com.akvalentine.bigalarm.phone.alarm.SystemChecks
import com.akvalentine.bigalarm.phone.logic.PhoneAlarms
import com.akvalentine.bigalarm.phone.logic.PhoneSettingsRules
import com.akvalentine.bigalarm.phone.logic.PhoneWrites
import com.akvalentine.bigalarm.phone.logic.SyncStore
import com.akvalentine.bigalarm.phone.logic.SystemAlarmClock
import com.akvalentine.bigalarm.phone.logic.SystemSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.time.ZonedDateTime

/**
 * The phone app's dependency graph, small enough to build by hand, as the watch's is.
 *
 * The database is the phone's own `alarms.db`, opened through the shared [AlarmDatabase.build], so
 * the phone and the watch have one schema (version 4). Scheduling and ringing are the shared rules
 * wired as the watch wires them ([PhoneAlarms]: the shared AlarmScheduler, RingCoordinator and
 * AlarmActions on one lock), registering through the phone's own [AndroidAlarmClock]. [clock] is
 * the one clock of the writes, the scheduler, the ringing decisions and every "next ring" text.
 * Tests pass a fixed clock, an in-memory [database] and [settings] of their own, an [alarmClock]
 * kept in memory and the system's permission state as [checks].
 */
class PhoneGraph(
    context: Context,
    val clock: () -> ZonedDateTime = ZonedDateTime::now,
    database: AlarmDatabase? = null,
    val settings: PhoneSettings = PhoneSettings(context),
    alarmClock: SystemAlarmClock? = null,
    private val checks: () -> SystemSnapshot = { SystemChecks.read(context) },
    /** Play services' Wearable clients, or a stand-in (tests). */
    wear: WearApi? = null,
) {
    /** This install's origin id, recorded on every change made here (as on the watch). */
    val origin: DeviceOrigin = DeviceOrigin.of(context)
    val database: AlarmDatabase = database ?: AlarmDatabase.build(context, origin)
    val repository = AlarmRepository(this.database.alarmDao())

    /** Work of the link and the listener service that outlives the callback that started it. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The direct link to the watch ([SyncLink]); its switch is [PhoneSettings.syncEnabled], off by default. */
    val link = SyncLink(wear ?: GmsWearApi(context), settings.linkPrefs, background, log = { Log.i("SyncLink", it) })

    private val alarms = PhoneAlarms(
        repository,
        alarmClock ?: AndroidAlarmClock(context, PhoneAlarmIntents(context)),
        origin::id,
        ringMillis = { PhoneSettingsRules.ringMillis(settings.autoSilenceMinutes.value) },
        clock = clock,
        log = { Log.i("RingCoordinator", it) },
        store = SyncStore(this.database.alarmDao(), this.database.syncDao(), RoomTransactions(this.database)),
        transport = link,
        observer = { link.afterStep(it) },
    )

    /** What the system answered for each alarm's registration in this process. */
    val ledger = alarms.ledger
    val scheduler = alarms.scheduler
    val coordinator = alarms.coordinator

    /** The watch-phone sync; its transport is [link] (nothing sent or received while sync is off). */
    val sync = alarms.sync!!.also { link.attach(it) }

    /** Where the writes register alarms with the system: the shared scheduler. */
    val systemAlarms: SystemAlarms = alarms.systemAlarms
    val writes: PhoneWrites = alarms.writes

    private val _system = MutableStateFlow(checks())

    /** What the system allows the app, as of the last [refreshSystem]. */
    val system: StateFlow<SystemSnapshot> = _system

    /** Reads the system's permission state again (the app does on every resume). */
    fun refreshSystem() {
        _system.value = checks()
    }
}

class PhoneApp : Application() {

    private var current: PhoneGraph? = null

    /** The app's graph, made on first use. */
    val graph: PhoneGraph
        get() = current ?: synchronized(this) { current ?: PhoneGraph(this).also { current = it } }

    override fun onCreate() {
        super.onCreate()
        PhoneNotifications.createChannels(this)
        reconcileOnStart()
    }

    /**
     * Every start of the process (after a crash, a kill, an update, a reboot) brings the system's
     * registrations back in line with the database, as the watch does. A ring the dead process left
     * behind is picked up by the ringing service when it next starts.
     */
    private fun reconcileOnStart() {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            runCatching { graph.scheduler.rescheduleAll() }.onFailure { Log.e(TAG, "Reconcile on start failed", it) }
            runCatching { graph.sync.tick() }.onFailure { Log.e(TAG, "Sync housekeeping on start failed", it) }
            // The capability as the switch says, and a first look for the watch (nothing when off).
            graph.link.start()
        }
    }

    /** Tests replace the graph (an in-memory database, a fixed clock) before an activity starts. */
    @VisibleForTesting
    fun replaceGraph(graph: PhoneGraph?) {
        synchronized(this) { current = graph }
    }

    private companion object {
        const val TAG = "PhoneApp"
    }
}

val Context.phoneGraph: PhoneGraph
    get() = (applicationContext as PhoneApp).graph
