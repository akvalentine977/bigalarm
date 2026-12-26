package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.alarm.AlarmScheduler
import com.akvalentine.bigalarm.alarm.RingCoordinator
import com.akvalentine.bigalarm.alarm.SystemAlarms
import com.akvalentine.bigalarm.core.RingPolicy
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.sync.Mutex
import java.time.ZonedDateTime
import java.util.UUID

/**
 * How the phone wires the shared scheduling and ringing rules, as the watch's `AppGraph` does: the
 * shared [AlarmScheduler] over the phone's [ExactRegistry], the shared [RingCoordinator], and the
 * writes through the shared `AlarmActions`, all on one lock ([decisions]), so a write, a reschedule
 * and a ringing decision never interleave. [ringMillis] is the owner's ring length (the auto-silence
 * time), also how long a due ring not yet delivered stays due. Pure of Android, so the wiring itself
 * is tested on the JVM; [system] is the only way out to the system.
 */
class PhoneAlarms(
    repository: AlarmRepository,
    system: SystemAlarmClock,
    origin: () -> String,
    ringMillis: () -> Long,
    clock: () -> ZonedDateTime = ZonedDateTime::now,
    newUuid: () -> String = { UUID.randomUUID().toString() },
    log: (String) -> Unit = {},
) {
    /** Serialises every write's reschedule, every ringing decision and every reconcile. */
    private val decisions = Mutex()
    val ledger = ExactLedger()
    val exact = ExactRegistry(system, ledger, log)
    val scheduler = AlarmScheduler(repository, exact, lateWindowMillis = ringMillis, lock = decisions, clock = clock)
    val coordinator = RingCoordinator(
        repository,
        scheduler,
        policy = { RingPolicy(timeoutMillis = ringMillis()) },
        clock = clock,
        log = log,
    )

    /** Where the writes register alarms: the shared scheduler. */
    val systemAlarms: SystemAlarms = scheduler
    val writes: PhoneWrites = PhoneWrites.create(repository, origin, newUuid, clock, system = scheduler, rings = coordinator)
}
