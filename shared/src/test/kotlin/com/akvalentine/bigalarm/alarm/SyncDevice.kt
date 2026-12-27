package com.akvalentine.bigalarm.alarm

import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.core.RingEffect
import com.akvalentine.bigalarm.core.RingEvent
import com.akvalentine.bigalarm.core.RingPolicy
import com.akvalentine.bigalarm.core.SyncStep
import com.akvalentine.bigalarm.data.AlarmRepository
import java.time.Instant
import java.time.ZonedDateTime
import kotlin.random.Random

/**
 * One device for the sync tests, wired as the apps wire it: the real [AlarmScheduler],
 * [RingCoordinator], [AlarmActions] and [SyncRunner] over in-memory stores ([FakeAlarmDao],
 * [MemorySyncDao]) joined by one transaction ([MemoryTransactions]), and [exact], a fake
 * AlarmManager that, like the real one, outlives the process. [boot] makes the process's objects
 * anew from the stores (process death), [send] is the way out to the link.
 *
 * The ringing service is played by [carryOut]: what sounds, the timeouts, and every start with
 * the time it happened, so a test can check that nothing sounded after a Dismiss it had received.
 */
class SyncDevice(
    val origin: String,
    private val clock: () -> ZonedDateTime,
    private val send: (ByteArray) -> Boolean,
    private val random: Random = Random(0),
    val ringMillis: Long = 5 * 60_000L,
    /** Called with every sync step after it committed (from the runner's observer). */
    private val observe: (SyncDevice, SyncStep) -> Unit = { _, _ -> },
    /** Called with every output start, before it is carried out. */
    private val onStart: (SyncDevice, AttemptKey) -> Unit = { _, _ -> },
) {
    val dao = FakeAlarmDao()
    val syncDao = MemorySyncDao(dao)
    val transactions = MemoryTransactions(dao, syncDao)
    val exact = FakeExactAlarms()

    /** When it returns true for a send, the process dies at that send (after the commit before it). */
    var dieAtSend: () -> Boolean = { false }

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

    // The ringing service, in this process.
    var sounding: AttemptKey? = null
        private set
    val timeouts = HashMap<AttemptKey, Long>()
    val starts = mutableListOf<Pair<AttemptKey, Long>>()
    var boots = 0
        private set

    private fun uuid(): String = "%08x-%04x-4%03x-%x%03x-%012x".format(
        random.nextInt(), random.nextInt(0x10000), random.nextInt(0x1000), 8 + random.nextInt(4), random.nextInt(0x1000), random.nextLong(0x1000000000000L),
    )

    fun boot() {
        boots++
        sounding = null
        timeouts.clear()
        repository = AlarmRepository(dao)
        val policy = RingPolicy(timeoutMillis = ringMillis)
        scheduler = AlarmScheduler(repository, exact, lateWindowMillis = { ringMillis }, clock = clock)
        coordinator = RingCoordinator(repository, scheduler, policy = { policy }, clock = clock, transactions = transactions)
        val transport = object : SyncTransport {
            override fun send(message: ByteArray): Boolean {
                if (dieAtSend()) throw ProcessDeath("at a send")
                return this@SyncDevice.send(message)
            }
        }
        runner = SyncRunner(
            dao, syncDao, transactions, scheduler, coordinator, self = { origin }, transport = transport, clock = clock,
            newId = ::uuid, observer = { observe(this, it) },
        )
        actions = AlarmActions(repository, scheduler, origin = { origin }, newUuid = ::uuid, rings = coordinator, writes = runner, clock = clock)
        coordinator.attach { step, _ -> step.effects.forEach(::carryOut) }
    }

    /** What every start of the process does: reconcile, resume what a dead process left ringing. */
    suspend fun start() {
        scheduler.rescheduleAll()
        if (coordinator.hasAttempts()) coordinator.dispatch { RingEvent.ServiceRestarted(it) }
        runner.tick()
    }

    private fun carryOut(effect: RingEffect) {
        when (effect) {
            is RingEffect.StartOutput -> {
                check(sounding == null) { "$origin: start ${effect.key} while $sounding sounds" }
                onStart(this, effect.key)
                sounding = effect.key
                starts += effect.key to clock().toInstant().toEpochMilli()
            }
            is RingEffect.StopOutput -> {
                check(sounding == effect.key) { "$origin: stop ${effect.key} while $sounding sounds" }
                sounding = null
            }
            is RingEffect.ScheduleTimeout -> timeouts[effect.key] = effect.at
            is RingEffect.CancelTimeout -> timeouts.remove(effect.key)
            else -> Unit
        }
    }

    /** Delivers every registration that is due by now, as AlarmManager does (it forgets one once delivered). */
    suspend fun deliverDue() {
        val now = clock().toInstant().toEpochMilli()
        for ((key, value) in exact.byKey.entries.filter { it.value.second.toInstant().toEpochMilli() <= now }.sortedBy { it.value.second }) {
            exact.byKey.remove(key)
            coordinator.dispatch { RingEvent.Due(key, it) }
        }
    }

    /** Times out the sounding attempt if its time has come. */
    suspend fun timeOut() {
        val now = clock().toInstant().toEpochMilli()
        val key = sounding ?: return
        val at = timeouts[key] ?: return
        if (now >= at) coordinator.dispatch { RingEvent.Timeout(key, it) }
    }

    suspend fun dismiss() {
        val key = sounding ?: return
        coordinator.dispatch { RingEvent.UserDismiss(key, it) }
    }

    suspend fun snooze(minutes: Int) {
        val key = sounding ?: return
        coordinator.dispatch { RingEvent.UserSnooze(key, minutes, it) }
    }

    suspend fun alarms(): List<Pair<Long, Alarm>> = repository.getAllStored().map { it.alarm.id to it.alarm }

    fun ms(t: ZonedDateTime) = t.toInstant().toEpochMilli()

    fun at(millis: Long): ZonedDateTime = Instant.ofEpochMilli(millis).atZone(clock().zone)
}
