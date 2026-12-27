package com.akvalentine.bigalarm.phone.sync

import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.alarm.AlarmActions
import com.akvalentine.bigalarm.alarm.AlarmScheduler
import com.akvalentine.bigalarm.alarm.ExactAlarms
import com.akvalentine.bigalarm.alarm.LinkNode
import com.akvalentine.bigalarm.alarm.LinkPrefs
import com.akvalentine.bigalarm.alarm.RingCoordinator
import com.akvalentine.bigalarm.alarm.Services
import com.akvalentine.bigalarm.alarm.SyncLink
import com.akvalentine.bigalarm.alarm.SyncRunner
import com.akvalentine.bigalarm.alarm.WearApi
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.RingEffect
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.RingPolicy
import com.akvalentine.bigalarm.core.ServicesState
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.data.AlarmRepository
import com.akvalentine.bigalarm.data.RoomTransactions
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import java.io.IOException
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The in-process pipe between two [Stack]s, in place of Play services: while [up], each side sees
 * the other as one nearby node with the capability (when the other's switch is on) and a send
 * goes straight to the other link's listener entry point; while down, there is no node and every
 * send fails as Play services' does.
 */
class Pipe {
    @Volatile
    var up = false

    /** Messages that went through, for the test of a quiet second sync. */
    val carried = java.util.concurrent.atomic.AtomicInteger()
}

/** The switch (on) and the last contact, in memory. */
class MemoryLinkPrefs : LinkPrefs {
    @Volatile
    var on = true

    @Volatile
    var contact: Long? = null

    override fun enabled() = on
    override fun setEnabled(on: Boolean) {
        this.on = on
    }
    override fun lastContact() = contact
    override fun setLastContact(at: Long) {
        contact = at
    }
}

/** AlarmManager kept in memory (it outlives a process, as the real one does). */
class MemoryExactAlarms : ExactAlarms {
    val byKey = ConcurrentHashMap<AttemptKey, Pair<Long, ZonedDateTime>>()

    override fun set(alarmId: Long, key: AttemptKey, at: ZonedDateTime) {
        byKey[key] = alarmId to at
    }

    override fun cancel(key: AttemptKey) {
        byKey.remove(key)
    }

    override fun retireLegacy(alarmIds: Collection<Long>): Int = 0
}

/**
 * One complete device as both apps wire it (`AppGraph` on the watch, `PhoneAlarms` and
 * `PhoneGraph` on the phone): its own Room database on disk, the shared scheduler, ringing
 * coordinator, write path, sync runner, and a [SyncLink] whose Play services side is the [Pipe].
 * Only the system's AlarmManager ([exact]) and the ringing service (the [sounding] recorder) are
 * stand-ins. [boot] is a start of the process: everything but the database file and [exact] made
 * anew, so calling it again is process death.
 */
class Stack(
    val name: String,
    val origin: String,
    val node: String,
    private val pipe: Pipe,
    private val time: () -> ZonedDateTime,
) {
    lateinit var other: Stack
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName = "twostacks-$name-${UUID.randomUUID()}.db"

    val prefs = MemoryLinkPrefs()

    val exact = MemoryExactAlarms()

    @Volatile
    var sounding: AttemptKey? = null
        private set
    val starts = CopyOnWriteArrayList<Pair<AttemptKey, Long>>()
    val logs = CopyOnWriteArrayList<String>()

    lateinit var db: AlarmDatabase
        private set
    lateinit var repository: AlarmRepository
        private set
    lateinit var scheduler: AlarmScheduler
        private set
    lateinit var coordinator: RingCoordinator
        private set
    lateinit var runner: SyncRunner
        private set
    lateinit var actions: AlarmActions
        private set
    lateinit var link: SyncLink
        private set
    private var scope: CoroutineScope? = null

    private val wear = object : WearApi {
        override fun services() = Services(ServicesState.OK, 1L)

        override suspend fun capableNodes() = if (pipe.up && other.prefs.on) listOf(LinkNode(other.node, "peer", nearby = true)) else emptyList()

        override suspend fun connectedNodes() = if (pipe.up) listOf(LinkNode(other.node, "peer", nearby = true)) else emptyList()

        override suspend fun send(nodeId: String, path: String, data: ByteArray) {
            if (!pipe.up || nodeId != other.node) throw IOException("TARGET_NODE_NOT_CONNECTED")
            pipe.carried.incrementAndGet()
            other.link.onMessage(node, path, data.copyOf())
        }

        override suspend fun advertise(on: Boolean) = Unit
    }

    private fun now(): Long = time().toInstant().toEpochMilli()

    fun boot() {
        scope?.let { old -> runBlocking { old.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin() } }
        if (::db.isInitialized) db.close()
        sounding = null
        db = Room.databaseBuilder(context, AlarmDatabase::class.java, dbName).build()
        repository = AlarmRepository(db.alarmDao())
        val transactions = RoomTransactions(db)
        scheduler = AlarmScheduler(repository, exact, lateWindowMillis = { RING_MILLIS }, lock = Mutex(), clock = time)
        coordinator = RingCoordinator(
            repository, scheduler, policy = { RingPolicy(timeoutMillis = RING_MILLIS) }, clock = time, log = { logs += it }, transactions = transactions,
        )
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> logs += "uncaught: $e" })
        scope = s
        val link = SyncLink(wear, prefs, s, log = { logs += "link: $it" })
        this.link = link
        runner = SyncRunner(
            db.alarmDao(), db.syncDao(), transactions, scheduler, coordinator, self = { origin }, transport = link, clock = time,
            log = { logs += it }, observer = { link.afterStep(it) },
        )
        link.attach(runner)
        actions = AlarmActions(repository, scheduler, origin = { origin }, rings = coordinator, writes = runner, clock = time)
        coordinator.attach { step, _ ->
            for (effect in step.effects) {
                when (effect) {
                    is RingEffect.StartOutput -> {
                        sounding = effect.key
                        starts += effect.key to now()
                    }
                    is RingEffect.StopOutput -> if (sounding == effect.key) sounding = null
                    else -> Unit
                }
            }
        }
        runBlocking {
            scheduler.rescheduleAll()
            if (coordinator.hasAttempts()) coordinator.dispatch { RingEvent.ServiceRestarted(it) }
            runner.tick()
        }
        link.start()
    }

    fun close() {
        scope?.let { old -> runBlocking { old.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin() } }
        if (::db.isInitialized) db.close()
        context.deleteDatabase(dbName)
    }

    /** Delivers every registration due by now, as AlarmManager does. */
    suspend fun deliverDue() {
        val at = now()
        for ((key, value) in exact.byKey.entries.filter { it.value.second.toInstant().toEpochMilli() <= at }.sortedBy { it.value.second }) {
            exact.byKey.remove(key)
            coordinator.dispatch { RingEvent.Due(key, it) }
        }
    }

    suspend fun dismiss() {
        val key = sounding ?: error("$name: nothing sounds")
        coordinator.dispatch { RingEvent.UserDismiss(key, it) }
    }

    suspend fun snooze(minutes: Int) {
        val key = sounding ?: error("$name: nothing sounds")
        coordinator.dispatch { RingEvent.UserSnooze(key, minutes, it) }
    }

    /** The definitions as both devices must agree on them. */
    suspend fun definitions() = db.alarmDao().getAll()
        .map { listOf(it.uuid, it.revision, it.origin, it.name, it.hour, it.minute, it.enabled, it.generation) }
        .sortedBy { it[0] as String }

    suspend fun names() = repository.getAll().map { it.name }.sorted()

    /** Registered instants, by alarm uuid. */
    suspend fun registered(): Map<String, Long> = repository.registrations().mapValues { it.value.dueAt }

    companion object {
        const val RING_MILLIS = 5 * 60_000L
    }
}
