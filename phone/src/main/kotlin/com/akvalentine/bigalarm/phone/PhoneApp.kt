package com.akvalentine.bigalarm.phone

import android.app.Application
import android.content.Context
import androidx.annotation.VisibleForTesting
import com.akvalentine.bigalarm.alarm.SystemAlarms
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.data.AlarmRepository
import com.akvalentine.bigalarm.data.DeviceOrigin
import com.akvalentine.bigalarm.phone.logic.NotScheduling
import com.akvalentine.bigalarm.phone.logic.PhoneWrites
import java.time.ZonedDateTime

/**
 * The phone app's dependency graph, small enough to build by hand, as the watch's is.
 *
 * The database is the phone's own `alarms.db`, opened through the shared [AlarmDatabase.build], so
 * the phone and the watch have one schema (version 3; nothing to migrate on a phone that never had
 * the app). [clock] is the one clock of the writes and of every "next ring" text; tests pass a
 * fixed one. [database] and [settings] are parameters so tests can give an in-memory database and
 * settings of their own.
 */
class PhoneGraph(
    context: Context,
    val clock: () -> ZonedDateTime = ZonedDateTime::now,
    database: AlarmDatabase? = null,
    val settings: PhoneSettings = PhoneSettings(context),
) {
    /** This install's origin id, recorded on every change made here (as on the watch). */
    val origin: DeviceOrigin = DeviceOrigin.of(context)
    val database: AlarmDatabase = database ?: AlarmDatabase.build(context, origin)
    val repository = AlarmRepository(this.database.alarmDao())

    /**
     * Where the writes register alarms with the system. Part A: [NotScheduling], which registers
     * nothing, so the phone never rings. PART B REPLACES THIS LINE with the real registry.
     */
    val systemAlarms: SystemAlarms = NotScheduling

    val writes: PhoneWrites = PhoneWrites.create(repository, origin::id, clock = clock, system = systemAlarms)
}

class PhoneApp : Application() {

    private var current: PhoneGraph? = null

    /** The app's graph, made on first use. */
    val graph: PhoneGraph
        get() = current ?: synchronized(this) { current ?: PhoneGraph(this).also { current = it } }

    /** Tests replace the graph (an in-memory database, a fixed clock) before an activity starts. */
    @VisibleForTesting
    fun replaceGraph(graph: PhoneGraph?) {
        synchronized(this) { current = graph }
    }
}

val Context.phoneGraph: PhoneGraph
    get() = (applicationContext as PhoneApp).graph
