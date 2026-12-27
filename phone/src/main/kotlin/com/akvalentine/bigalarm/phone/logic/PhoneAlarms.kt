package com.akvalentine.bigalarm.phone.logic

import com.akvalentine.bigalarm.alarm.AlarmScheduler
import com.akvalentine.bigalarm.alarm.DefinitionWrites
import com.akvalentine.bigalarm.alarm.RingCoordinator
import com.akvalentine.bigalarm.alarm.ScheduleReporter
import com.akvalentine.bigalarm.alarm.SyncRunner
import com.akvalentine.bigalarm.alarm.SyncTransport
import com.akvalentine.bigalarm.alarm.SystemAlarms
import com.akvalentine.bigalarm.core.DefinitionRecord
import com.akvalentine.bigalarm.core.RingPolicy
import com.akvalentine.bigalarm.core.ScheduleReport
import com.akvalentine.bigalarm.core.SyncStep
import com.akvalentine.bigalarm.data.AlarmDao
import com.akvalentine.bigalarm.data.AlarmRepository
import com.akvalentine.bigalarm.data.SyncDao
import com.akvalentine.bigalarm.data.Transactions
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
    /**
     * The phone's database, for the watch-phone sync (plan milestone 5): its alarm and sync tables
     * and its transactions. Without them (the JVM tests of the write and scheduling rules) the
     * writes go straight to [repository], as before sync.
     */
    store: SyncStore? = null,
    /** The sync's way out to the watch; none (part A's no-peer behaviour) unless given. */
    transport: SyncTransport = SyncTransport.NoPeer,
    /** Sees every sync step after it committed. */
    observer: (SyncStep) -> Unit = {},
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
        transactions = store?.transactions ?: Transactions.None,
    )

    /**
     * The watch-phone sync, wired as on the watch: every edit, Dismiss and Snooze made here goes
     * through it. Its transport is [transport] (the phone's direct link to the watch; no peer in
     * the JVM tests), and [observer] sees every step after it committed (the link looks for the
     * watch when a change waits). What this phone reports about its own scheduling of an alarm is
     * what the system answered ([ledger]): a refused registration is reported as such, never as
     * scheduled.
     */
    val sync: SyncRunner? = store?.let {
        SyncRunner(
            it.alarms,
            it.sync,
            it.transactions,
            scheduler,
            coordinator,
            self = origin,
            transport = transport,
            schedules = PhoneScheduleReports(ledger, ScheduleReporter.fromRegistrations(repository)),
            clock = clock,
            log = log,
            observer = observer,
        )
    }

    /** Where the writes register alarms: the shared scheduler. */
    val systemAlarms: SystemAlarms = scheduler
    val writes: PhoneWrites = PhoneWrites.create(
        repository, origin, newUuid, clock, system = scheduler, rings = coordinator,
        definitions = sync ?: DefinitionWrites.direct(repository),
    )
}

/** The phone's database as the sync needs it: its alarm and sync tables and its transactions. */
class SyncStore(val alarms: AlarmDao, val sync: SyncDao, val transactions: Transactions)

/**
 * This phone's own scheduling of an alarm as it tells the watch: refused by the system (exact
 * alarms not allowed) when the last registration call for it was refused, otherwise what the
 * shared scheduler recorded.
 */
class PhoneScheduleReports(private val ledger: ExactLedger, private val recorded: ScheduleReporter) : ScheduleReporter {
    override suspend fun report(record: DefinitionRecord): ScheduleReport {
        val last = ledger.records.value[record.uuid]
        if (!record.gone && record.alarm?.enabled == true && last?.outcome == ExactOutcome.REFUSED) {
            return ScheduleReport(ScheduleReport.State.DENIED, reason = "exact alarms not allowed on the phone")
        }
        return recorded.report(record)
    }
}
